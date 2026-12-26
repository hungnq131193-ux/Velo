package com.velo.browser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Multi-connection download engine (pure Java, unit-tested with a local HTTP server).
 *
 * <p>The first, plain GET is never thrown away: it keeps streaming part 0. A ranged request for part 1
 * is the probe; only when the server answers it with a correct 206 is the file split into 4–8 parts, each
 * fetched on its own connection and written at its offset. A part that breaks resumes from its last byte
 * for as long as {@link VeloNetRetry} allows. If the probe fails, the first connection simply downloads everything,
 * so one-time / signed links behave exactly like a single download.</p>
 */
final class VeloParallelFetch {

    interface RangeOpener {
        /** Opens {@code bytes=start-end} (inclusive); must throw unless the server sent that exact range. */
        InputStream openRange(long start, long end) throws IOException;
    }

    interface Progress {
        void onProgress(long bytesDone, long total, int liveParts);
    }

    static final long MIN_SPLIT_BYTES = 4L * 1024 * 1024;
    private static final int BUF = 64 * 1024;

    private VeloParallelFetch() {
    }

    /** How many connections to use: 1 = no split. */
    static int planParts(long total, String acceptRanges, String contentEncoding) {
        if (total < MIN_SPLIT_BYTES) {
            return 1;
        }
        if (acceptRanges != null && acceptRanges.trim().equalsIgnoreCase("none")) {
            return 1;
        }
        if (contentEncoding != null && !contentEncoding.trim().isEmpty()
                && !contentEncoding.trim().equalsIgnoreCase("identity")) {
            return 1; // byte offsets would not match the decoded stream
        }
        if (total >= 256L * 1024 * 1024) {
            return 8;
        }
        if (total >= 64L * 1024 * 1024) {
            return 6;
        }
        return 4;
    }

    /** Inclusive [start, end] ranges covering 0..total-1, nearly equal. */
    static long[][] split(long total, int parts) {
        parts = (int) Math.max(1, Math.min(parts, total));
        long[][] r = new long[parts][2];
        long size = total / parts;
        long pos = 0;
        for (int i = 0; i < parts; i++) {
            long end = i == parts - 1 ? total - 1 : pos + size - 1;
            r[i][0] = pos;
            r[i][1] = end;
            pos = end + 1;
        }
        return r;
    }

    /**
     * Downloads {@code total} bytes into {@code ch}. {@code first} is the body of the already-open plain GET.
     * Returns the number of bytes in the file (== total) or throws.
     */
    static long run(FileChannel ch, InputStream first, long total, int parts, RangeOpener opener,
                    Progress progress) throws IOException {
        return run(ch, first, total, parts, opener, progress, null);
    }

    static long run(FileChannel ch, InputStream first, long total, int parts, RangeOpener opener,
                    Progress progress, VeloNetRetry.Stop stop) throws IOException {
        final Job job = new Job(ch, total, opener, progress, stop);
        final long[][] ranges = split(total, parts);
        // part 0: the plain GET, allowed to run to the end until the split is confirmed
        final AtomicLong part0End = new AtomicLong(total - 1);
        final java.util.List<Thread> threads = new java.util.ArrayList<Thread>();
        threads.add(startPart(0, new Part(job, 0L, part0End, first)));

        if (ranges.length > 1) {
            InputStream probe = null;
            try {
                probe = opener.openRange(ranges[1][0], ranges[1][1]);
            } catch (IOException | RuntimeException e) {
                probe = null; // no ranges for this link: part 0 keeps the whole file
            }
            if (probe != null && !job.ended()) {
                part0End.set(ranges[0][1]);
                for (int i = 1; i < ranges.length; i++) {
                    threads.add(startPart(i, new Part(job, ranges[i][0], new AtomicLong(ranges[i][1]),
                            i == 1 ? probe : null)));
                }
            } else {
                closeQuietly(probe);
            }
        }
        try {
            for (Thread t : threads) {
                t.join();
            }
        } catch (InterruptedException e) {
            job.fail(new IOException("Đã dừng tải"));
            Thread.currentThread().interrupt();
        }
        IOException f = job.failure.get();
        if (f != null) {
            throw f;
        }
        return total;
    }

    private static Thread startPart(int i, Part p) {
        p.job.join();
        Thread t = VeloExecutors.newThread("VeloDl-" + i, p);
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
        return t;
    }

    /**
     * What the parts share. (1.3.9) A server that refuses one more connection (429, 503, 403) no longer ends the
     * download: that part hands its rest back and leaves, and a part that is done takes it over. The last part
     * alive never leaves work behind, so "no failure" means every byte was written.
     */
    private static final class Job {
        final FileChannel ch;
        final long total;
        final RangeOpener opener;
        final Progress progress;
        final VeloNetRetry.Stop stop;
        final AtomicLong done = new AtomicLong();
        final AtomicReference<IOException> failure = new AtomicReference<IOException>();
        private final java.util.ArrayDeque<long[]> left = new java.util.ArrayDeque<long[]>();
        private int live;

        Job(FileChannel ch, long total, RangeOpener opener, Progress progress, VeloNetRetry.Stop stop) {
            this.ch = ch;
            this.total = total;
            this.opener = opener;
            this.progress = progress;
            this.stop = stop;
        }

        synchronized void join() {
            live++;
        }

        synchronized int live() {
            return live;
        }

        boolean ended() {
            return failure.get() != null;
        }

        void fail(IOException e) {
            failure.compareAndSet(null, e);
        }

        /** The next range for a part that is done, or null: then it has left. */
        synchronized long[] next() {
            long[] r = left.pollFirst();
            if (r == null) {
                live--;
            }
            return r;
        }

        /** True: another part will fetch the rest, the caller has left. */
        synchronized boolean handBack(long pos, long end) {
            if (live <= 1) {
                return false;
            }
            left.addLast(new long[]{pos, end});
            live--;
            return true;
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException closeErr) {
                // closing a broken socket
            }
        }
    }

    private static final class Part implements Runnable {
        private final Job job;
        private AtomicLong end;
        private long pos;
        private InputStream in;

        Part(Job job, long start, AtomicLong end, InputStream initial) {
            this.job = job;
            this.pos = start;
            this.end = end;
            this.in = initial;
        }

        @Override
        public void run() {
            try {
                byte[] buf = new byte[BUF];
                while (fetch(buf)) {
                    long[] r = job.next();
                    if (r == null) {
                        return;
                    }
                    closeQuietly(in);
                    in = null;
                    pos = r[0];
                    end = new AtomicLong(r[1]);
                }
            } catch (IOException e) {
                job.fail(e);
            } catch (RuntimeException | Error unexpected) {
                // never let a part die silently: the whole download must then fail, not "finish" short
                job.fail(new IOException("Lỗi luồng tải: " + unexpected, unexpected));
            } finally {
                closeQuietly(in);
                in = null;
            }
        }

        /** True when the range is complete; false when this part is to stop. */
        private boolean fetch(byte[] buf) throws IOException {
            VeloNetRetry retry = new VeloNetRetry();
            while (pos <= end.get()) {
                if (job.ended()) {
                    return false;
                }
                VeloNetRetry.check(job.stop);
                int n;
                try {
                    if (in == null) {
                        in = job.opener.openRange(pos, end.get());
                    }
                    long want = end.get() - pos + 1;
                    if (want <= 0) {
                        break;
                    }
                    n = in.read(buf, 0, (int) Math.min(buf.length, want));
                    if (n < 0) {
                        throw new IOException("Kết nối bị ngắt ở byte " + pos);
                    }
                } catch (IOException e) {
                    closeQuietly(in);
                    in = null;
                    if (e instanceof VeloNetRetry.HttpError && job.handBack(pos, end.get())) {
                        return false;
                    }
                    retry.waitOrThrow(e, job.stop);
                    continue;
                }
                // outside the retry: a full disk is not a network break
                ByteBuffer bb = ByteBuffer.wrap(buf, 0, n);
                long at = pos;
                while (bb.hasRemaining()) {
                    at += job.ch.write(bb, at);
                }
                pos += n;
                retry.gained(n);
                long d = Math.min(job.total, job.done.addAndGet(n));
                if (job.progress != null) {
                    job.progress.onProgress(d, job.total, job.live());
                }
            }
            return true;
        }
    }
}

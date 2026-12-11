package com.netease.cloudmusic;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Multi-connection download engine (pure Java, unit-tested with a local HTTP server).
 *
 * <p>The first, plain GET is never thrown away: it keeps streaming part 0. A ranged request for part 1
 * is the probe; only when the server answers it with a correct 206 is the file split into 4–8 parts, each
 * fetched on its own connection and written at its offset. A part that breaks resumes from its last byte
 * (up to {@link #MAX_RETRIES} times). If the probe fails, the first connection simply downloads everything,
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
    static final int MAX_RETRIES = 4;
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
    static long run(final FileChannel ch, InputStream first, final long total, int parts,
                    final RangeOpener opener, final Progress progress) throws IOException {
        final AtomicLong done = new AtomicLong();
        final AtomicBoolean cancel = new AtomicBoolean(false);
        final AtomicReference<IOException> failure = new AtomicReference<IOException>();
        final AtomicLong live = new AtomicLong(1);
        final long[][] ranges = split(total, parts);
        // part 0: the plain GET, allowed to run to the end until the split is confirmed
        final AtomicLong part0End = new AtomicLong(total - 1);
        final Part p0 = new Part(ch, 0L, part0End, first, opener, done, cancel, failure, total, progress, live);
        final java.util.List<Part> all = new java.util.ArrayList<Part>();
        all.add(p0);
        Thread t0 = VeloExecutors.newThread("VeloDl-0", p0);
        t0.setDaemon(true);
        t0.setPriority(Thread.NORM_PRIORITY - 1);
        t0.start();

        Thread[] extra = new Thread[0];
        if (ranges.length > 1) {
            InputStream probe = null;
            try {
                probe = opener.openRange(ranges[1][0], ranges[1][1]);
            } catch (IOException | RuntimeException e) {
                probe = null; // no ranges for this link: part 0 keeps the whole file
            }
            if (probe != null && !cancel.get()) {
                part0End.set(ranges[0][1]);
                extra = new Thread[ranges.length - 1];
                for (int i = 1; i < ranges.length; i++) {
                    Part p = new Part(ch, ranges[i][0], new AtomicLong(ranges[i][1]), i == 1 ? probe : null,
                            opener, done, cancel, failure, total, progress, live);
                    live.incrementAndGet();
                    all.add(p);
                    extra[i - 1] = VeloExecutors.newThread("VeloDl-" + i, p);
                    extra[i - 1].setDaemon(true);
                    extra[i - 1].setPriority(Thread.NORM_PRIORITY - 1);
                    extra[i - 1].start();
                }
            } else if (probe != null) {
                closeQuietly(probe);
            }
        }
        joinAll(t0, extra);
        IOException f = failure.get();
        if (f != null) {
            throw f;
        }
        for (Part p : all) {
            if (!p.complete) {
                throw new IOException("Tải chưa đủ dữ liệu");
            }
        }
        return total;
    }

    private static void joinAll(Thread t0, Thread[] extra) throws IOException {
        try {
            t0.join();
            for (Thread t : extra) {
                t.join();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Đã dừng tải");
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
        private final FileChannel ch;
        private final AtomicLong end;
        private final RangeOpener opener;
        private final AtomicLong done;
        private final AtomicBoolean cancel;
        private final AtomicReference<IOException> failure;
        private final long total;
        private final Progress progress;
        private final AtomicLong live;
        private long pos;
        private InputStream in;
        volatile boolean complete;

        Part(FileChannel ch, long start, AtomicLong end, InputStream initial, RangeOpener opener, AtomicLong done,
             AtomicBoolean cancel, AtomicReference<IOException> failure, long total, Progress progress,
             AtomicLong live) {
            this.ch = ch;
            this.pos = start;
            this.end = end;
            this.in = initial;
            this.opener = opener;
            this.done = done;
            this.cancel = cancel;
            this.failure = failure;
            this.total = total;
            this.progress = progress;
            this.live = live;
        }

        @Override
        public void run() {
            byte[] buf = new byte[BUF];
            int attempts = 0;
            long sinceFail = 0;
            try {
                while (pos <= end.get() && !cancel.get()) {
                    try {
                        if (in == null) {
                            in = opener.openRange(pos, end.get());
                        }
                        long want = end.get() - pos + 1;
                        if (want <= 0) {
                            break;
                        }
                        int n = in.read(buf, 0, (int) Math.min(buf.length, want));
                        if (n < 0) {
                            throw new IOException("Kết nối bị ngắt ở byte " + pos);
                        }
                        ByteBuffer bb = ByteBuffer.wrap(buf, 0, n);
                        long at = pos;
                        while (bb.hasRemaining()) {
                            at += ch.write(bb, at);
                        }
                        pos += n;
                        sinceFail += n;
                        long d = Math.min(total, done.addAndGet(n));
                        if (progress != null) {
                            progress.onProgress(d, total, (int) live.get());
                        }
                    } catch (IOException e) {
                        closeQuietly(in);
                        in = null;
                        if (cancel.get()) {
                            return;
                        }
                        // real progress since the last break earns a fresh set of retries; trickles do not
                        attempts = sinceFail >= 256L * 1024 ? 1 : attempts + 1;
                        sinceFail = 0;
                        if (attempts > MAX_RETRIES) {
                            failure.compareAndSet(null, e);
                            cancel.set(true);
                            return;
                        }
                        try {
                            Thread.sleep(400L * attempts);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            failure.compareAndSet(null, new IOException("Đã dừng tải"));
                            cancel.set(true);
                            return;
                        }
                    }
                }
                if (!cancel.get() && pos > end.get()) {
                    complete = true;
                }
            } catch (RuntimeException | Error unexpected) {
                // never let a part die silently: the whole download must then fail, not "finish" short
                failure.compareAndSet(null, new IOException("Lỗi luồng tải: " + unexpected, unexpected));
                cancel.set(true);
            } finally {
                closeQuietly(in);
                in = null;
                live.decrementAndGet();
            }
        }
    }
}

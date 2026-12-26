package com.velo.browser;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/** Real HTTP on localhost (tiny socket server): ranged split, no-range server, and real connection cuts. */
public class Velo107ParallelDownloadTest {

    static final byte[] DATA = new byte[9 * 1024 * 1024 + 12345];
    static volatile String mode = "ranges";
    static final AtomicInteger rangeRequests = new AtomicInteger();
    static final AtomicInteger cutsLeft = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        new Random(7).nextBytes(DATA);
        final ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread acceptor = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!ss.isClosed()) {
                    try {
                        final Socket s = ss.accept();
                        Thread t = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                serve(s);
                            }
                        });
                        t.setDaemon(true);
                        t.start();
                    } catch (java.io.IOException closed) {
                        return;
                    }
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
        String url = "http://127.0.0.1:" + ss.getLocalPort() + "/f";
        try {
            assert VeloParallelFetch.planParts(1000, "bytes", null) == 1;
            assert VeloParallelFetch.planParts(DATA.length, "bytes", null) == 4;
            assert VeloParallelFetch.planParts(DATA.length, "none", null) == 1;
            assert VeloParallelFetch.planParts(DATA.length, null, "gzip") == 1;
            assert VeloParallelFetch.planParts(300L << 20, "bytes", "") == 8;
            long[][] sp = VeloParallelFetch.split(10, 3);
            assert sp[0][0] == 0 && sp[2][1] == 9 && sp[1][0] == sp[0][1] + 1 && sp[2][0] == sp[1][1] + 1;
            assert VeloFileDownloader.isExactRange("bytes 5-9/10", 5, 9, 10);
            assert !VeloFileDownloader.isExactRange("bytes 0-9/10", 5, 9, 10);
            VeloFileDownloader.rangeReadTimeoutMs = 2000;

            mode = "ranges";
            rangeRequests.set(0);
            check(url, "split");
            assert rangeRequests.get() >= 3 : "expected 3 ranged parts, got " + rangeRequests.get();

            mode = "noranges";
            rangeRequests.set(0);
            check(url, "fallback");
            assert rangeRequests.get() == 0;

            mode = "ranges";
            cutsLeft.set(2);
            rangeRequests.set(0);
            check(url, "resume");
            assert rangeRequests.get() >= 5 : "cut parts must have been re-requested";

            mode = "broken";
            VeloNetRetry.patienceMs = 1500L;
            VeloNetRetry.stepMs = 50L;
            boolean threw = false;
            try {
                check(url, "broken");
            } catch (java.io.IOException expected) {
                threw = true;
            }
            assert threw : "a part that never succeeds must fail the download, not finish short";
        } finally {
            ss.close();
        }
        System.out.println("ALL_VELO_107_PARALLEL_DOWNLOAD_TESTS_PASSED");
    }

    static void check(final String url, String label) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("Accept-Encoding", "identity");
        assert c.getResponseCode() == 200;
        final long total = c.getContentLengthLong();
        int parts = VeloParallelFetch.planParts(total, c.getHeaderField("Accept-Ranges"), c.getHeaderField("Content-Encoding"));
        File f = File.createTempFile("velo_pdl", ".bin");
        try {
            RandomAccessFile raf = new RandomAccessFile(f, "rw");
            final long[] last = {0};
            try {
                long n = VeloParallelFetch.run(raf.getChannel(), c.getInputStream(), total, parts,
                        new VeloParallelFetch.RangeOpener() {
                            @Override
                            public java.io.InputStream openRange(long s, long e) throws java.io.IOException {
                                return VeloFileDownloader.openRangeStream(url, "UA", null, null, s, e, total);
                            }
                        },
                        new VeloParallelFetch.Progress() {
                            @Override
                            public void onProgress(long d, long all, int live) {
                                last[0] = d;
                            }
                        });
                assert n == DATA.length;
                assert last[0] == DATA.length : label + " progress " + last[0];
            } finally {
                raf.close();
                c.disconnect();
            }
            byte[] got = Files.readAllBytes(f.toPath());
            assert Arrays.equals(got, DATA) : label + ": file content differs";
        } finally {
            f.delete();
        }
        System.out.println("parallel " + label + " OK (" + parts + " planned parts, ranged requests "
                + rangeRequests.get() + ")");
    }

    static void serve(Socket s) {
        try {
            s.setSoTimeout(10000);
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
            String line;
            String range = null;
            while ((line = r.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase().startsWith("range:")) {
                    range = line.substring(6).trim();
                }
            }
            OutputStream os = s.getOutputStream();
            if (range == null || "noranges".equals(mode)) {
                String h = "HTTP/1.1 200 OK\r\nContent-Length: " + DATA.length + "\r\n"
                        + ("noranges".equals(mode) ? "" : "Accept-Ranges: bytes\r\n") + "Connection: close\r\n\r\n";
                os.write(h.getBytes(StandardCharsets.ISO_8859_1));
                write(os, 0, DATA.length, -1);
                return;
            }
            rangeRequests.incrementAndGet();
            String[] p = range.substring("bytes=".length()).split("-");
            int st = Integer.parseInt(p[0]);
            int en = Integer.parseInt(p[1]);
            if ("broken".equals(mode) && st > 0 && rangeRequests.get() > 1) {
                // first ranged request (probe) works, every later one dies after a few bytes
                String h = "HTTP/1.1 206 Partial Content\r\nContent-Length: " + (en - st + 1) + "\r\nContent-Range: bytes "
                        + st + "-" + en + "/" + DATA.length + "\r\nConnection: close\r\n\r\n";
                os.write(h.getBytes(StandardCharsets.ISO_8859_1));
                write(os, st, en - st + 1, 1000);
                return;
            }
            String h = "HTTP/1.1 206 Partial Content\r\nContent-Length: " + (en - st + 1) + "\r\nContent-Range: bytes "
                    + st + "-" + en + "/" + DATA.length + "\r\nConnection: close\r\n\r\n";
            os.write(h.getBytes(StandardCharsets.ISO_8859_1));
            write(os, st, en - st + 1, cutsLeft.getAndDecrement() > 0 ? (en - st + 1) / 2 : -1);
        } catch (java.io.IOException clientGone) {
            rangeRequests.get(); // client closed early (part 0 after the split): normal
        } finally {
            try {
                s.close();
            } catch (java.io.IOException closeErr) {
                rangeRequests.get();
            }
        }
    }

    /** Writes len bytes from off; with cutAfter >= 0 the socket is closed after that many bytes. */
    static void write(OutputStream os, int off, int len, int cutAfter) throws java.io.IOException {
        int stop = cutAfter >= 0 ? off + cutAfter : off + len;
        for (int p = off; p < stop; p += 128 * 1024) {
            os.write(DATA, p, Math.min(128 * 1024, stop - p));
            os.flush();
        }
    }
}

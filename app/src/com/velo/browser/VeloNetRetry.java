package com.velo.browser;

import java.io.IOException;

/**
 * (1.3.9) How long a download keeps trying. A file of several GB outlives a lift ride or a change from Wi-Fi to
 * mobile data: as long as the last real progress is less than {@link #patienceMs} old, a broken connection is
 * opened again from the last byte. An answer that will not change (404, 403…) gets {@link #FINAL_TRIES} tries.
 */
final class VeloNetRetry {

    interface Stop {
        boolean stopped();
    }

    /** The user pressed "Hủy". */
    static final class Stopped extends IOException {
        Stopped() {
            super("Đã hủy tải");
        }
    }

    /** An answer of the server other than the wanted one. */
    static class HttpError extends IOException {
        final int code;

        HttpError(int code) {
            this(code, "HTTP " + code);
        }

        HttpError(int code, String text) {
            super(text);
            this.code = code;
        }
    }

    /** A failure whose text is written for the user. */
    static final class Told extends IOException {
        Told(String text) {
            super(text);
        }
    }

    static long patienceMs = 5L * 60_000L; // tests shorten these two
    static long stepMs = 700L;
    static final int FINAL_TRIES = 3;
    /** Less than this between two breaks is a trickle, not progress. */
    private static final long REAL_PROGRESS = 128L * 1024L;

    private long since = System.nanoTime();
    private long bytes;
    private int failures;
    private int finals;

    void gained(long n) {
        bytes += n;
        if (bytes >= REAL_PROGRESS) {
            fresh();
        }
    }

    /** A whole piece arrived, however small. */
    void fresh() {
        bytes = 0L;
        failures = 0;
        finals = 0;
        since = System.nanoTime();
    }

    static boolean isFinal(IOException e) {
        return e instanceof HttpError && !VeloYoutubeExtractor.isRetryableHttp(((HttpError) e).code);
    }

    /** Waits before the next try, or throws {@code e} when there is no point in going on. */
    void waitOrThrow(IOException e, Stop stop) throws IOException {
        check(stop);
        if (e instanceof Told || e instanceof Stopped) {
            throw e;
        }
        failures++;
        if (isFinal(e) && ++finals >= FINAL_TRIES) {
            throw e;
        }
        if ((System.nanoTime() - since) / 1_000_000L >= patienceMs) {
            throw e;
        }
        long left = Math.min(8_000L, stepMs * failures);
        while (left > 0L) {
            long nap = Math.min(300L, left);
            try {
                Thread.sleep(nap);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("Đã dừng tải", ie);
            }
            left -= nap;
            check(stop);
        }
    }

    static void check(Stop stop) throws Stopped {
        if (stop != null && stop.stopped()) {
            throw new Stopped();
        }
    }
}

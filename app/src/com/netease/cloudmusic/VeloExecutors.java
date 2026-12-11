package com.netease.cloudmusic;

import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The one place where Velo starts background work.
 *
 * <ul>
 *   <li>{@link #io()}: short disk / parsing jobs (rules, storage reads, file scans). 2 threads.</li>
 *   <li>{@link #net()}: short network requests (suggestions, update checks, sync, DNS probes). 4 threads.</li>
 *   <li>{@link #idle()}: work nobody waits for (cache writes, clean-ups). 1 low-priority thread.</li>
 *   <li>{@link #startLong(String, Runnable)}: long-running loops (downloads, DNS tunnel reader, media
 *       segment workers) get their own named thread, still with background priority and crash logging.</li>
 * </ul>
 *
 * Pool threads run at background priority so scrolling and animations on the UI thread always win, idle
 * threads time out after 30 s, and every task runs inside a guard that logs instead of killing the app.
 */
public final class VeloExecutors {

    private static final String TAG = "VeloExecutors";

    private static volatile Handler mainHandler;

    private static final ThreadPoolExecutor IO = newPool("VeloIO", 2, Process.THREAD_PRIORITY_BACKGROUND);
    private static final ThreadPoolExecutor NET = newPool("VeloNet", 4, Process.THREAD_PRIORITY_BACKGROUND);
    private static final ThreadPoolExecutor IDLE = newPool("VeloIdle", 1, Process.THREAD_PRIORITY_LOWEST);

    private VeloExecutors() {
    }

    public static Executor io() {
        return IO;
    }

    public static Executor net() {
        return NET;
    }

    public static Executor idle() {
        return IDLE;
    }

    public static void io(Runnable r) {
        IO.execute(guard(r));
    }

    public static void net(Runnable r) {
        NET.execute(guard(r));
    }

    public static void idle(Runnable r) {
        IDLE.execute(guard(r));
    }

    private static Handler mainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            synchronized (VeloExecutors.class) {
                if (mainHandler == null) {
                    mainHandler = new Handler(Looper.getMainLooper());
                }
                h = mainHandler;
            }
        }
        return h;
    }

    /** Sets the calling thread's priority; ignored where android.os.Process is unavailable (JVM tests). */
    static void setPriority(int priority) {
        try {
            Process.setThreadPriority(priority);
        } catch (Throwable skipped) {
            // JVM unit tests run against the android.jar stubs
        }
    }

    public static void main(Runnable r) {
        if (r == null) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mainHandler().post(r);
        }
    }

    public static void mainDelayed(Runnable r, long delayMs) {
        if (r != null) {
            mainHandler().postDelayed(r, Math.max(0L, delayMs));
        }
    }

    public static void cancelMain(Runnable r) {
        if (r != null) {
            mainHandler().removeCallbacks(r);
        }
    }

    /** A dedicated, named background thread for long loops. Returns the started thread. */
    public static Thread startLong(String name, Runnable r) {
        Thread t = newThread(name, r);
        t.start();
        return t;
    }

    /** A dedicated thread that the caller starts itself (e.g. to keep a reference first). */
    public static Thread newThread(String name, final Runnable r) {
        final Runnable body = guard(r);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                setPriority(Process.THREAD_PRIORITY_BACKGROUND);
                body.run();
            }
        }, name == null ? "VeloWorker" : name);
        t.setDaemon(true);
        return t;
    }

    /** Pending + running tasks per pool, for the hidden performance screen and tests. */
    public static String describe() {
        return "io=" + IO.getActiveCount() + "/" + IO.getQueue().size()
                + " net=" + NET.getActiveCount() + "/" + NET.getQueue().size()
                + " idle=" + IDLE.getActiveCount() + "/" + IDLE.getQueue().size();
    }

    static Runnable guard(final Runnable r) {
        return new Runnable() {
            @Override
            public void run() {
                if (r == null) {
                    return;
                }
                try {
                    r.run();
                } catch (Throwable t) {
                    VeloLog.e(TAG, "Background task failed on " + Thread.currentThread().getName(), t);
                    VeloCrashLog.recordHandled(Thread.currentThread().getName(), t);
                }
            }
        };
    }

    private static ThreadPoolExecutor newPool(final String prefix, int threads, final int priority) {
        final AtomicInteger seq = new AtomicInteger();
        ThreadPoolExecutor p = new ThreadPoolExecutor(threads, threads, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(), new ThreadFactory() {
            @Override
            public Thread newThread(final Runnable r) {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        setPriority(priority);
                        r.run();
                    }
                }, prefix + "-" + seq.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
        p.allowCoreThreadTimeOut(true);
        return p;
    }
}

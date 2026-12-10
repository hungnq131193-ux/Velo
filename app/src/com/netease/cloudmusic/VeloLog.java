package com.netease.cloudmusic;

import java.lang.reflect.Method;

/**
 * Structured logger safe in both Android runtime and plain JVM unit tests.
 */
public final class VeloLog {

    private static final Method LOG_I;
    private static final Method LOG_W;
    private static final Method LOG_E;

    static {
        Method mi = null;
        Method mw = null;
        Method me = null;
        try {
            Class<?> logCls = Class.forName("android.util.Log");
            mi = logCls.getMethod("i", String.class, String.class);
            mw = logCls.getMethod("w", String.class, String.class, Throwable.class);
            me = logCls.getMethod("e", String.class, String.class, Throwable.class);
        } catch (ReflectiveOperationException e) {
            // Running on plain JVM outside Android
        }
        LOG_I = mi;
        LOG_W = mw;
        LOG_E = me;
    }

    private VeloLog() {
    }

    public static void i(String tag, String msg) {
        if (LOG_I != null) {
            try {
                LOG_I.invoke(null, tag, msg != null ? msg : "");
                return;
            } catch (ReflectiveOperationException e) {
                // Stub android.jar in JVM unit tests throws RuntimeException("Stub!") wrapped in InvocationTargetException
            }
        }
    }

    public static void w(String tag, String msg, Throwable t) {
        if (LOG_W != null) {
            try {
                LOG_W.invoke(null, tag, msg != null ? msg : "", t);
                return;
            } catch (ReflectiveOperationException e) {
                // Fallback for plain JVM test runs
            }
        }
    }

    public static void e(String tag, String msg, Throwable t) {
        if (LOG_E != null) {
            try {
                LOG_E.invoke(null, tag, msg != null ? msg : "", t);
                return;
            } catch (ReflectiveOperationException e) {
                // Fallback for plain JVM test runs
            }
        }
        System.err.println("[" + tag + "] " + msg + (t != null ? (": " + t.getMessage()) : ""));
    }
}

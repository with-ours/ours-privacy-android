package com.oursprivacy.android.util;

import android.util.Log;

public class OPLog {

    public static final int VERBOSE = 2;
    public static final int DEBUG = 3;
    public static final int INFO = 4;
    public static final int WARN = 5;
    public static final int ERROR = 6;
    public static final int NONE = Integer.MAX_VALUE;

    // Also ends the loop when an exception's causes form a cycle.
    private static final int MAX_CAUSES = 5;

    private static int sMinLevel = WARN;

    public static void setLevel(int minLevel) {
        sMinLevel = minLevel;
    }

    public static int getLevel() {
        return sMinLevel;
    }

    public static void v(String tag, String message) {
        if (shouldLog(VERBOSE)) {
            Log.v(tag, message);
        }
    }

    public static void v(String tag, String message, Throwable throwable) {
        if (shouldLog(VERBOSE)) {
            Log.v(tag, describe(message, throwable));
        }
    }

    public static void d(String tag, String message) {
        if (shouldLog(DEBUG)) {
            Log.d(tag, message);
        }
    }

    public static void d(String tag, String message, Throwable throwable) {
        if (shouldLog(DEBUG)) {
            Log.d(tag, describe(message, throwable));
        }
    }

    public static void i(String tag, String message) {
        if (shouldLog(INFO)) {
            Log.i(tag, message);
        }
    }

    public static void i(String tag, String message, Throwable throwable) {
        if (shouldLog(INFO)) {
            Log.i(tag, describe(message, throwable));
        }
    }

    public static void w(String tag, String message) {
        if (shouldLog(WARN)) {
            Log.w(tag, message);
        }
    }

    public static void w(String tag, String message, Throwable throwable) {
        if (shouldLog(WARN)) {
            Log.w(tag, describe(message, throwable));
        }
    }

    public static void e(String tag, String message) {
        if (shouldLog(ERROR)) {
            Log.e(tag, message);
        }
    }

    public static void e(String tag, String message, Throwable throwable) {
        if (shouldLog(ERROR)) {
            Log.e(tag, describe(message, throwable));
        }
    }

    /**
     * The exception's type, causes and stack, without its message: a message can
     * quote stored events or URLs, and warnings are logged by default.
     */
    private static String describe(String message, Throwable throwable) {
        if (throwable == null) return message;
        final StringBuilder out = new StringBuilder(message).append(": ");
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < MAX_CAUSES; depth++) {
            if (depth > 0) out.append("\nCaused by: ");
            out.append(current.getClass().getName());
            for (StackTraceElement frame : current.getStackTrace()) {
                out.append("\n\tat ").append(frame);
            }
            current = current.getCause();
        }
        return out.toString();
    }

    private static boolean shouldLog(int level) {
        return sMinLevel <= level;
    }
}

package app.abe.nmexport;

import android.util.Log;

/** Logs to logcat (tag NMExport) and keeps the last lines for the Saved downloads screen. */
final class L {
    private static final String TAG = "NMExport";
    private static final StringBuilder RECENT = new StringBuilder();

    private L() {
    }

    static synchronized void i(String m) {
        try {
            Log.i(TAG, m);
        } catch (Throwable ignored) {
            // plain JVM (tests)
        }
        keep(m);
    }

    static synchronized void w(String m, Throwable t) {
        try {
            Log.w(TAG, m, t);
        } catch (Throwable ignored) {
            // plain JVM (tests)
        }
        keep(m + (t != null ? ": " + t : ""));
    }

    private static void keep(String m) {
        RECENT.append(m).append('\n');
        if (RECENT.length() > 6000) {
            RECENT.delete(0, RECENT.length() - 4000);
        }
    }

    static synchronized String recent() {
        return RECENT.toString();
    }
}

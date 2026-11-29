package app.abe.nmexport;

import android.content.Context;
import android.content.SharedPreferences;

/** Small settings + "already saved" record. */
final class Prefs {
    private Prefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("nmexport", Context.MODE_PRIVATE);
    }

    static boolean auto(Context c) {
        return sp(c).getBoolean("auto", true);
    }

    static void setAuto(Context c, boolean on) {
        sp(c).edit().putBoolean("auto", on).apply();
    }

    /** First time the patched app ran: only downloads finished after this are saved automatically. */
    static long installedAt(Context c) {
        SharedPreferences p = sp(c);
        long t = p.getLong("installedAt", 0);
        if (t == 0) {
            t = System.currentTimeMillis();
            p.edit().putLong("installedAt", t).apply();
        }
        return t;
    }

    static String savedUri(Context c, String id) {
        return sp(c).getString("saved:" + id, null);
    }

    static boolean isSaved(Context c, String id) {
        return savedUri(c, id) != null;
    }

    static void markSaved(Context c, String id, String uri) {
        sp(c).edit().putString("saved:" + id, uri).apply();
    }

    static void forget(Context c, String id) {
        sp(c).edit().remove("saved:" + id).apply();
    }

    static String lastError(Context c, String id) {
        return sp(c).getString("err:" + id, null);
    }

    static void setError(Context c, String id, String msg) {
        SharedPreferences.Editor e = sp(c).edit();
        if (msg == null) {
            e.remove("err:" + id);
        } else {
            e.putString("err:" + id, msg);
        }
        e.apply();
    }
}

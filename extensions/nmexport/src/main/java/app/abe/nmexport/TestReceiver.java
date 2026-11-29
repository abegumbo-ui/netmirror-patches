package app.abe.nmexport;

import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;

/** Debug only (added by the "Export test hook" patch, off by default): feeds test files into the real cache and exports them. */
public final class TestReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context ctx, final Intent intent) {
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Exporter.init(ctx);
                    File dir = new File(intent.getStringExtra("dir"));
                    String base = "https://test.local/" + intent.getStringExtra("name") + "/";
                    Cache cache = Cache.open(ctx);
                    put(cache, dir, base, dir);
                    Rows.Row row = new Rows.Row();
                    row.id = "nmtest-" + intent.getStringExtra("name");
                    row.uri = base + intent.getStringExtra("entry");
                    row.state = 3;
                    row.mime = intent.getStringExtra("mime");
                    row.contentLength = intent.getLongExtra("length", 0);
                    if (intent.getBooleanExtra("hook", false)) {
                        viaHook(ctx, row);
                    } else {
                        Uri u = Exporter.exportRow(ctx, row);
                        L.i("TEST RESULT OK " + u);
                    }
                } catch (Throwable t) {
                    L.w("TEST RESULT FAILED", t);
                } finally {
                    pr.finish();
                }
            }
        }).start();
    }

    /**
     * The real path: the app's own DownloadManager factory runs (our hook attaches the listener), then a
     * genuine Download object (built with the app's own classes) is handed to that listener, exactly as
     * Media3 does when a download completes.
     */
    private static void viaHook(Context ctx, Rows.Row row) throws Exception {
        ClassLoader cl = TestReceiver.class.getClassLoader();
        Class<?> zs0 = Class.forName("AB.ZS0", true, cl);
        Object mgr = zs0.getMethod("r", Context.class).invoke(zs0.getField("c").get(null), ctx);
        Field e = mgr.getClass().getDeclaredField("e");
        e.setAccessible(true);
        Set<?> listeners = (Set<?>) e.get(mgr);
        L.i("TEST listeners on the DownloadManager: " + listeners.size());

        // The completed row the listener will be told about (the app's own download index).
        SQLiteDatabase db = SQLiteDatabase.openDatabase(ctx.getDatabasePath("exoplayer_internal.db").getPath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        ContentValues v = new ContentValues();
        v.put("id", row.id);
        v.put("mime_type", row.mime);
        v.put("uri", row.uri);
        v.put("stream_keys", "");
        v.put("data", "Test Movie - Episode 1".getBytes("UTF-8"));
        v.put("state", 3);
        v.put("start_time_ms", System.currentTimeMillis());
        v.put("update_time_ms", System.currentTimeMillis());
        v.put("content_length", row.contentLength);
        v.put("stop_reason", 0);
        v.put("failure_reason", 0);
        v.put("percent_downloaded", 100.0);
        v.put("bytes_downloaded", row.contentLength);
        v.put("key_set_id", new byte[0]);
        db.insertWithOnConflict("ExoPlayerDownloads", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        db.close();

        // A real AB.gV (request) and AB.fT (Download) in state COMPLETED.
        Class<?> reqClass = Class.forName("AB.gV", true, cl);
        Object request = null;
        for (Constructor<?> c : reqClass.getConstructors()) {
            if (c.getParameterTypes().length == 8) {
                request = c.newInstance(row.id, Uri.parse(row.uri), row.mime, Collections.emptyList(), null, null,
                        new byte[0], null);
            }
        }
        Class<?> dlClass = Class.forName("AB.fT", true, cl);
        Object download = null;
        for (Constructor<?> c : dlClass.getConstructors()) {
            if (c.getParameterTypes().length == 5) {
                download = c.newInstance(request, 3, 0L, 0L, 0);
            }
        }
        L.i("TEST built download " + download);
        Object proxy = null;
        for (Object l : listeners) {
            if (java.lang.reflect.Proxy.isProxyClass(l.getClass())) {
                proxy = l;
            }
        }
        if (proxy == null) {
            throw new IllegalStateException("our listener is not attached");
        }
        Method a = null;
        for (Method m : proxy.getClass().getMethods()) {
            if (m.getName().equals("a") && m.getParameterTypes().length == 3) {
                a = m;
            }
        }
        a.invoke(proxy, mgr, download, null);
        L.i("TEST listener invoked");
    }

    private static void put(Cache cache, File root, String base, File f) throws Exception {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    put(cache, root, base, k);
                }
            }
        } else {
            String rel = root.toURI().relativize(f.toURI()).getPath();
            cache.put(base + rel, f);
        }
    }
}

package app.abe.nmexport;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Saves every finished NetMirror download as a normal video file in Movies/NetMirror.
 *
 * Hooks: init(Context) at the start and attach(downloadManager) at the end of the app's own
 * DownloadManager factory (AB.ZS0.n). We add a listener to that manager; when a download reaches
 * COMPLETED we read its pieces out of the app's cache (Media3 SimpleCache) and write one file.
 */
public final class Exporter {
    static final String DIR = "NetMirror";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int STATE_COMPLETED = 3;

    private static volatile Context app;
    private static volatile boolean attached;
    private static final LinkedBlockingQueue<String> QUEUE = new LinkedBlockingQueue<>();
    private static final Set<String> QUEUED = Collections.synchronizedSet(new HashSet<String>());
    private static final AtomicBoolean DRAINING = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    static volatile String currentId;
    static volatile String currentTitle;

    private Exporter() {
    }

    // ---- hooks called from the patched app code ----

    public static void init(Context c) {
        if (c != null) {
            Context a = c.getApplicationContext();
            app = a != null ? a : c;
        }
    }

    public static void attach(Object manager) {
        if (manager == null || attached) {
            return;
        }
        attached = true;
        try {
            Context ctx = context();
            if (ctx == null) {
                return;
            }
            Prefs.installedAt(ctx);
            ClassLoader cl = manager.getClass().getClassLoader();
            Class<?> listener = Class.forName("AB.jU", true, cl);
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{listener}, new InvocationHandler() {
                @Override
                public Object invoke(Object p, Method m, Object[] args) {
                    if (m.getDeclaringClass() == Object.class) {
                        String n = m.getName();
                        if ("equals".equals(n)) {
                            return p == args[0];
                        }
                        if ("hashCode".equals(n)) {
                            return System.identityHashCode(p);
                        }
                        return "NetMirror export listener";
                    }
                    try {
                        String n = m.getName();
                        if ("a".equals(n) && args != null && args.length == 3) {
                            onChanged(args[1]);
                        } else if ("d".equals(n)) {
                            onInitialized();
                        }
                    } catch (Throwable t) {
                        L.w("listener", t);
                    }
                    return null;
                }
            });
            Field f = manager.getClass().getDeclaredField("e");
            f.setAccessible(true);
            ((CopyOnWriteArraySet<Object>) f.get(manager)).add(proxy);
            L.i("export listener attached");
        } catch (Throwable t) {
            attached = false;
            L.w("attach failed", t);
        }
    }

    // ---- events ----

    private static void onChanged(Object download) throws Exception {
        Context ctx = context();
        if (ctx == null || download == null) {
            return;
        }
        int state = (Integer) get(download, "b");
        if (state != STATE_COMPLETED || !Prefs.auto(ctx)) {
            return;
        }
        Object request = get(download, "a");
        String id = (String) get(request, "a");
        enqueue(ctx, id, false);
    }

    /** The download index was loaded: pick up anything that finished while we were not running. */
    private static void onInitialized() {
        final Context ctx = context();
        if (ctx == null || !Prefs.auto(ctx)) {
            return;
        }
        long since = Prefs.installedAt(ctx);
        for (Rows.Row r : Rows.completed(ctx)) {
            if (r.updateMs >= since && !stillSaved(ctx, r.id)) {
                enqueue(ctx, r.id, false);
            }
        }
    }

    /**
     * Whether {@code id}'s exported copy is still really there. A record of a past successful
     * export does not mean the file still exists - the user may have deleted it since (from a
     * file manager, Gallery, etc.), and in that case this is meant to be picked up and saved
     * again, not silently skipped forever because of a stale "already saved" flag.
     */
    private static boolean stillSaved(Context ctx, String id) {
        String uriStr = Prefs.savedUri(ctx, id);
        if (uriStr == null) {
            return false;
        }
        if (fileExists(ctx, uriStr)) {
            return true;
        }
        Prefs.forget(ctx, id); // the record is stale; let it be queued again
        return false;
    }

    private static boolean fileExists(Context ctx, String uriStr) {
        Uri uri = Uri.parse(uriStr);
        if ("file".equals(uri.getScheme())) {
            String path = uri.getPath();
            return path != null && new File(path).exists();
        }
        try (android.content.res.AssetFileDescriptor afd = ctx.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            return afd != null;
        } catch (Exception e) {
            return false; // gone, or the MediaStore row was deleted along with it
        }
    }

    private static Object get(Object o, String name) throws Exception {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException ignored) {
                // try the superclass
            }
        }
        throw new NoSuchFieldException(name);
    }

    static Context context() {
        Context c = app;
        if (c != null) {
            return c;
        }
        try {
            Object at = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
            if (at instanceof Context) {
                app = (Context) at;
            }
        } catch (Throwable ignored) {
            // no application yet
        }
        return app;
    }

    // ---- queue ----

    static void enqueue(Context ctx, String id, boolean manual) {
        if (id == null) {
            return;
        }
        if (!manual && (stillSaved(ctx, id) || Prefs.lastError(ctx, id) != null)) {
            return; // saved already, or failed before (retry only by hand, so it does not nag on every start)
        }
        if (!QUEUED.add(id)) {
            return;
        }
        QUEUE.add(id);
        ExportService.start(ctx);
    }

    static boolean isQueuedOrRunning(String id) {
        return QUEUED.contains(id);
    }

    /** Runs queued exports one after another (called from the foreground service or a plain thread). */
    static void drain() {
        if (!DRAINING.compareAndSet(false, true)) {
            return;
        }
        try {
            String id;
            while ((id = QUEUE.poll()) != null) {
                Context ctx = context();
                if (ctx == null) {
                    QUEUED.remove(id);
                    continue;
                }
                currentId = id;
                try {
                    Uri saved = exportOne(ctx, id);
                    Prefs.markSaved(ctx, id, saved.toString());
                    Prefs.setError(ctx, id, null);
                    done(ctx, id, saved);
                } catch (Throwable t) {
                    L.w("export " + id, t);
                    Prefs.setError(ctx, id, String.valueOf(t.getMessage() != null ? t.getMessage() : t));
                    failed(ctx, t);
                } finally {
                    currentId = null;
                    currentTitle = null;
                    QUEUED.remove(id);
                }
            }
        } finally {
            DRAINING.set(false);
        }
        if (!QUEUE.isEmpty()) {
            drain();
        }
    }

    // ---- the export itself ----

    static Uri exportOne(Context ctx, String id) throws Exception {
        Rows.Row row = Rows.byId(ctx, id);
        if (row == null || row.state != STATE_COMPLETED) {
            throw new IOException("download is not complete");
        }
        return exportRow(ctx, row);
    }

    static Uri exportRow(Context ctx, Rows.Row row) throws Exception {
        String id = row.id;
        String title = Titles.nameFor(ctx, row);
        currentTitle = title;
        L.i("saving \"" + title + "\" (" + row.uri + ")");
        Cache cache = Cache.open(ctx);

        String resource = null;
        if (row.customKey != null && cache.has(row.customKey)) {
            resource = row.customKey;
        } else if (cache.has(row.uri)) {
            resource = row.uri;
        }
        if (resource == null) {
            cache.logKeysLike(row.uri);
            throw new IOException("the downloaded data is no longer in the app's storage");
        }
        byte[] head = readHead(cache, resource, 1024);

        File tmp = new File(tempBase(ctx), "nmexport-" + Math.abs(id.hashCode()));
        deleteTree(tmp);
        if (!tmp.mkdirs()) {
            throw new IOException("cannot create " + tmp);
        }
        try {
            if (Hls.isHls(head)) {
                return saveSegments(ctx, title, hlsFiles(cache, resource, tmp), tmp);
            }
            if (Dash.isDash(head)) {
                return saveSegments(ctx, title, dashFiles(cache, resource, tmp), tmp);
            }
            return saveProgressive(ctx, title, cache, resource, head, row.mime, row.contentLength);
        } finally {
            deleteTree(tmp);
        }
    }

    private static byte[] readHead(Cache cache, String res, int n) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        long have = cache.contiguousLength(res);
        cache.copy(res, 0, Math.max(0, Math.min(n, have)), bos);
        return bos.toByteArray();
    }

    private static File tempBase(Context ctx) {
        File ext = ctx.getExternalCacheDir();
        return ext != null ? ext : ctx.getCacheDir();
    }

    // -- HLS --

    private static boolean playlistComplete(Cache cache, String url) {
        try {
            if (!cache.has(url)) {
                return false;
            }
            Hls.Media m = Hls.parseMedia(new String(cache.readAll(url, 8 << 20), UTF8), url);
            return Hls.complete(m, cache);
        } catch (Exception e) {
            return false;
        }
    }

    private static List<File> hlsFiles(Cache cache, String url, File tmp) throws IOException {
        String text = new String(cache.readAll(url, 8 << 20), UTF8);
        List<String> video = new ArrayList<>();
        List<String> audio = new ArrayList<>();
        if (Hls.isMaster(text)) {
            Hls.Master m = Hls.parseMaster(text, url);
            Hls.Variant best = null;
            for (Hls.Variant v : m.variants) {
                if (playlistComplete(cache, v.url) && (best == null || v.bandwidth > best.bandwidth)) {
                    best = v;
                }
            }
            if (best != null) {
                video.add(best.url);
            }
            for (Hls.Rendition r : m.renditions) {
                if ("AUDIO".equals(r.type) && r.url != null && !audio.contains(r.url)
                        && !video.contains(r.url) && playlistComplete(cache, r.url)) {
                    audio.add(r.url);
                }
            }
        } else {
            video.add(url);
        }
        if (video.isEmpty() && audio.isEmpty()) {
            throw new IOException("none of the playlists was downloaded completely");
        }
        List<File> files = new ArrayList<>();
        int n = 0;
        List<String> all = new ArrayList<>(video);
        all.addAll(audio);
        for (String p : all) {
            Hls.Media media = Hls.parseMedia(new String(cache.readAll(p, 8 << 20), UTF8), p);
            if (media.unsupportedCrypto) {
                throw new IOException("this stream is protected (DRM) and cannot be saved");
            }
            File f = new File(tmp, "t" + (n++) + ".bin");
            status("joining " + media.segs.size() + " pieces");
            Hls.writeTo(media, cache, f);
            files.add(f);
        }
        return files;
    }

    // -- DASH --

    private static List<File> dashFiles(Cache cache, String url, File tmp) throws Exception {
        List<Dash.Rep> reps = Dash.parse(new String(cache.readAll(url, 8 << 20), UTF8), url);
        Dash.Rep video = null;
        List<Dash.Rep> audio = new ArrayList<>();
        boolean sawDrm = false;
        for (Dash.Rep r : reps) {
            if (!Hls.complete(r.media, cache)) {
                continue;
            }
            if (r.drm) {
                sawDrm = true;
                continue;
            }
            if ("video".equals(r.type)) {
                if (video == null || r.bandwidth > video.bandwidth) {
                    video = r;
                }
            } else if ("audio".equals(r.type)) {
                audio.add(r);
            }
        }
        if (video == null && audio.isEmpty()) {
            throw new IOException(sawDrm ? "this stream is protected (DRM) and cannot be saved"
                    : "none of the tracks was downloaded completely");
        }
        List<File> files = new ArrayList<>();
        List<Dash.Rep> chosen = new ArrayList<>();
        if (video != null) {
            chosen.add(video);
        }
        chosen.addAll(audio);
        int n = 0;
        for (Dash.Rep r : chosen) {
            File f = new File(tmp, "t" + (n++) + ".bin");
            status("joining " + r.media.segs.size() + " pieces");
            Hls.writeTo(r.media, cache, f);
            files.add(f);
        }
        return files;
    }

    // -- output --

    /** Several raw container files (one per track group) -> one MP4, or raw files when MP4 is impossible. */
    private static Uri saveSegments(Context ctx, String title, List<File> files, File tmp) throws Exception {
        status("making the MP4");
        if (Build.VERSION.SDK_INT >= 26) {
            Out out = Out.open(ctx, title + ".mp4", "video/mp4");
            try {
                Mux.toMp4(files, out.fd());
                return out.finish(ctx, true);
            } catch (Throwable t) {
                L.w("MP4 mux failed, keeping the raw video", t);
                out.finish(ctx, false);
            }
        }
        // Fallback: keep the glued streams as they are (a transport stream plays in VLC, MX Player...).
        Uri first = null;
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            byte[] head = new byte[8];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                in.read(head);
            }
            boolean ts = head[0] == 0x47;
            String suffix = files.size() > 1 ? (i == 0 ? " (video)" : " (audio " + i + ")") : "";
            Out o = Out.open(ctx, title + suffix + (ts ? ".ts" : ".mp4"), ts ? "video/mp2t" : "video/mp4");
            try {
                copyFile(f, o.stream());
                Uri u = o.finish(ctx, true);
                if (first == null) {
                    first = u;
                }
            } catch (Throwable t) {
                o.finish(ctx, false);
                throw t;
            }
        }
        return first;
    }

    private static Uri saveProgressive(Context ctx, String title, Cache cache, String res, byte[] head, String mime,
            long expected)
            throws Exception {
        String ext = "mp4";
        String type = "video/mp4";
        if (head.length >= 4 && (head[0] & 0xff) == 0x1A && (head[1] & 0xff) == 0x45
                && (head[2] & 0xff) == 0xDF && (head[3] & 0xff) == 0xA3) {
            ext = "mkv";
            type = "video/x-matroska";
        } else if (mime != null && mime.startsWith("audio/")) {
            ext = mime.contains("mpeg") ? "mp3" : "m4a";
            type = mime;
        }
        long have = cache.contiguousLength(res);
        if (expected > 0 && have < expected) {
            throw new IOException("only " + have + " of " + expected + " bytes are in the app's storage");
        }
        status("copying");
        Out out = Out.open(ctx, title + "." + ext, type);
        try {
            cache.copy(res, 0, -1, out.stream());
            return out.finish(ctx, true);
        } catch (Throwable t) {
            out.finish(ctx, false);
            throw t;
        }
    }

    private static void copyFile(File f, OutputStream os) throws IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[1 << 18];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        f.delete();
    }

    /** A new file in Movies/NetMirror: through MediaStore on Android 10+, plain file before. */
    static final class Out {
        Uri uri;
        File file;
        ParcelFileDescriptor pfd;
        RandomAccessFile raf;
        OutputStream stream;

        static Out open(Context ctx, String name, String mime) throws IOException {
            Out o = new Out();
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + DIR);
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri collection = mime.startsWith("audio/")
                        ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                o.uri = ctx.getContentResolver().insert(collection, v);
                if (o.uri == null) {
                    throw new IOException("MediaStore refused the new file");
                }
                o.pfd = ctx.getContentResolver().openFileDescriptor(o.uri, "rw");
                if (o.pfd == null) {
                    throw new IOException("cannot open the new file");
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), DIR);
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("cannot create " + dir + " (storage permission needed on this Android)");
                }
                o.file = unique(dir, name);
                o.raf = new RandomAccessFile(o.file, "rw");
            }
            return o;
        }

        FileDescriptor fd() throws IOException {
            return pfd != null ? pfd.getFileDescriptor() : raf.getFD();
        }

        OutputStream stream() throws IOException {
            if (stream == null) {
                stream = new BufferedOutputStream(new FileOutputStream(fd()), 1 << 18);
            }
            return stream;
        }

        /** Closes the file; on success makes it visible, on failure deletes it. Returns its Uri. */
        Uri finish(Context ctx, boolean ok) throws IOException {
            try {
                if (stream != null) {
                    stream.flush();
                }
            } finally {
                try {
                    if (pfd != null) {
                        pfd.close();
                    }
                    if (raf != null) {
                        raf.close();
                    }
                } catch (IOException ignored) {
                    // closing
                }
            }
            if (uri != null) {
                ContentResolver cr = ctx.getContentResolver();
                if (ok) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    cr.update(uri, v, null, null);
                } else {
                    cr.delete(uri, null, null);
                }
                return uri;
            }
            if (ok) {
                MediaScannerConnection.scanFile(ctx, new String[]{file.getAbsolutePath()}, null, null);
                return Uri.fromFile(file);
            }
            file.delete();
            return Uri.fromFile(file);
        }

        private static File unique(File dir, String name) {
            File f = new File(dir, name);
            int i = 1;
            String base = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')) : "";
            while (f.exists()) {
                f = new File(dir, base + " (" + (i++) + ")" + ext);
            }
            return f;
        }
    }

    // ---- user feedback ----

    private static void status(String s) {
        L.i("  " + s);
    }

    private static void done(final Context ctx, String id, Uri uri) {
        final String title = currentTitle != null ? currentTitle : "video";
        toast(ctx, "Saved to Movies/" + DIR + ": " + title);
        notifyDone(ctx, title, uri);
    }

    private static void failed(Context ctx, Throwable t) {
        toast(ctx, "Could not save " + (currentTitle != null ? currentTitle : "download") + ": " + t.getMessage());
    }

    private static void toast(final Context ctx, final String msg) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                } catch (RuntimeException ignored) {
                    // no UI available
                }
            }
        });
    }

    static final String CHANNEL = "nmexport_done";

    static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Saved downloads",
                        NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private static void notifyDone(Context ctx, String title, Uri uri) {
        try {
            ensureChannel(ctx);
            Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, view,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Saved to Movies/" + DIR)
                    .setContentText(title)
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(("nmexport" + title).hashCode(), b.build());
            }
        } catch (RuntimeException e) {
            L.w("notification", e);
        }
    }
}

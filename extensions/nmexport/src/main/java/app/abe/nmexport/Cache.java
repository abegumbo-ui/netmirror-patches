package app.abe.nmexport;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;

/**
 * Read access to the app's Media3 SimpleCache (where every download lives as many small span files).
 * Everything is reached by reflection on the obfuscated names of NetMirror 3.1 (AB.ZS0.c.q(ctx) is the
 * app's own cache singleton; getKeys/getCachedSpans keep their Media3 names; a span's fields are
 * a=key, b=position, c=length, d=isCached, e=file).
 */
public final class Cache implements Source {
    /** One contiguous piece of a cached resource. */
    static final class Span {
        final long pos;
        final long len;
        final File file;

        Span(long pos, long len, File file) {
            this.pos = pos;
            this.len = len;
            this.file = file;
        }
    }

    private final Object cache;
    private final Method getKeys;
    private final Method getCachedSpans;
    private final Map<String, List<String>> keysByUrl = new HashMap<>();
    private final Map<String, List<String>> keysByPath = new HashMap<>();

    private Cache(Object cache) throws Exception {
        this.cache = cache;
        this.getKeys = cache.getClass().getMethod("getKeys");
        this.getCachedSpans = cache.getClass().getMethod("getCachedSpans", String.class);
        Set<?> keys = (Set<?>) getKeys.invoke(cache);
        for (Object o : keys) {
            String key = (String) o;
            int hash = key.indexOf("#manifest-validation=");
            String base = hash >= 0 ? key.substring(0, hash) : key;
            add(keysByUrl, base, key);
            add(keysByPath, stripQuery(base), key);
        }
    }

    public static Cache open(Context ctx) throws Exception {
        ClassLoader cl = Cache.class.getClassLoader();
        Class<?> zs0 = Class.forName("AB.ZS0", true, cl);
        Object holder = zs0.getField("c").get(null);
        Object cache = zs0.getMethod("q", Context.class).invoke(holder, ctx.getApplicationContext());
        return new Cache(cache);
    }

    private static void add(Map<String, List<String>> m, String k, String v) {
        List<String> l = m.get(k);
        if (l == null) {
            l = new ArrayList<>();
            m.put(k, l);
        }
        l.add(v);
    }

    static String stripQuery(String u) {
        int q = u.indexOf('?');
        return q >= 0 ? u.substring(0, q) : u;
    }

    /** All spans of the cache entry for this URL (sorted by position), or null when not cached. */
    private List<Span> spans(String url) {
        List<String> candidates = keysByUrl.get(url);
        if (candidates == null) {
            candidates = keysByPath.get(stripQuery(url));
        }
        if (candidates == null) {
            return null;
        }
        List<Span> best = null;
        for (String key : candidates) {
            try {
                NavigableSet<?> set = (NavigableSet<?>) getCachedSpans.invoke(cache, key);
                List<Span> list = new ArrayList<>();
                for (Object s : set) {
                    Class<?> c = s.getClass();
                    boolean cached = (Boolean) field(c, "d").get(s);
                    File f = (File) field(c, "e").get(s);
                    if (!cached || f == null || !f.exists()) {
                        continue;
                    }
                    long pos = (Long) field(c, "b").get(s);
                    long len = (Long) field(c, "c").get(s);
                    list.add(new Span(pos, len > 0 ? len : f.length(), f));
                }
                if (!list.isEmpty() && (best == null || total(list) > total(best))) {
                    best = list;
                }
            } catch (Exception e) {
                L.w("spans " + url, e);
            }
        }
        return best;
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // try the superclass
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static long total(List<Span> l) {
        long t = 0;
        for (Span s : l) {
            t += s.len;
        }
        return t;
    }

    /** Diagnostics: logs cache keys that share the host of this URL, to see how the app names things. */
    public void logKeysLike(String url) {
        try {
            String host = new java.net.URL(url).getHost();
            int shown = 0;
            for (String base : keysByUrl.keySet()) {
                if (base.contains(host) && shown++ < 12) {
                    L.i("  cache has: " + base);
                }
            }
            L.i("  cache has " + keysByUrl.size() + " keys in total, " + shown + " for host " + host);
        } catch (Exception e) {
            L.w("logKeysLike", e);
        }
    }

    /** Test harness only: stores a whole file in the cache as one span under this key. */
    public void put(String key, File data) throws Exception {
        Method lock = cache.getClass().getMethod("g", String.class, long.class, long.class); // startReadWriteNonBlocking
        Object hole = lock.invoke(cache, key, 0L, data.length());
        if (hole == null) {
            throw new IOException("cache entry is busy: " + key);
        }
        if ((Boolean) field(hole.getClass(), "d").get(hole)) {
            return; // already cached
        }
        Method start = cache.getClass().getMethod("startFile", String.class, long.class, long.class);
        File target = (File) start.invoke(cache, key, 0L, data.length());
        try (java.io.FileInputStream in = new java.io.FileInputStream(data);
             java.io.FileOutputStream out = new java.io.FileOutputStream(target)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        Method commit = null;
        for (Method m : cache.getClass().getMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if (m.getName().equals("h") && pt.length == 2 && pt[0] == File.class && pt[1] == long.class) {
                commit = m;
            }
        }
        if (commit == null) {
            throw new NoSuchMethodException("commitFile (h)");
        }
        commit.invoke(cache, target, data.length());
        for (Method m : cache.getClass().getMethods()) { // releaseHoleSpan(CacheSpan) is "l"
            Class<?>[] pt = m.getParameterTypes();
            if (m.getName().equals("l") && pt.length == 1 && pt[0].isInstance(hole)) {
                m.invoke(cache, hole);
            }
        }
    }

    @Override
    public boolean has(String url) {
        List<Span> s = spans(url);
        return s != null && !s.isEmpty();
    }

    /** Number of bytes available from the start of the resource without a gap, or -1 when not cached. */
    @Override
    public long contiguousLength(String url) {
        List<Span> s = spans(url);
        if (s == null || s.isEmpty()) {
            return -1;
        }
        long end = 0;
        for (Span sp : s) {
            if (sp.pos > end) {
                break;
            }
            end = Math.max(end, sp.pos + sp.len);
        }
        return end;
    }

    /** Writes bytes [off, off+len) of the resource (len &lt; 0: to the end) to out. */
    @Override
    public void copy(String url, long off, long len, OutputStream out) throws IOException {
        List<Span> list = spans(url);
        if (list == null) {
            throw new IOException("not cached: " + url);
        }
        long pos = off;
        long remaining = len < 0 ? Long.MAX_VALUE : len;
        byte[] buf = new byte[256 * 1024];
        while (remaining > 0) {
            Span cover = null;
            for (Span sp : list) {
                if (sp.pos <= pos && pos < sp.pos + sp.len) {
                    cover = sp;
                    break;
                }
            }
            if (cover == null) {
                if (len < 0) {
                    return; // reached the end of what is cached
                }
                throw new IOException("gap at " + pos + " in " + url);
            }
            long fileOffset = pos - cover.pos;
            long canRead = Math.min(remaining, cover.len - fileOffset);
            try (RandomAccessFile raf = new RandomAccessFile(cover.file, "r")) {
                raf.seek(fileOffset);
                while (canRead > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, canRead));
                    if (n < 0) {
                        throw new IOException("short span file " + cover.file);
                    }
                    out.write(buf, 0, n);
                    canRead -= n;
                    pos += n;
                    if (remaining != Long.MAX_VALUE) {
                        remaining -= n;
                    }
                }
            }
            if (remaining == Long.MAX_VALUE) {
                continue;
            }
        }
    }

    @Override
    public byte[] readAll(String url, int max) throws IOException {
        long have = contiguousLength(url);
        if (have < 0) {
            throw new IOException("not cached: " + url);
        }
        if (have > max) {
            throw new IOException("too large: " + url);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream((int) have);
        copy(url, 0, have, bos);
        return bos.toByteArray();
    }
}

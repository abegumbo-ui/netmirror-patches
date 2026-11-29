package app.abe.nmexport;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** HLS playlist parsing and "glue the downloaded segments of one playlist into a single file". */
final class Hls {
    private Hls() {
    }

    static final class Variant {
        String url;
        long bandwidth;
        String audioGroup;
        String codecs = "";
    }

    static final class Rendition {
        String type;
        String group;
        String name;
        String language;
        String url; // absolute, null for in-stream renditions
    }

    static final class Master {
        final List<Variant> variants = new ArrayList<>();
        final List<Rendition> renditions = new ArrayList<>();
    }

    static final class Key {
        String uri; // absolute
        byte[] iv;  // null: derive from the media sequence number
    }

    static final class Seg {
        String url;
        long off = -1;
        long len = -1;
        Key key;
        long seq;
    }

    static final class Media {
        Seg init;
        final List<Seg> segs = new ArrayList<>();
        boolean unsupportedCrypto;
    }

    private static final Pattern ATTR = Pattern.compile("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)");

    static boolean isHls(byte[] head) {
        String s = new String(head, 0, Math.min(head.length, 64)).trim();
        return s.startsWith("#EXTM3U");
    }

    static boolean isMaster(String text) {
        return text.contains("#EXT-X-STREAM-INF");
    }

    static String resolve(String base, String ref) {
        try {
            return new URL(new URL(base), ref).toString();
        } catch (Exception e) {
            return ref;
        }
    }

    static Map<String, String> attrs(String line) {
        Map<String, String> m = new HashMap<>();
        Matcher mt = ATTR.matcher(line);
        while (mt.find()) {
            String v = mt.group(2);
            if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
                v = v.substring(1, v.length() - 1);
            }
            m.put(mt.group(1), v);
        }
        return m;
    }

    static Master parseMaster(String text, String baseUrl) {
        Master m = new Master();
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                Map<String, String> a = attrs(line.substring(line.indexOf(':') + 1));
                Variant v = new Variant();
                try {
                    v.bandwidth = Long.parseLong(a.containsKey("BANDWIDTH") ? a.get("BANDWIDTH") : "0");
                } catch (NumberFormatException e) {
                    v.bandwidth = 0;
                }
                v.audioGroup = a.get("AUDIO");
                v.codecs = a.containsKey("CODECS") ? a.get("CODECS") : "";
                for (int j = i + 1; j < lines.length; j++) {
                    String next = lines[j].trim();
                    if (next.isEmpty() || next.startsWith("#")) {
                        continue;
                    }
                    v.url = resolve(baseUrl, next);
                    i = j;
                    break;
                }
                if (v.url != null) {
                    m.variants.add(v);
                }
            } else if (line.startsWith("#EXT-X-MEDIA:")) {
                Map<String, String> a = attrs(line.substring(line.indexOf(':') + 1));
                Rendition r = new Rendition();
                r.type = a.get("TYPE");
                r.group = a.get("GROUP-ID");
                r.name = a.get("NAME");
                r.language = a.get("LANGUAGE");
                String uri = a.get("URI");
                r.url = uri == null ? null : resolve(baseUrl, uri);
                m.renditions.add(r);
            }
        }
        return m;
    }

    static Media parseMedia(String text, String baseUrl) {
        Media m = new Media();
        String[] lines = text.split("\\r?\\n");
        long seq = 0;
        Key key = null;
        long pendingLen = -1;
        long pendingOff = -1;
        Map<String, Long> nextOffset = new HashMap<>();
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                try {
                    seq = Long.parseLong(line.substring(line.indexOf(':') + 1).trim());
                } catch (NumberFormatException ignored) {
                    seq = 0;
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                Map<String, String> a = attrs(line.substring(line.indexOf(':') + 1));
                String method = a.containsKey("METHOD") ? a.get("METHOD") : "NONE";
                if ("NONE".equals(method)) {
                    key = null;
                } else if ("AES-128".equals(method) && a.get("URI") != null) {
                    key = new Key();
                    key.uri = resolve(baseUrl, a.get("URI"));
                    key.iv = parseIv(a.get("IV"));
                } else {
                    m.unsupportedCrypto = true; // SAMPLE-AES, DRM key formats
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Map<String, String> a = attrs(line.substring(line.indexOf(':') + 1));
                if (m.init == null && a.get("URI") != null) {
                    Seg s = new Seg();
                    s.url = resolve(baseUrl, a.get("URI"));
                    String br = a.get("BYTERANGE");
                    if (br != null) {
                        long[] r = range(br, 0);
                        s.len = r[0];
                        s.off = r[1];
                    }
                    m.init = s;
                }
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                String v = line.substring(line.indexOf(':') + 1).trim();
                pendingLen = Long.parseLong(v.contains("@") ? v.substring(0, v.indexOf('@')) : v);
                pendingOff = v.contains("@") ? Long.parseLong(v.substring(v.indexOf('@') + 1)) : -2;
            } else if (!line.startsWith("#")) {
                Seg s = new Seg();
                s.url = resolve(baseUrl, line);
                s.key = key;
                s.seq = seq++;
                if (pendingLen >= 0) {
                    s.len = pendingLen;
                    if (pendingOff >= 0) {
                        s.off = pendingOff;
                    } else {
                        Long prev = nextOffset.get(s.url);
                        s.off = prev == null ? 0 : prev;
                    }
                    nextOffset.put(s.url, s.off + s.len);
                    pendingLen = -1;
                    pendingOff = -1;
                }
                m.segs.add(s);
            }
        }
        return m;
    }

    /** "len@off" or "len" (offset taken from the second argument). */
    private static long[] range(String br, long defaultOff) {
        if (br.contains("@")) {
            return new long[]{Long.parseLong(br.substring(0, br.indexOf('@'))),
                    Long.parseLong(br.substring(br.indexOf('@') + 1))};
        }
        return new long[]{Long.parseLong(br), defaultOff};
    }

    private static byte[] parseIv(String hex) {
        if (hex == null) {
            return null;
        }
        String h = hex.startsWith("0x") || hex.startsWith("0X") ? hex.substring(2) : hex;
        if (h.length() > 32) {
            return null;
        }
        while (h.length() < 32) {
            h = "0" + h;
        }
        byte[] iv = new byte[16];
        for (int i = 0; i < 16; i++) {
            iv[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return iv;
    }

    /** True when every segment of the playlist is in the cache (so it was one of the downloaded tracks). */
    static boolean complete(Media m, Source s) {
        if (m.segs.isEmpty()) {
            return false;
        }
        if (m.init != null && !s.has(m.init.url)) {
            return false;
        }
        for (Seg seg : m.segs) {
            if (!s.has(seg.url)) {
                return false;
            }
        }
        return true;
    }

    /** Glues init segment + all segments into one file (decrypting AES-128 on the way). */
    static long writeTo(Media m, Source s, File out) throws IOException {
        long written = 0;
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            if (m.init != null) {
                written += writeSeg(m.init, s, os);
            }
            for (Seg seg : m.segs) {
                written += writeSeg(seg, s, os);
            }
        }
        return written;
    }

    private static long writeSeg(Seg seg, Source s, OutputStream os) throws IOException {
        if (seg.key == null) {
            CountingStream cs = new CountingStream(os);
            s.copy(seg.url, seg.off < 0 ? 0 : seg.off, seg.len, cs);
            return cs.count;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        s.copy(seg.url, seg.off < 0 ? 0 : seg.off, seg.len, bos);
        byte[] key = s.readAll(seg.key.uri, 64);
        byte[] iv = seg.key.iv;
        if (iv == null) {
            iv = new byte[16];
            long q = seg.seq;
            for (int i = 15; i >= 8; i--) {
                iv[i] = (byte) (q & 0xff);
                q >>= 8;
            }
        }
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] plain = c.doFinal(bos.toByteArray());
            os.write(plain);
            return plain.length;
        } catch (Exception e) {
            throw new IOException("AES-128 decrypt failed: " + e);
        }
    }

    private static final class CountingStream extends OutputStream {
        final OutputStream inner;
        long count;

        CountingStream(OutputStream inner) {
            this.inner = inner;
        }

        @Override
        public void write(int b) throws IOException {
            inner.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            inner.write(b, off, len);
            count += len;
        }
    }
}

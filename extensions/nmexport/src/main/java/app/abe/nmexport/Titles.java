package app.abe.nmexport;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds a readable name for a download: from the request's own data, else from the app's stored task. */
final class Titles {
    private Titles() {
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Pattern SUBJECT = Pattern.compile("\"subjectTitle\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern EPISODE = Pattern.compile("\"episodeTitle\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    static String nameFor(Context c, Rows.Row row) {
        String t = fromData(row.data);
        if (t == null) {
            t = fromStorage(c, row.id);
        }
        if (t == null || t.trim().isEmpty()) {
            String id = row.id == null ? "download" : row.id;
            t = "NetMirror " + (id.length() > 40 ? id.substring(id.length() - 40) : id);
        }
        return sanitize(t);
    }

    private static String fromData(byte[] data) {
        if (data == null || data.length == 0 || data.length > 8192) {
            return null;
        }
        String s = new String(data, UTF8).trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.startsWith("{")) {
            String subj = firstGroup(SUBJECT, s, 0);
            String ep = firstGroup(EPISODE, s, 0);
            return join(subj, ep);
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 32 && ch != '\t') {
                return null; // binary
            }
        }
        return s.length() <= 200 ? s : s.substring(0, 200);
    }

    private static String fromStorage(Context c, String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        File base = c.getFilesDir().getParentFile();
        String[] dirs = {"files", "shared_prefs", "files/datastore", "app_flutter", "no_backup"};
        for (String d : dirs) {
            String r = scan(new File(base, d), id, 0);
            if (r != null) {
                return r;
            }
        }
        return null;
    }

    private static String scan(File f, String id, int depth) {
        if (f == null || !f.exists() || depth > 3) {
            return null;
        }
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids == null) {
                return null;
            }
            for (File k : kids) {
                if ("downloads".equals(k.getName()) || "offline_subtitles".equals(k.getName())) {
                    continue;
                }
                String r = scan(k, id, depth + 1);
                if (r != null) {
                    return r;
                }
            }
            return null;
        }
        if (f.length() == 0 || f.length() > 6L * 1024 * 1024) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            String s = new String(b, 0, off, UTF8);
            int at = s.indexOf(id);
            if (at < 0) {
                return null;
            }
            String subj = nearest(SUBJECT, s, at);
            String ep = nearest(EPISODE, s, at);
            return join(subj, ep);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The match of p closest to position at, within 4000 characters. */
    private static String nearest(Pattern p, String s, int at) {
        Matcher m = p.matcher(s);
        String best = null;
        int bestDist = 4000;
        while (m.find()) {
            int d = Math.abs(m.start() - at);
            if (d < bestDist) {
                bestDist = d;
                best = unescape(m.group(1));
            }
        }
        return best;
    }

    private static String firstGroup(Pattern p, String s, int from) {
        Matcher m = p.matcher(s);
        return m.find(from) ? unescape(m.group(1)) : null;
    }

    private static String join(String subject, String episode) {
        boolean s = subject != null && !subject.trim().isEmpty();
        boolean e = episode != null && !episode.trim().isEmpty() && !episode.equals(subject);
        if (s && e) {
            return subject.trim() + " - " + episode.trim();
        }
        if (s) {
            return subject.trim();
        }
        return e ? episode.trim() : null;
    }

    private static String unescape(String j) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < j.length(); i++) {
            char ch = j.charAt(i);
            if (ch == '\\' && i + 1 < j.length()) {
                char n = j.charAt(++i);
                switch (n) {
                    case 'n':
                    case 't':
                    case 'r':
                        sb.append(' ');
                        break;
                    case 'u':
                        if (i + 4 < j.length()) {
                            try {
                                sb.append((char) Integer.parseInt(j.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException e) {
                                sb.append('u');
                            }
                        }
                        break;
                    default:
                        sb.append(n);
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    static String sanitize(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("\\s+", " ").trim();
        while (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        if (s.length() > 120) {
            s = s.substring(0, 120).trim();
        }
        return s.isEmpty() ? "NetMirror video" : s;
    }
}

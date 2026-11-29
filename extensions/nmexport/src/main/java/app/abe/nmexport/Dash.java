package app.abe.nmexport;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** Just enough DASH (MPD) to list the segments of each representation the app downloaded. */
final class Dash {
    private Dash() {
    }

    static final class Rep {
        String id;
        String type; // video, audio, text
        long bandwidth;
        String mime = "";
        String codecs = "";
        boolean drm;
        final Hls.Media media = new Hls.Media();
    }

    static boolean isDash(byte[] head) {
        String s = new String(head, 0, Math.min(head.length, 400));
        return s.contains("<MPD");
    }

    static List<Rep> parse(String xml, String mpdUrl) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
        Element mpd = doc.getDocumentElement();
        double totalDuration = duration(mpd.getAttribute("mediaPresentationDuration"));
        String mpdBase = baseUrl(mpd, mpdUrl);

        Map<String, Rep> merged = new LinkedHashMap<>();
        NodeList periods = mpd.getElementsByTagName("Period");
        for (int p = 0; p < periods.getLength(); p++) {
            Element period = (Element) periods.item(p);
            double periodDuration = duration(period.getAttribute("duration"));
            if (periodDuration <= 0) {
                periodDuration = totalDuration;
            }
            String periodBase = baseUrl(period, mpdBase);
            for (Element as : children(period, "AdaptationSet")) {
                String asBase = baseUrl(as, periodBase);
                String asType = typeOf(as);
                boolean asDrm = !children(as, "ContentProtection").isEmpty();
                for (Element rep : children(as, "Representation")) {
                    String type = asType != null ? asType : typeOf(rep);
                    if (type == null || "text".equals(type)) {
                        continue;
                    }
                    Rep r = new Rep();
                    r.id = rep.getAttribute("id");
                    r.type = type;
                    r.bandwidth = parseLong(rep.getAttribute("bandwidth"));
                    r.mime = firstNonEmpty(rep.getAttribute("mimeType"), as.getAttribute("mimeType"));
                    r.codecs = firstNonEmpty(rep.getAttribute("codecs"), as.getAttribute("codecs"));
                    r.drm = asDrm || !children(rep, "ContentProtection").isEmpty();
                    String repBase = baseUrl(rep, asBase);
                    fillSegments(r, rep, as, repBase, periodDuration);
                    String k = r.type + "|" + r.id;
                    Rep existing = merged.get(k);
                    if (existing == null) {
                        merged.put(k, r);
                    } else {
                        existing.media.segs.addAll(r.media.segs); // later period of the same representation
                    }
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    private static void fillSegments(Rep r, Element rep, Element as, String base, double periodDuration) {
        Element tpl = first(rep, "SegmentTemplate");
        if (tpl == null) {
            tpl = first(as, "SegmentTemplate");
        }
        Element list = first(rep, "SegmentList");
        if (list == null) {
            list = first(as, "SegmentList");
        }
        if (tpl != null) {
            long timescale = Math.max(1, parseLongOr(tpl.getAttribute("timescale"), 1));
            long startNumber = parseLongOr(tpl.getAttribute("startNumber"), 1);
            String init = tpl.getAttribute("initialization");
            String media = tpl.getAttribute("media");
            if (!init.isEmpty()) {
                Hls.Seg s = new Hls.Seg();
                s.url = Hls.resolve(base, template(init, r, 0, 0));
                r.media.init = s;
            }
            Element timeline = first(tpl, "SegmentTimeline");
            long number = startNumber;
            if (timeline != null) {
                long time = 0;
                boolean first = true;
                for (Element s : children(timeline, "S")) {
                    String t = s.getAttribute("t");
                    if (!t.isEmpty()) {
                        time = Long.parseLong(t);
                    } else if (first) {
                        time = 0;
                    }
                    first = false;
                    long d = parseLong(s.getAttribute("d"));
                    long repeat = parseLongOr(s.getAttribute("r"), 0);
                    if (repeat < 0) {
                        // until the end of the period
                        double end = periodDuration * timescale;
                        repeat = d > 0 ? (long) Math.ceil((end - time) / d) - 1 : 0;
                    }
                    for (long i = 0; i <= repeat; i++) {
                        Hls.Seg seg = new Hls.Seg();
                        seg.url = Hls.resolve(base, template(media, r, number, time));
                        r.media.segs.add(seg);
                        number++;
                        time += d;
                    }
                }
            } else {
                long d = parseLong(tpl.getAttribute("duration"));
                if (d > 0 && periodDuration > 0) {
                    long count = (long) Math.ceil(periodDuration * timescale / d);
                    for (long i = 0; i < count; i++) {
                        Hls.Seg seg = new Hls.Seg();
                        seg.url = Hls.resolve(base, template(media, r, number, i * d));
                        r.media.segs.add(seg);
                        number++;
                    }
                }
            }
            return;
        }
        if (list != null) {
            Element init = first(list, "Initialization");
            if (init != null && !init.getAttribute("sourceURL").isEmpty()) {
                Hls.Seg s = new Hls.Seg();
                s.url = Hls.resolve(base, init.getAttribute("sourceURL"));
                r.media.init = s;
            }
            for (Element u : children(list, "SegmentURL")) {
                Hls.Seg seg = new Hls.Seg();
                seg.url = Hls.resolve(base, u.getAttribute("media"));
                r.media.segs.add(seg);
            }
            return;
        }
        // SegmentBase or nothing: the whole representation is one file at its BaseURL.
        Hls.Seg seg = new Hls.Seg();
        seg.url = base;
        r.media.segs.add(seg);
    }

    private static final Pattern TOKEN = Pattern.compile("\\$(RepresentationID|Number|Bandwidth|Time)(%0\\d+d)?\\$|\\$\\$");

    static String template(String t, Rep r, long number, long time) {
        Matcher m = TOKEN.matcher(t);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String repl;
            if (m.group(0).equals("$$")) {
                repl = "$";
            } else {
                String name = m.group(1);
                String fmt = m.group(2);
                long v;
                if ("RepresentationID".equals(name)) {
                    repl = r.id;
                    m.appendReplacement(sb, Matcher.quoteReplacement(repl));
                    continue;
                } else if ("Number".equals(name)) {
                    v = number;
                } else if ("Bandwidth".equals(name)) {
                    v = r.bandwidth;
                } else {
                    v = time;
                }
                repl = fmt != null ? String.format(fmt, v) : Long.toString(v);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String typeOf(Element e) {
        String ct = e.getAttribute("contentType");
        if (!ct.isEmpty()) {
            return ct;
        }
        String mime = e.getAttribute("mimeType");
        if (mime.startsWith("video/")) {
            return "video";
        }
        if (mime.startsWith("audio/")) {
            return "audio";
        }
        if (mime.startsWith("text/") || mime.contains("ttml") || mime.contains("vtt")) {
            return "text";
        }
        return null;
    }

    private static String baseUrl(Element e, String parent) {
        List<Element> bases = children(e, "BaseURL");
        if (bases.isEmpty()) {
            return parent;
        }
        String ref = bases.get(0).getTextContent().trim();
        return ref.isEmpty() ? parent : Hls.resolve(parent, ref);
    }

    private static List<Element> children(Element e, String name) {
        List<Element> out = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && ((Element) n).getTagName().equals(name)) {
                out.add((Element) n);
            }
        }
        return out;
    }

    private static Element first(Element e, String name) {
        List<Element> l = children(e, name);
        return l.isEmpty() ? null : l.get(0);
    }

    private static String firstNonEmpty(String a, String b) {
        return a != null && !a.isEmpty() ? a : (b == null ? "" : b);
    }

    private static long parseLong(String s) {
        return parseLongOr(s, 0);
    }

    private static long parseLongOr(String s, long dflt) {
        try {
            return s == null || s.isEmpty() ? dflt : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    /** ISO 8601 duration such as PT1H23M4.5S, in seconds (0 when absent). */
    static double duration(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        Matcher m = Pattern.compile("P(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:([\\d.]+)S)?)?").matcher(s);
        if (!m.matches()) {
            return 0;
        }
        double d = 0;
        if (m.group(1) != null) {
            d += Long.parseLong(m.group(1)) * 86400.0;
        }
        if (m.group(2) != null) {
            d += Long.parseLong(m.group(2)) * 3600.0;
        }
        if (m.group(3) != null) {
            d += Long.parseLong(m.group(3)) * 60.0;
        }
        if (m.group(4) != null) {
            d += Double.parseDouble(m.group(4));
        }
        return d;
    }
}

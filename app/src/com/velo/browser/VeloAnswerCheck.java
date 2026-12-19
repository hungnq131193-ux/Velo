package com.velo.browser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.3.4: checks an assistant answer on the phone, without another request: puts the source numbers Google
 * reported at the sentences they support, compares the figures in the answer with the data that was read, and
 * marks sentences with figures nobody vouches for. Pure Java (JVM tests).
 */
final class VeloAnswerCheck {

    static final String UNVERIFIED = " (chưa kiểm chứng)";
    static final String NO_DATA = "Mình không lấy được dữ liệu lúc này nên không trả lời theo trí nhớ, tránh đưa số cũ "
            + "hoặc sai. Bạn kiểm tra mạng rồi hỏi lại sau ít phút nhé.";
    static final String WEB_OFF = "Câu này cần dữ liệu mới, mà \"Trợ lý tìm trên web\" đang tắt nên mình không lấy được "
            + "dữ liệu. Bật lại ở nút \"Tìm trên web\" phía dưới rồi hỏi lại nhé.";

    /** Beyond this many figures the sum / difference test would match almost anything. */
    private static final int MAX_PAIRS = 60;

    private static final Pattern CITE = Pattern.compile("\\[\\d{1,2}(?:\\s*,\\s*\\d{1,2})*\\]");
    /** Dates and clock times are not figures to compare (01/12/2026, 06:30, 2026-12-18). */
    private static final Pattern DATE_TIME = Pattern.compile(
            "\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b|\\b\\d{1,4}[/-]\\d{1,2}(?:[/-]\\d{1,4})?\\b|\\b\\d{1,2}h\\d{0,2}\\b"
                    + "|(?i:ngày|tháng|năm|quý|lúc)\\s+\\d{1,4}(?:[/-]\\d{1,4}){0,2}\\b");
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\p{L}\\d])\\d[\\d.,]*(?:\\s*(?i:nghìn|ngàn|triệu|tỷ|tỉ|k|tr)\\b)?", Pattern.UNICODE_CASE);

    private VeloAnswerCheck() {
    }

    // ------------------------------------------------------------------ sources at the right sentence

    /**
     * Adds "[n]" behind every passage named in {@code groundingSupports}. {@code sources} ({label, url}) already
     * shown keep their number; newly cited ones are appended as "[n] title".
     */
    static String cite(String text, String groundingJson, List<String[]> sources, int firstNew) {
        Object meta = MiniJson.path(MiniJson.parse(groundingJson), "candidates", 0, "groundingMetadata");
        List<Object> chunks = MiniJson.arr(MiniJson.get(meta, "groundingChunks"));
        List<Object> supports = MiniJson.arr(MiniJson.get(meta, "groundingSupports"));
        if (chunks == null || supports == null || text == null) {
            return text;
        }
        TreeMap<Integer, List<Integer>> at = new TreeMap<Integer, List<Integer>>();
        int next = firstNew;
        for (Object s : supports) {
            int end = segmentEnd(text, MiniJson.get(s, "segment"));
            List<Object> idx = MiniJson.arr(MiniJson.get(s, "groundingChunkIndices"));
            if (end < 0 || idx == null) {
                continue;
            }
            for (Object o : idx) {
                if (!(o instanceof Number)) {
                    continue;
                }
                String[] src = VeloAssistant.chunkSource(MiniJson.at(chunks, ((Number) o).intValue()));
                if (src == null) {
                    continue;
                }
                int n = numberOf(sources, src[1]);
                if (n < 0) {
                    n = next++;
                    sources.add(new String[]{"[" + n + "] " + src[0], src[1]});
                }
                List<Integer> here = at.get(end);
                if (here == null) {
                    here = new ArrayList<Integer>();
                    at.put(end, here);
                }
                if (!here.contains(n)) {
                    here.add(n);
                }
            }
        }
        StringBuilder b = new StringBuilder(text);
        for (Integer pos : at.descendingKeySet()) {
            StringBuilder mark = new StringBuilder(" ");
            for (Integer n : at.get(pos)) {
                mark.append('[').append(n).append(']');
            }
            b.insert(pos, mark);
        }
        return b.toString();
    }

    private static int numberOf(List<String[]> sources, String url) {
        for (String[] s : sources) {
            Matcher m = Pattern.compile("^\\[(\\d+)\\]").matcher(s[0]);
            if (s[1].equals(url) && m.find()) {
                return Integer.parseInt(m.group(1));
            }
        }
        return -1;
    }

    /** Where the passage ends in {@code text}: by its own words, else by Gemini's UTF-8 byte offset. */
    static int segmentEnd(String text, Object segment) {
        String part = MiniJson.str(MiniJson.get(segment, "text"));
        Object e = MiniJson.get(segment, "endIndex");
        int byByte = e instanceof Number ? charIndex(text, ((Number) e).intValue()) : -1;
        int end = -1;
        if (part != null && !part.trim().isEmpty()) {
            String p = part.trim();
            // the same words may appear twice: take the occurrence nearest to the reported offset
            for (int i = text.indexOf(p); i >= 0; i = text.indexOf(p, i + 1)) {
                int x = i + p.length();
                if (end < 0 || (byByte >= 0 && Math.abs(x - byByte) < Math.abs(end - byByte))) {
                    end = x;
                }
            }
            if (end < 0) {
                return -1; // the text was changed (an action line removed): better no number than a wrong one
            }
        } else {
            end = byByte;
        }
        while (end > 0 && end < text.length() && text.charAt(end) == '*') {
            end++;
        }
        return end;
    }

    static int charIndex(String text, int bytes) {
        int n = 0;
        for (int i = 0; i < text.length(); ) {
            if (n >= bytes) {
                return i;
            }
            int cp = text.codePointAt(i);
            n += new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            i += Character.charCount(cp);
        }
        return text.length();
    }

    // ------------------------------------------------------------------ figures against the data

    /** Figures in {@code answer} found neither in {@code facts} nor simply computed from them. */
    static List<String> unknownNumbers(String answer, String facts) {
        List<Double> known = new ArrayList<Double>();
        for (String t : numbers(facts)) {
            known.addAll(values(t));
        }
        List<String> out = new ArrayList<String>();
        for (String t : numbers(answer)) {
            if (!trivial(t) && !supported(t, known) && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    private static List<String> numbers(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) {
            return out;
        }
        String t = DATE_TIME.matcher(CITE.matcher(text).replaceAll(" ")).replaceAll(" ");
        t = t.replace("**", "").replaceAll("(?m)^\\s*\\d{1,2}[.)]\\s", " ");
        Matcher m = NUMBER.matcher(t);
        while (m.find()) {
            out.add(m.group().replaceAll("[.,]+$", "").trim());
        }
        return out;
    }

    /** Small whole numbers are counts ("3 ngày tới", "2 lựa chọn"), not data. */
    private static boolean trivial(String token) {
        return token.matches("\\d{1,2}") && Integer.parseInt(token) <= 12;
    }

    /** Every reading of a written number: 135.500 is 135500 in Vietnamese and 135.5 in raw feeds. */
    static List<Double> values(String token) {
        List<Double> out = new ArrayList<Double>();
        String t = token.toLowerCase(Locale.ROOT).trim();
        double unit = 1;
        Matcher u = Pattern.compile("\\s*(nghìn|ngàn|k|triệu|tr|tỷ|tỉ)$").matcher(t);
        if (u.find()) {
            String w = u.group(1);
            unit = w.startsWith("tr") ? 1e6 : w.equals("tỷ") || w.equals("tỉ") ? 1e9 : 1e3;
            t = t.substring(0, u.start());
        }
        t = t.replaceAll("[.,]+$", "");
        int seps = t.length() - t.replaceAll("[.,]", "").length();
        if (seps == 0) {
            add(out, t, unit);
            return out;
        }
        int last = Math.max(t.lastIndexOf('.'), t.lastIndexOf(','));
        boolean groups = t.matches("\\d{1,3}(?:[.,]\\d{3})+");
        if (groups) {
            add(out, t.replaceAll("[.,]", ""), unit);
        }
        boolean bothKinds = t.indexOf('.') >= 0 && t.indexOf(',') >= 0;
        if (!groups || seps == 1 || bothKinds) {
            add(out, t.substring(0, last).replaceAll("[.,]", "") + "." + t.substring(last + 1), unit);
        }
        return out;
    }

    private static void add(List<Double> out, String plain, double unit) {
        try {
            out.add(Double.parseDouble(plain) * unit);
        } catch (NumberFormatException e) {
            VeloLog.i("VeloAnswerCheck", "not a number: " + plain);
        }
    }

    private static boolean supported(String token, List<Double> known) {
        boolean rounded = token.matches(".*\\p{L}$");
        for (double v : values(token)) {
            for (double k : known) {
                // "135,5 triệu" may be a rounding of 135.480.000
                if (near(v, k, rounded ? 0.006 : 0.0005) || Math.abs(v - Math.rint(k)) < 1e-9
                        // feeds quote in thousands / millions; 1 lượng = 10 chỉ
                        || near(v, k * 1e3, 0.0005) || near(v, k * 1e6, 0.0005)
                        || near(v, k * 10, 0.0005) || near(v, k / 10, 0.0005)) {
                    return true;
                }
            }
            int n = Math.min(MAX_PAIRS, known.size());
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    double a = known.get(i);
                    double b = known.get(j);
                    if (i != j && a > b && (near(v, a - b, 0.0005)
                            || (b > 0 && v < 100 && Math.abs(v - (a - b) / b * 100) < 0.06))) {
                        return true;
                    }
                    if (i <= j && (near(v, a * b, 0.0005) || near(v, a + b, 0.0005))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean near(double a, double b, double rel) {
        return Math.abs(a - b) <= Math.max(1e-9, Math.abs(b) * rel);
    }

    // ------------------------------------------------------------------ sentences without a source

    /**
     * Marks each sentence that states a figure nobody vouches for: not in {@code facts} (what Velo read), and
     * without a source number when those numbers come from Google ({@code trustCites}; the ones the model
     * writes itself prove nothing). Sentences without figures are left alone: greetings and advice would
     * otherwise all carry the mark. {@code unknown} collects the figures.
     */
    static String markUnsourced(String text, String facts, boolean trustCites, List<String> unknown) {
        StringBuilder out = new StringBuilder(text.length() + 64);
        String[] lines = text.split("\n", -1);
        for (int li = 0; li < lines.length; li++) {
            if (li > 0) {
                out.append('\n');
            }
            // a sentence ends at . ! ? before a space; source numbers behind the stop still belong to it
            Matcher m = Pattern.compile(".+?(?:[.!?…](?:\\*\\*)?(?:\\s*\\[\\d{1,2}\\])*(?=\\s)|$)").matcher(lines[li]);
            int from = 0;
            while (m.find()) {
                out.append(lines[li], from, m.start()).append(m.group());
                from = m.end();
                String s = m.group();
                if (s.trim().endsWith("?") || !hasFigures(s) || (trustCites && CITE.matcher(s).find())) {
                    continue;
                }
                List<String> bad = unknownNumbers(s, facts);
                if (!bad.isEmpty()) {
                    out.append(UNVERIFIED);
                    for (String x : bad) {
                        if (!unknown.contains(x)) {
                            unknown.add(x);
                        }
                    }
                }
            }
            out.append(lines[li].substring(from));
        }
        return out.toString();
    }

    /**
     * The whole check. {@code read}: the documents or page given to the model, null when it had none;
     * {@code known}: the question, the conversation and the phone status (figures from there are fine too).
     * Returns {text to show, warning line or null}; {@code sources} gains the newly cited ones.
     */
    static String[] review(String text, String grounding, List<String[]> sources, int firstNew, String read,
                           String known) {
        String shown = grounding == null ? text : cite(text, grounding, sources, firstNew);
        if (read == null && grounding == null) {
            return new String[]{shown, sources.isEmpty() && !unknownNumbers(text, known).isEmpty()
                    ? "Trả lời theo hiểu biết của mô hình, chưa đối chiếu nguồn." : null};
        }
        List<String> unknown = new ArrayList<String>();
        shown = markUnsourced(shown, (read == null ? "" : read) + "\n" + known, grounding != null, unknown);
        return new String[]{shown, read == null ? null : numberWarning(unknown)};
    }

    static String join(String a, String b) {
        return a == null ? b : b == null ? a : a + "\n" + b;
    }

    static boolean hasFigures(String text) {
        for (String t : numbers(text)) {
            if (!trivial(t)) {
                return true;
            }
        }
        return false;
    }

    /** The line under an answer when figures do not match the data, or null. */
    static String numberWarning(List<String> unknown) {
        if (unknown.isEmpty()) {
            return null;
        }
        StringBuilder b = new StringBuilder("Cẩn thận: không thấy trong nguồn đã đọc các số ");
        for (int i = 0; i < unknown.size() && i < 5; i++) {
            b.append(i > 0 ? "; " : "").append(unknown.get(i));
        }
        return b.append(unknown.size() > 5 ? "…" : "").append(". Bấm Kiểm chứng lại hoặc mở nguồn để xem.").toString();
    }
}

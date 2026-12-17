package com.velo.browser;

/**
 * 1.2.9: the last navigation / pop-up decisions around a tap on a video (memory only, never written to
 * disk). "Lá chắn › Nhật ký chuyển trang" shares it as text, so a site that still jumps can be looked at
 * without guessing how it moved.
 */
final class VeloJumpLog {

    static final int MAX = 60;
    private static final java.util.ArrayDeque<String> LINES = new java.util.ArrayDeque<String>();

    private VeloJumpLog() {
    }

    static void add(String source, String decision, String url) {
        String line = time() + " [" + source + "] " + decision + " " + shortUrl(url);
        synchronized (LINES) {
            LINES.addLast(line);
            while (LINES.size() > MAX) {
                LINES.removeFirst();
            }
        }
    }

    static String dump(String version) {
        StringBuilder b = new StringBuilder("Velo " + version + " - nhật ký chuyển trang\n");
        synchronized (LINES) {
            if (LINES.isEmpty()) {
                b.append("(trống)\n");
            }
            for (String l : LINES) {
                b.append(l).append('\n');
            }
        }
        return b.toString();
    }

    static int size() {
        synchronized (LINES) {
            return LINES.size();
        }
    }

    /** Scheme, host and path (at most 140 characters); the query is kept short. */
    static String shortUrl(String url) {
        if (url == null) {
            return "";
        }
        String u = url.trim();
        int q = u.indexOf('?');
        if (q >= 0 && u.length() - q > 40) {
            u = u.substring(0, q + 40) + "…";
        }
        return u.length() > 140 ? u.substring(0, 140) + "…" : u;
    }

    private static String time() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d.%03d", c.get(java.util.Calendar.HOUR_OF_DAY),
                c.get(java.util.Calendar.MINUTE), c.get(java.util.Calendar.SECOND), c.get(java.util.Calendar.MILLISECOND));
    }
}

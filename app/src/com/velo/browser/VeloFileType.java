package com.velo.browser;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 1.2.6: the real type of a downloaded file. A name guessed from the URL alone is often wrong (image CDNs
 * without an extension, "velo_image" titles, blobs typed application/octet-stream), so every download path
 * checks the response Content-Type and the first bytes of the file and fixes the extension before saving.
 * Pure Java (no Android calls) so the JVM tests can run it.
 */
final class VeloFileType {

    private VeloFileType() {
    }

    private static final Map<String, String> EXT_BY_MIME = new HashMap<String, String>();
    private static final Map<String, String> MIME_BY_EXT = new HashMap<String, String>();

    private static void put(String mime, String ext, String... more) {
        EXT_BY_MIME.put(mime, ext);
        if (!MIME_BY_EXT.containsKey(ext)) {
            MIME_BY_EXT.put(ext, mime);
        }
        for (String e : more) {
            if (e.startsWith(".")) {
                if (!MIME_BY_EXT.containsKey(e)) MIME_BY_EXT.put(e, mime);
            } else if (!EXT_BY_MIME.containsKey(e)) {
                EXT_BY_MIME.put(e, ext);
            }
        }
    }

    static {
        put("image/jpeg", ".jpg", ".jpeg", ".jpe", ".jfif", "image/jpg", "image/pjpeg");
        put("image/png", ".png", "image/apng", "image/x-png");
        put("image/gif", ".gif");
        put("image/webp", ".webp");
        put("image/avif", ".avif");
        put("image/heic", ".heic", "image/heif", ".heif");
        put("image/bmp", ".bmp", "image/x-ms-bmp");
        put("image/svg+xml", ".svg");
        put("image/x-icon", ".ico", "image/vnd.microsoft.icon");
        put("image/tiff", ".tiff", ".tif");
        put("video/mp4", ".mp4", ".m4v");
        put("video/webm", ".webm");
        put("video/x-matroska", ".mkv");
        put("video/quicktime", ".mov");
        put("video/3gpp", ".3gp");
        put("video/mp2t", ".ts");
        put("video/x-msvideo", ".avi");
        put("video/x-flv", ".flv");
        put("audio/mpeg", ".mp3", "audio/mp3");
        put("audio/mp4", ".m4a", "audio/x-m4a", "audio/aac-mp4");
        put("audio/aac", ".aac");
        put("audio/ogg", ".ogg", ".oga");
        put("audio/opus", ".opus");
        put("audio/flac", ".flac", "audio/x-flac");
        put("audio/wav", ".wav", "audio/x-wav", "audio/wave", "audio/vnd.wave");
        put("audio/webm", ".weba");
        put("application/pdf", ".pdf");
        put("application/zip", ".zip", "application/x-zip-compressed");
        put("application/vnd.android.package-archive", ".apk");
        put("application/x-rar-compressed", ".rar", "application/vnd.rar");
        put("application/x-7z-compressed", ".7z");
        put("application/gzip", ".gz", "application/x-gzip");
        put("application/epub+zip", ".epub");
        put("application/json", ".json");
        put("application/msword", ".doc");
        put("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx");
        put("application/vnd.ms-excel", ".xls");
        put("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx");
        put("application/vnd.ms-powerpoint", ".ppt");
        put("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx");
        put("text/plain", ".txt");
        put("text/csv", ".csv");
        put("text/html", ".html", ".htm");
        put("application/vnd.apple.mpegurl", ".m3u8", "application/x-mpegurl", "audio/mpegurl");
    }

    /** "image/jpeg; charset=x" → "image/jpeg"; empty / generic binary → null. */
    static String cleanMime(String header) {
        if (header == null) {
            return null;
        }
        String m = header;
        int semi = m.indexOf(';');
        if (semi >= 0) m = m.substring(0, semi);
        m = m.trim().toLowerCase(Locale.ROOT);
        if (m.isEmpty() || m.indexOf('/') <= 0 || "application/octet-stream".equals(m)
                || "binary/octet-stream".equals(m) || "application/download".equals(m)
                || "application/force-download".equals(m) || "application/x-download".equals(m)
                || m.endsWith("/*")) {
            return null;
        }
        return m;
    }

    /** ".jpg" for "image/jpeg"; null when unknown. */
    static String extForMime(String mime) {
        String m = cleanMime(mime);
        return m == null ? null : EXT_BY_MIME.get(m);
    }

    /** "image/jpeg" for "a.JPG"; null when unknown. */
    static String mimeForName(String name) {
        String e = extOf(name);
        return e == null ? null : MIME_BY_EXT.get(e);
    }

    /** Lower-case extension with the dot (".jpg"), or null. */
    static String extOf(String name) {
        if (name == null) {
            return null;
        }
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        int dot = name.lastIndexOf('.');
        if (dot <= slash + 1 || dot == name.length() - 1 || name.length() - dot > 8) {
            return null;
        }
        String e = name.substring(dot).toLowerCase(Locale.ROOT);
        for (int i = 1; i < e.length(); i++) {
            char c = e.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) return null;
        }
        return e;
    }

    /** The type the first bytes prove; null when they do not say. */
    static String sniff(byte[] b, int len) {
        if (b == null) {
            return null;
        }
        len = Math.min(len, b.length);
        if (len < 4) {
            return null;
        }
        if (u(b, 0) == 0xFF && u(b, 1) == 0xD8 && u(b, 2) == 0xFF) return "image/jpeg";
        if (u(b, 0) == 0x89 && is(b, len, 1, "PNG")) return "image/png";
        if (is(b, len, 0, "GIF8")) return "image/gif";
        if (is(b, len, 0, "RIFF") && is(b, len, 8, "WEBP")) return "image/webp";
        if (is(b, len, 0, "RIFF") && is(b, len, 8, "WAVE")) return "audio/wav";
        if (is(b, len, 0, "RIFF") && is(b, len, 8, "AVI ")) return "video/x-msvideo";
        if (is(b, len, 0, "BM") && len >= 14 && u(b, 6) == 0 && u(b, 7) == 0 && u(b, 8) == 0 && u(b, 9) == 0) {
            return "image/bmp";
        }
        if (u(b, 0) == 0 && u(b, 1) == 0 && u(b, 2) == 1 && u(b, 3) == 0) return "image/x-icon";
        if ((is(b, len, 0, "II") && u(b, 2) == 42 && u(b, 3) == 0)
                || (is(b, len, 0, "MM") && u(b, 2) == 0 && u(b, 3) == 42)) return "image/tiff";
        if (is(b, len, 0, "%PDF")) return "application/pdf";
        if (is(b, len, 4, "ftyp") && len >= 12) return ftyp(new String(b, 8, 4, java.nio.charset.StandardCharsets.ISO_8859_1));
        if (u(b, 0) == 0x1A && u(b, 1) == 0x45 && u(b, 2) == 0xDF && u(b, 3) == 0xA3) {
            return indexOf(b, len, "webm") >= 0 ? "video/webm" : "video/x-matroska";
        }
        if (is(b, len, 0, "ID3")) return "audio/mpeg";
        if (u(b, 0) == 0xFF && (u(b, 1) & 0xF6) == 0xF0) return "audio/aac"; // ADTS
        if (u(b, 0) == 0xFF && (u(b, 1) & 0xE0) == 0xE0 && (u(b, 1) & 0x06) != 0
                && (u(b, 1) & 0x18) != 0x08 && (u(b, 2) >> 4) != 0 && (u(b, 2) >> 4) != 0x0F
                && ((u(b, 2) >> 2) & 3) != 3) {
            return "audio/mpeg"; // frame sync + valid version, bitrate and sample rate
        }
        if (is(b, len, 0, "OggS")) return indexOf(b, len, "OpusHead") >= 0 ? "audio/opus" : "audio/ogg";
        if (is(b, len, 0, "fLaC")) return "audio/flac";
        if (is(b, len, 0, "FLV")) return "video/x-flv";
        if (u(b, 0) == 0x47 && len >= 189 && u(b, 188) == 0x47) return "video/mp2t";
        if (is(b, len, 0, "PK") && u(b, 2) == 3 && u(b, 3) == 4) return "application/zip";
        if (is(b, len, 0, "Rar!")) return "application/x-rar-compressed";
        if (u(b, 0) == '7' && u(b, 1) == 'z' && u(b, 2) == 0xBC && u(b, 3) == 0xAF) return "application/x-7z-compressed";
        if (u(b, 0) == 0x1F && u(b, 1) == 0x8B) return "application/gzip";
        if (is(b, len, 0, "#EXTM3U")) return "application/vnd.apple.mpegurl";
        String head = new String(b, 0, Math.min(len, 512), java.nio.charset.StandardCharsets.ISO_8859_1)
                .trim().toLowerCase(Locale.ROOT);
        if (head.startsWith("<svg") || (head.startsWith("<?xml") && head.contains("<svg"))) return "image/svg+xml";
        if (head.startsWith("<!doctype html") || head.startsWith("<html")) return "text/html";
        return null;
    }

    private static String ftyp(String brand) {
        String br = brand.toLowerCase(Locale.ROOT).trim();
        if (br.startsWith("avif") || br.startsWith("avis")) return "image/avif";
        if (br.startsWith("hei") || br.startsWith("mif1") || br.startsWith("msf1") || br.startsWith("hev")) {
            return "image/heic";
        }
        if (br.startsWith("m4a") || br.startsWith("m4b") || br.startsWith("f4a")) return "audio/mp4";
        if (br.startsWith("qt")) return "video/quicktime";
        if (br.startsWith("3gp") || br.startsWith("3g2")) return "video/3gpp";
        return "video/mp4";
    }

    /** True when the two types are the same file format (".jpeg" vs ".jpg", an .m4v saved as video/mp4). */
    static boolean sameFormat(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String ea = EXT_BY_MIME.get(a);
        String eb = EXT_BY_MIME.get(b);
        return a.equals(b) || (ea != null && ea.equals(eb));
    }

    /** Extensions that say nothing about the content: always replaced when the real type is known. */
    static boolean isPlaceholderExt(String ext) {
        return ext == null || ".bin".equals(ext) || ".tmp".equals(ext) || ".dat".equals(ext)
                || ".php".equals(ext) || ".asp".equals(ext) || ".aspx".equals(ext) || ".jsp".equals(ext)
                || ".cgi".equals(ext) || ".do".equals(ext) || ".action".equals(ext) || ".htm".equals(ext)
                || ".html".equals(ext) || ".download".equals(ext) || ".file".equals(ext) || ".image".equals(ext)
                || ".img".equals(ext) || ".media".equals(ext) || ".m3u8".equals(ext);
    }

    static boolean isMedia(String mime) {
        return mime != null && (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")
                || "application/pdf".equals(mime));
    }

    /**
     * The name with the extension the content really has. A type proven by the first bytes ({@code sniffed})
     * wins over the server's {@code headerMime}; zip-based formats (.apk, .docx, .epub…) keep their extension
     * when only "zip" is known; a server type alone replaces only a placeholder / unknown extension or a media
     * extension of another media type. Returns {@code name} unchanged when nothing is known.
     */
    static String fixName(String name, String headerMime, String sniffed) {
        if (name == null || name.trim().isEmpty()) {
            name = "velo_download";
        }
        String cur = extOf(name);
        String curMime = cur != null ? MIME_BY_EXT.get(cur) : null;
        boolean proven = sniffed != null && !"text/html".equals(sniffed);
        String want = proven ? sniffed : cleanMime(headerMime);
        if (want == null) {
            want = sniffed; // an HTML page (error / login page)
        }
        if (want == null || EXT_BY_MIME.get(want) == null) {
            return name;
        }
        if (curMime != null && sameFormat(curMime, want)) {
            return name;
        }
        boolean curKnown = curMime != null && !isPlaceholderExt(cur);
        if (proven) {
            if (curKnown && "application/zip".equals(want) && !isMedia(curMime)) {
                return name; // .apk / .docx / .xlsx / .epub / .jar are zip files too
            }
        } else if (curKnown && !(isMedia(want) && isMedia(curMime))) {
            return name;
        } else if (cur != null && curMime == null && !isMedia(want)) {
            return name; // "subs.srt" served as text/plain stays .srt
        }
        String base = cur != null && (curMime != null || isPlaceholderExt(cur))
                ? name.substring(0, name.length() - cur.length()) : name;
        if (base.trim().isEmpty()) {
            base = "velo_download";
        }
        return base + EXT_BY_MIME.get(want);
    }

    /** First {@code n} bytes of a file (fewer when it is shorter; empty on error). */
    static byte[] head(java.io.File f, int n) {
        byte[] buf = new byte[n];
        int got = 0;
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            while (got < n) {
                int r = in.read(buf, got, n - got);
                if (r < 0) break;
                got += r;
            }
        } catch (java.io.IOException | RuntimeException e) {
            got = 0;
        }
        return java.util.Arrays.copyOf(buf, got);
    }

    /** Name fixed by the file's own bytes (see {@link #fixName}). */
    static String fixNameForFile(String name, java.io.File f) {
        byte[] h = head(f, 1024);
        return fixName(name, null, sniff(h, h.length));
    }

    /** MIME type for a final name, {@code fallback} when the extension is unknown. */
    static String mimeOr(String name, String fallback) {
        String m = mimeForName(name);
        return m != null ? m : fallback;
    }

    private static int u(byte[] b, int i) {
        return i < b.length ? (b[i] & 0xFF) : -1;
    }

    private static boolean is(byte[] b, int len, int off, String s) {
        if (off + s.length() > len) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if ((b[off + i] & 0xFF) != s.charAt(i)) return false;
        }
        return true;
    }

    private static int indexOf(byte[] b, int len, String s) {
        int max = Math.min(len, 4096) - s.length();
        outer:
        for (int i = 0; i <= max; i++) {
            for (int j = 0; j < s.length(); j++) {
                if ((b[i + j] & 0xFF) != s.charAt(j)) continue outer;
            }
            return i;
        }
        return -1;
    }
}

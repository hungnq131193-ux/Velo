package com.velo.browser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.2.4: bookmarks as a standard "Netscape bookmark file" (the HTML every browser exports and imports),
 * so bookmarks move between Velo and Chrome / Firefox / Edge / Cốc Cốc, and can be kept as a backup.
 *
 * <p>Pure text in, pure text out (unit tested on the JVM). Only http(s) addresses are accepted on import:
 * a bookmark file is untrusted input and must not smuggle {@code javascript:}, {@code file:} or
 * {@code content:} links into the bookmark list.
 */
public final class VeloBookmarkBackup {

    /** Largest file read on import and most bookmarks taken from it. */
    public static final int MAX_IMPORT_BYTES = 8 * 1024 * 1024;
    public static final int MAX_IMPORT_ITEMS = 10_000;
    static final int MAX_URL_CHARS = 4096;
    static final int MAX_TITLE_CHARS = 300;

    private static final Pattern ANCHOR = Pattern.compile(
            "<a\\b([^>]*)>(.*?)</a\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HREF = Pattern.compile(
            "\\bhref\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern ADD_DATE = Pattern.compile(
            "\\badd_date\\s*=\\s*[\"']?(\\d{1,13})", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");

    private VeloBookmarkBackup() {
    }

    /** The bookmark list as a Netscape bookmark file. */
    public static String toHtml(List<BrowserStorage.BookmarkItem> items) {
        StringBuilder b = new StringBuilder(256 + (items == null ? 0 : items.size() * 120));
        b.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
                .append("<!-- This is an automatically generated file. -->\n")
                .append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
                .append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n");
        if (items != null) {
            for (BrowserStorage.BookmarkItem it : items) {
                if (it == null || !isWebUrl(it.url)) {
                    continue;
                }
                b.append("    <DT><A HREF=\"").append(escape(it.url)).append('"');
                if (it.addedAtMs > 0L) {
                    b.append(" ADD_DATE=\"").append(it.addedAtMs / 1000L).append('"');
                }
                b.append('>').append(escape(it.title == null || it.title.isEmpty() ? it.url : it.title))
                        .append("</A>\n");
            }
        }
        b.append("</DL><p>\n");
        return b.toString();
    }

    /** Bookmarks found in a bookmark file (any folder depth, first occurrence of an address wins). */
    public static List<BrowserStorage.BookmarkItem> parseHtml(String html) {
        List<BrowserStorage.BookmarkItem> out = new ArrayList<BrowserStorage.BookmarkItem>();
        if (html == null || html.isEmpty()) {
            return out;
        }
        Set<String> seen = new HashSet<String>();
        Matcher m = ANCHOR.matcher(html);
        while (m.find() && out.size() < MAX_IMPORT_ITEMS) {
            String attrs = m.group(1);
            Matcher h = HREF.matcher(attrs);
            if (!h.find()) {
                continue;
            }
            String raw = h.group(2) != null ? h.group(2) : h.group(3) != null ? h.group(3) : h.group(4);
            String url = unescape(raw == null ? "" : raw).trim();
            if (!isWebUrl(url) || !seen.add(url)) {
                continue;
            }
            String title = unescape(TAGS.matcher(m.group(2)).replaceAll("")).replaceAll("\\s+", " ").trim();
            if (title.length() > MAX_TITLE_CHARS) {
                title = title.substring(0, MAX_TITLE_CHARS);
            }
            long added = 0L;
            Matcher d = ADD_DATE.matcher(attrs);
            if (d.find()) {
                try {
                    long v = Long.parseLong(d.group(1));
                    added = v < 100_000_000_000L ? v * 1000L : v; // seconds (standard) or milliseconds
                } catch (NumberFormatException skip) {
                    added = 0L;
                }
            }
            out.add(new BrowserStorage.BookmarkItem(title.isEmpty() ? url : title, url, added));
        }
        return out;
    }

    /**
     * {@code existing} plus the imported bookmarks whose address is not there yet (existing ones keep their
     * title and place). {@code added[0]} receives how many were added.
     */
    public static List<BrowserStorage.BookmarkItem> merge(List<BrowserStorage.BookmarkItem> existing,
                                                          List<BrowserStorage.BookmarkItem> imported,
                                                          long nowMs, int[] added) {
        List<BrowserStorage.BookmarkItem> out = new ArrayList<BrowserStorage.BookmarkItem>();
        Set<String> have = new HashSet<String>();
        if (existing != null) {
            for (BrowserStorage.BookmarkItem e : existing) {
                if (e != null) {
                    out.add(e);
                    have.add(key(e.url));
                }
            }
        }
        int n = 0;
        if (imported != null) {
            for (BrowserStorage.BookmarkItem i : imported) {
                if (i == null || !isWebUrl(i.url) || !have.add(key(i.url))) {
                    continue;
                }
                // stamped "now": an imported bookmark is a new choice, newer than any earlier deletion (sync)
                out.add(new BrowserStorage.BookmarkItem(i.title, i.url, nowMs));
                n++;
            }
        }
        if (added != null && added.length > 0) {
            added[0] = n;
        }
        return out;
    }

    /** Same page with or without a trailing slash or fragment counts once. */
    static String key(String url) {
        String u = url == null ? "" : url.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) {
            u = u.substring(0, hash);
        }
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u.toLowerCase(Locale.ROOT);
    }

    static boolean isWebUrl(String url) {
        if (url == null || url.length() > MAX_URL_CHARS || url.length() < 10) {
            return false;
        }
        String l = url.toLowerCase(Locale.ROOT);
        if (!(l.startsWith("http://") || l.startsWith("https://"))) {
            return false;
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == '"' || c == '<' || c == '>') {
                return false;
            }
        }
        return true;
    }

    public static String fileName(long nowMs) {
        return "velo-bookmarks-" + new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date(nowMs))
                + ".html";
    }

    static String escape(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&':
                    b.append("&amp;");
                    break;
                case '<':
                    b.append("&lt;");
                    break;
                case '>':
                    b.append("&gt;");
                    break;
                case '"':
                    b.append("&quot;");
                    break;
                case '\'':
                    b.append("&#39;");
                    break;
                default:
                    b.append(c < 0x20 && c != '\t' ? ' ' : c);
            }
        }
        return b.toString();
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        // &amp; last: "&amp;lt;" must become "&lt;", not "<"
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&#x27;", "'").replace("&apos;", "'").replace("&nbsp;", " ").replace("&amp;", "&");
    }
}

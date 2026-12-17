package com.velo.browser;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Atomic file-backed persistence for Normal Tabs, Bookmarks, History, Quick Shortcuts, and Downloads.
 * Strictly refuses to persist tabs or history when {@code incognito == true}.
 */
public final class BrowserStorage {

    private static final String TAG = "BrowserStorage";
    private static final int MAX_HISTORY = 500;
    /** Shared by every BrowserStorage instance: several instances point at the same files. */
    private static final Object LOCK = new Object();

    public static final class TabState {
        public final String id;
        public final String title;
        public final String url;

        public TabState(String id, String title, String url) {
            this.id = safe(id);
            this.title = safe(title);
            this.url = safe(url);
        }
    }

    public static final class BookmarkItem {
        public final String title;
        public final String url;
        /** When the bookmark was created (0 = unknown / legacy entry). Used by sync conflict resolution. */
        public final long addedAtMs;

        public BookmarkItem(String title, String url) {
            this(title, url, 0L);
        }

        public BookmarkItem(String title, String url, long addedAtMs) {
            this.title = safe(title);
            this.url = safe(url);
            this.addedAtMs = Math.max(0L, addedAtMs);
        }
    }

    /** A record that an item was deleted, so sync does not bring it back from another device. */
    public static final class Tombstone {
        public static final String KIND_BOOKMARK = "b";
        public static final String KIND_HISTORY = "h";
        /** URL-less marker: every history entry at or before {@link #deletedAtMs} was cleared. */
        public static final String KIND_HISTORY_CLEAR_ALL = "H";
        public static final String KIND_SEARCH = "s";

        public final String kind;
        public final String url;
        public final long deletedAtMs;

        public Tombstone(String kind, String url, long deletedAtMs) {
            this.kind = safe(kind);
            this.url = safe(url);
            this.deletedAtMs = deletedAtMs;
        }

        String key() {
            return kind + "\t" + url;
        }
    }

    private static final int MAX_TOMBSTONES = 3000;
    private static final long TOMBSTONE_TTL_MS = 180L * 24L * 3600L * 1000L;

    /** Single background thread for disk writes requested from the UI thread. */
    private static final java.util.concurrent.ScheduledThreadPoolExecutor IO = newStorageThread();

    private static java.util.concurrent.ScheduledThreadPoolExecutor newStorageThread() {
        java.util.concurrent.ScheduledThreadPoolExecutor ex = new java.util.concurrent.ScheduledThreadPoolExecutor(1,
                new java.util.concurrent.ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        return VeloExecutors.newThread("VeloStorageIO", r);
                    }
                });
        ex.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return ex;
    }
    private static final java.util.concurrent.atomic.AtomicReference<Object[]> PENDING_TABS =
            new java.util.concurrent.atomic.AtomicReference<Object[]>(null);

    public static final class HistoryItem {
        public final String title;
        public final String url;
        public final long timestampMs;

        public HistoryItem(String title, String url, long timestampMs) {
            this.title = safe(title);
            this.url = safe(url);
            this.timestampMs = timestampMs;
        }
    }

    public static final class ShortcutItem {
        public final String title;
        public final String url;

        public ShortcutItem(String title, String url) {
            this.title = safe(title);
            this.url = safe(url);
        }
    }

    public static final class DownloadItem {
        public final String fileName;
        public final String sourceUrl;
        public final long timestampMs;
        public final long systemDownloadId;
        public final long sizeBytes;
        public final String localUri;

        public DownloadItem(String fileName, String sourceUrl, long timestampMs) {
            this(fileName, sourceUrl, timestampMs, -1L, -1L, "");
        }

        public DownloadItem(String fileName, String sourceUrl, long timestampMs,
                            long systemDownloadId, long sizeBytes, String localUri) {
            this.fileName = safe(fileName);
            this.sourceUrl = safe(sourceUrl);
            this.timestampMs = timestampMs;
            this.systemDownloadId = systemDownloadId;
            this.sizeBytes = sizeBytes;
            this.localUri = safe(localUri);
        }
    }

    private static final List<DownloadItem> INCOGNITO_DOWNLOADS =
            Collections.synchronizedList(new ArrayList<DownloadItem>());

    public static void clearIncognitoDownloads() {
        INCOGNITO_DOWNLOADS.clear();
    }

    public static final class DecodedDataUri {
        public final String mimeType;
        public final String extension;
        public final byte[] bytes;

        public DecodedDataUri(String mimeType, String extension, byte[] bytes) {
            this.mimeType = mimeType;
            this.extension = extension;
            this.bytes = bytes;
        }
    }

    public static DecodedDataUri decodeDataUri(String dataUri) {
        if (dataUri == null || !dataUri.regionMatches(true, 0, "data:", 0, 5)) {
            return null;
        }
        int comma = dataUri.indexOf(',');
        if (comma < 5 || dataUri.length() - comma > 32 * 1024 * 1024) {
            return null;
        }
        String meta = dataUri.substring(5, comma).trim();
        String payload = dataUri.substring(comma + 1);
        boolean isBase64 = false;
        String mime = "text/plain";
        if (!meta.isEmpty()) {
            String[] parts = meta.split(";");
            int idx = 0;
            if (parts.length > 0 && parts[0].contains("/")) {
                mime = parts[0].trim().toLowerCase(Locale.ROOT);
                idx = 1;
            }
            for (int i = idx; i < parts.length; i++) {
                if ("base64".equalsIgnoreCase(parts[i].trim())) {
                    isBase64 = true;
                }
            }
        }
        final byte[] raw;
        if (isBase64) {
            raw = decodeBase64Pure(payload);
            if (raw == null) {
                return null;
            }
        } else {
            try {
                String unescaped = URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8");
                raw = unescaped.getBytes(StandardCharsets.UTF_8);
            } catch (UnsupportedEncodingException | IllegalArgumentException e) {
                VeloLog.w(TAG, "Failed decoding URL-encoded data URI", e);
                return null;
            }
        }
        return new DecodedDataUri(mime, extensionForMime(mime), raw);
    }

    private static String extensionForMime(String mime) {
        if ("image/png".equals(mime)) return ".png";
        if ("image/jpeg".equals(mime) || "image/jpg".equals(mime)) return ".jpg";
        if ("image/webp".equals(mime)) return ".webp";
        if ("image/gif".equals(mime)) return ".gif";
        if ("image/svg+xml".equals(mime)) return ".svg";
        if ("application/pdf".equals(mime)) return ".pdf";
        if ("application/json".equals(mime)) return ".json";
        if ("text/csv".equals(mime)) return ".csv";
        if ("text/html".equals(mime)) return ".html";
        if ("video/mp4".equals(mime)) return ".mp4";
        if ("video/webm".equals(mime)) return ".webm";
        if ("audio/mpeg".equals(mime)) return ".mp3";
        if (mime != null && mime.startsWith("text/")) return ".txt";
        return ".bin";
    }

    private static byte[] decodeBase64Pure(String s) {
        if (s == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((s.length() * 3) / 4 + 4);
        int acc = 0;
        int bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= ' ' || c == '=') {
                continue;
            }
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+' || c == '-') v = 62;
            else if (c == '/' || c == '_') v = 63;
            else return null;
            acc = (acc << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((acc >>> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    private static final List<ShortcutItem> DEFAULT_SHORTCUTS = Collections.unmodifiableList(Arrays.asList(
            new ShortcutItem("Google", "https://www.google.com"),
            new ShortcutItem("YouTube", "https://m.youtube.com"),
            new ShortcutItem("VnExpress", "https://vnexpress.net"),
            new ShortcutItem("Dân Trí", "https://dantri.com.vn"),
            new ShortcutItem("Tinh Tế", "https://tinhte.vn"),
            new ShortcutItem("Wikipedia", "https://vi.wikipedia.org"),
            new ShortcutItem("GitHub", "https://github.com")
    ));

    private final File baseDir;

    public BrowserStorage(File baseDir) {
        this.baseDir = baseDir;
        if (baseDir != null && !baseDir.exists() && !baseDir.mkdirs()) {
            VeloLog.i(TAG, "Storage dir check: " + baseDir);
        }
    }

    public void saveTabs(List<TabState> tabs, boolean incognito) {
        synchronized (LOCK) {
            if (incognito || baseDir == null) {
                return;
            }
            List<String> lines = new ArrayList<String>();
            if (tabs != null) {
                for (TabState t : tabs) {
                    if (t != null && !t.url.isEmpty()) {
                        lines.add(enc(t.id) + "\t" + enc(t.title) + "\t" + enc(t.url));
                    }
                }
            }
            writeLinesAtomic(new File(baseDir, "velo_tabs.tsv"), lines);
        }
    }

    public List<TabState> loadTabs() {
        synchronized (LOCK) {
            List<TabState> out = new ArrayList<TabState>();
            for (String line : readLines(new File(baseDir, "velo_tabs.tsv"))) {
                String[] p = line.split("\t", -1);
                if (p.length >= 3 && !dec(p[2]).isEmpty()) {
                    out.add(new TabState(dec(p[0]), dec(p[1]), dec(p[2])));
                }
            }
            return out;
        }
    }

    public void recordHistory(String title, String url, long timestampMs, boolean incognito) {
        synchronized (LOCK) {
            if (incognito || baseDir == null || url == null || url.isEmpty() || url.startsWith("velo://")) {
                return;
            }
            List<HistoryItem> existing = loadHistory();
            List<HistoryItem> updated = new ArrayList<HistoryItem>(Math.min(MAX_HISTORY, existing.size() + 1));
            updated.add(new HistoryItem(title == null || title.isEmpty() ? url : title, url, timestampMs));
            for (HistoryItem it : existing) {
                if (!it.url.equals(url) && updated.size() < MAX_HISTORY) {
                    updated.add(it);
                }
            }
            saveHistoryList(updated);
        }
    }

    public List<HistoryItem> loadHistory() {
        synchronized (LOCK) {
            List<HistoryItem> out = new ArrayList<HistoryItem>();
            for (String line : readLines(new File(baseDir, "velo_history.tsv"))) {
                String[] p = line.split("\t", -1);
                if (p.length >= 3) {
                    long ts = 0L;
                    try {
                        ts = Long.parseLong(p[2]);
                    } catch (NumberFormatException e) {
                        VeloLog.w(TAG, "Invalid history timestamp", e);
                    }
                    out.add(new HistoryItem(dec(p[0]), dec(p[1]), ts));
                }
            }
            return out;
        }
    }

    public void deleteHistoryItem(String url) {
        synchronized (LOCK) {
            if (url == null || url.isEmpty()) {
                return;
            }
            List<HistoryItem> cur = loadHistory();
            List<HistoryItem> kept = new ArrayList<HistoryItem>();
            for (HistoryItem it : cur) {
                if (!it.url.equals(url)) {
                    kept.add(it);
                }
            }
            saveHistoryList(kept);
            addTombstone(new Tombstone(Tombstone.KIND_HISTORY, url, System.currentTimeMillis()));
        }
    }

    public void clearHistory() {
        synchronized (LOCK) {
            writeLinesAtomic(new File(baseDir, "velo_history.tsv"), Collections.<String>emptyList());
            writeLinesAtomic(new File(baseDir, "velo_searches.tsv"), Collections.<String>emptyList());
            addTombstone(new Tombstone(Tombstone.KIND_HISTORY_CLEAR_ALL, "", System.currentTimeMillis()));
        }
    }

    /**
     * 1.3.0: clears history and searches newer than {@code sinceMs} (0 = everything). Each removed entry
     * gets a tombstone so sync does not bring it back. Returns how many pages were removed.
     */
    public int clearHistorySince(long sinceMs) {
        synchronized (LOCK) {
            if (baseDir == null) {
                return 0;
            }
            if (sinceMs <= 0L) {
                int n = loadHistory().size();
                clearHistory();
                return n;
            }
            long now = System.currentTimeMillis();
            List<HistoryItem> cur = loadHistory();
            List<HistoryItem> kept = new ArrayList<HistoryItem>(cur.size());
            List<Tombstone> gone = new ArrayList<Tombstone>();
            for (HistoryItem it : cur) {
                if (it.timestampMs >= sinceMs) {
                    gone.add(new Tombstone(Tombstone.KIND_HISTORY, it.url, now));
                } else {
                    kept.add(it);
                }
            }
            List<SearchItem> searches = loadSearches();
            List<SearchItem> keptSearches = new ArrayList<SearchItem>(searches.size());
            for (SearchItem s : searches) {
                if (s.timestampMs >= sinceMs) {
                    gone.add(new Tombstone(Tombstone.KIND_SEARCH, s.query.toLowerCase(java.util.Locale.ROOT), now));
                } else {
                    keptSearches.add(s);
                }
            }
            if (kept.size() != cur.size()) {
                saveHistoryList(kept);
            }
            if (keptSearches.size() != searches.size()) {
                saveSearchList(keptSearches);
            }
            if (!gone.isEmpty()) {
                mergeTombstones(gone);
            }
            return cur.size() - kept.size();
        }
    }

    /** One search query typed by the user (omnibox or a search results page). */
    public static final class SearchItem {
        public final String query;
        public final long timestampMs;

        public SearchItem(String query, long timestampMs) {
            this.query = normalizeQuery(query);
            this.timestampMs = timestampMs;
        }
    }

    private static final int MAX_SEARCHES = 300;

    static String normalizeQuery(String q) {
        if (q == null) {
            return "";
        }
        String t = q.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
        while (t.contains("  ")) {
            t = t.replace("  ", " ");
        }
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    public void recordSearch(String query, long timestampMs, boolean incognito) {
        synchronized (LOCK) {
            String q = normalizeQuery(query);
            if (incognito || baseDir == null || q.isEmpty()) {
                return;
            }
            List<SearchItem> cur = loadSearches();
            List<SearchItem> out = new ArrayList<SearchItem>(Math.min(MAX_SEARCHES, cur.size() + 1));
            out.add(new SearchItem(q, timestampMs));
            for (SearchItem it : cur) {
                if (!it.query.equalsIgnoreCase(q) && out.size() < MAX_SEARCHES) {
                    out.add(it);
                }
            }
            saveSearchList(out);
        }
    }

    public void recordSearchAsync(final String query, final long timestampMs, boolean incognito) {
        if (incognito || normalizeQuery(query).isEmpty()) {
            return;
        }
        IO.execute(new Runnable() {
            @Override
            public void run() {
                recordSearch(query, timestampMs, false);
            }
        });
    }

    public List<SearchItem> loadSearches() {
        synchronized (LOCK) {
            List<SearchItem> out = new ArrayList<SearchItem>();
            if (baseDir == null) {
                return out;
            }
            for (String line : readLines(new File(baseDir, "velo_searches.tsv"))) {
                String[] p = line.split("\t", -1);
                if (p.length >= 2 && !dec(p[0]).isEmpty()) {
                    out.add(new SearchItem(dec(p[0]), parseLongOrDefault(p[1], 0L)));
                }
            }
            return out;
        }
    }

    public void deleteSearch(String query) {
        synchronized (LOCK) {
            String q = normalizeQuery(query);
            List<SearchItem> kept = new ArrayList<SearchItem>();
            for (SearchItem it : loadSearches()) {
                if (!it.query.equalsIgnoreCase(q)) {
                    kept.add(it);
                }
            }
            saveSearchList(kept);
            addTombstone(new Tombstone(Tombstone.KIND_SEARCH, q.toLowerCase(java.util.Locale.ROOT),
                    System.currentTimeMillis()));
        }
    }

    /** Union of local and remote searches (newest time per query), minus cleared/deleted ones. */
    public int mergeSearchesBatch(List<SearchItem> incoming) {
        synchronized (LOCK) {
            if (baseDir == null || incoming == null || incoming.isEmpty()) {
                return 0;
            }
            long clearedAt = latestClearAll();
            Map<String, Long> deleted = tombstoneTimes(Tombstone.KIND_SEARCH);
            java.util.LinkedHashMap<String, SearchItem> byKey = new java.util.LinkedHashMap<String, SearchItem>();
            for (SearchItem it : loadSearches()) {
                String k = it.query.toLowerCase(java.util.Locale.ROOT);
                if (!byKey.containsKey(k)) {
                    byKey.put(k, it);
                }
            }
            int changed = 0;
            for (SearchItem in : incoming) {
                if (in == null || in.query.isEmpty() || in.timestampMs <= clearedAt) {
                    continue;
                }
                String k = in.query.toLowerCase(java.util.Locale.ROOT);
                Long delAt = deleted.get(k);
                if (delAt != null && in.timestampMs <= delAt.longValue()) {
                    continue;
                }
                SearchItem prev = byKey.get(k);
                if (prev == null || in.timestampMs > prev.timestampMs) {
                    byKey.put(k, in);
                    changed++;
                }
            }
            if (changed == 0) {
                return 0;
            }
            List<SearchItem> all = new ArrayList<SearchItem>(byKey.values());
            Collections.sort(all, new java.util.Comparator<SearchItem>() {
                @Override
                public int compare(SearchItem a, SearchItem b) {
                    return Long.compare(b.timestampMs, a.timestampMs);
                }
            });
            if (all.size() > MAX_SEARCHES) {
                all = new ArrayList<SearchItem>(all.subList(0, MAX_SEARCHES));
            }
            saveSearchList(all);
            return changed;
        }
    }

    /** Drops searches older than a remote "clear all" or a remote per-query deletion. */
    public int applySearchTombstones() {
        synchronized (LOCK) {
            if (baseDir == null) {
                return 0;
            }
            long clearedAt = latestClearAll();
            Map<String, Long> deleted = tombstoneTimes(Tombstone.KIND_SEARCH);
            List<SearchItem> cur = loadSearches();
            List<SearchItem> kept = new ArrayList<SearchItem>(cur.size());
            for (SearchItem it : cur) {
                Long delAt = deleted.get(it.query.toLowerCase(java.util.Locale.ROOT));
                if (it.timestampMs <= clearedAt || (delAt != null && it.timestampMs <= delAt.longValue())) {
                    continue;
                }
                kept.add(it);
            }
            int removed = cur.size() - kept.size();
            if (removed > 0) {
                saveSearchList(kept);
            }
            return removed;
        }
    }

    private void saveSearchList(List<SearchItem> list) {
        List<String> lines = new ArrayList<String>(list.size());
        for (SearchItem it : list) {
            lines.add(enc(it.query) + "\t" + it.timestampMs);
        }
        writeLinesAtomic(new File(baseDir, "velo_searches.tsv"), lines);
    }

    private void saveHistoryList(List<HistoryItem> list) {
        List<String> lines = new ArrayList<String>(list.size());
        for (HistoryItem it : list) {
            lines.add(enc(it.title) + "\t" + enc(it.url) + "\t" + it.timestampMs);
        }
        writeLinesAtomic(new File(baseDir, "velo_history.tsv"), lines);
    }

    /**
     * Merges many history entries in one read + one write (sync import). Keeps the newest visit per URL,
     * skips entries deleted locally after that visit, and caps the list at {@code MAX_HISTORY}.
     *
     * @return number of entries that were added or refreshed
     */
    public int mergeHistoryBatch(List<HistoryItem> incoming) {
        synchronized (LOCK) {
            if (baseDir == null || incoming == null || incoming.isEmpty()) {
                return 0;
            }
            Map<String, Long> deleted = tombstoneTimes(Tombstone.KIND_HISTORY);
            long clearedAt = latestClearAll();
            java.util.LinkedHashMap<String, HistoryItem> byUrl = new java.util.LinkedHashMap<String, HistoryItem>();
            for (HistoryItem it : loadHistory()) {
                if (!byUrl.containsKey(it.url)) {
                    byUrl.put(it.url, it);
                }
            }
            int changed = 0;
            for (HistoryItem in : incoming) {
                if (in == null || in.url.isEmpty() || in.url.startsWith("velo://")) {
                    continue;
                }
                Long delAt = deleted.get(in.url);
                if (in.timestampMs <= clearedAt || (delAt != null && in.timestampMs <= delAt.longValue())) {
                    continue;
                }
                HistoryItem prev = byUrl.get(in.url);
                if (prev == null || in.timestampMs > prev.timestampMs) {
                    byUrl.put(in.url, in);
                    changed++;
                }
            }
            if (changed == 0) {
                return 0;
            }
            List<HistoryItem> all = new ArrayList<HistoryItem>(byUrl.values());
            Collections.sort(all, new java.util.Comparator<HistoryItem>() {
                @Override
                public int compare(HistoryItem a, HistoryItem b) {
                    return Long.compare(b.timestampMs, a.timestampMs);
                }
            });
            if (all.size() > MAX_HISTORY) {
                all = new ArrayList<HistoryItem>(all.subList(0, MAX_HISTORY));
            }
            saveHistoryList(all);
            return changed;
        }
    }

    public boolean isBookmarked(String url) {
        synchronized (LOCK) {
            if (url == null || url.isEmpty()) {
                return false;
            }
            for (BookmarkItem b : loadBookmarks()) {
                if (b.url.equals(url)) {
                    return true;
                }
            }
            return false;
        }
    }

    public boolean toggleBookmark(String title, String url) {
        synchronized (LOCK) {
            if (url == null || url.isEmpty() || url.startsWith("velo://")) {
                return false;
            }
            long now = System.currentTimeMillis();
            List<BookmarkItem> list = new ArrayList<BookmarkItem>(loadBookmarks());
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).url.equals(url)) {
                    list.remove(i);
                    saveBookmarks(list);
                    addTombstone(new Tombstone(Tombstone.KIND_BOOKMARK, url, now));
                    return false;
                }
            }
            // Make sure the new bookmark is strictly newer than any earlier deletion of the same URL.
            Long delAt = tombstoneTimes(Tombstone.KIND_BOOKMARK).get(url);
            long addedAt = delAt != null ? Math.max(now, delAt.longValue() + 1L) : now;
            list.add(0, new BookmarkItem(title == null || title.isEmpty() ? UrlClassifier.formatDisplayHost(url) : title,
                    url, addedAt));
            saveBookmarks(list);
            return true;
        }
    }

    public List<BookmarkItem> loadBookmarks() {
        synchronized (LOCK) {
            List<BookmarkItem> out = new ArrayList<BookmarkItem>();
            for (String line : readLines(new File(baseDir, "velo_bookmarks.tsv"))) {
                String[] p = line.split("\t", -1);
                if (p.length >= 2 && !dec(p[1]).isEmpty()) {
                    long added = p.length >= 3 ? parseLongOrDefault(p[2], 0L) : 0L;
                    out.add(new BookmarkItem(dec(p[0]), dec(p[1]), added));
                }
            }
            return out;
        }
    }

    public void saveBookmarks(List<BookmarkItem> list) {
        synchronized (LOCK) {
            List<String> lines = new ArrayList<String>();
            for (BookmarkItem b : list) {
                lines.add(enc(b.title) + "\t" + enc(b.url) + "\t" + b.addedAtMs);
            }
            writeLinesAtomic(new File(baseDir, "velo_bookmarks.tsv"), lines);
        }
    }

    /**
     * Two-way bookmark merge for sync. A bookmark survives when it was added after the newest deletion
     * of the same URL on either device; otherwise it is dropped.
     *
     * @return number of local bookmarks added or removed
     */
    public int mergeBookmarksBatch(List<BookmarkItem> remote) {
        synchronized (LOCK) {
            if (baseDir == null) {
                return 0;
            }
            Map<String, Long> deleted = tombstoneTimes(Tombstone.KIND_BOOKMARK);
            List<BookmarkItem> local = loadBookmarks();
            java.util.LinkedHashMap<String, BookmarkItem> merged = new java.util.LinkedHashMap<String, BookmarkItem>();
            int changed = 0;
            for (BookmarkItem b : local) {
                Long delAt = deleted.get(b.url);
                if (delAt != null && b.addedAtMs <= delAt.longValue()) {
                    changed++;
                    continue;
                }
                if (!merged.containsKey(b.url)) {
                    merged.put(b.url, b);
                }
            }
            if (remote != null) {
                for (BookmarkItem b : remote) {
                    if (b == null || b.url.isEmpty() || merged.containsKey(b.url)) {
                        continue;
                    }
                    Long delAt = deleted.get(b.url);
                    if (delAt != null && b.addedAtMs <= delAt.longValue()) {
                        continue;
                    }
                    merged.put(b.url, b);
                    changed++;
                }
            }
            if (changed > 0) {
                saveBookmarks(new ArrayList<BookmarkItem>(merged.values()));
            }
            return changed;
        }
    }

    /** Applies remote deletions to local history (history entries older than the deletion disappear). */
    public int applyHistoryTombstones() {
        synchronized (LOCK) {
            if (baseDir == null) {
                return 0;
            }
            Map<String, Long> deleted = tombstoneTimes(Tombstone.KIND_HISTORY);
            long clearedAt = latestClearAll();
            if (deleted.isEmpty() && clearedAt <= 0L) {
                return 0;
            }
            List<HistoryItem> cur = loadHistory();
            List<HistoryItem> kept = new ArrayList<HistoryItem>(cur.size());
            for (HistoryItem it : cur) {
                Long delAt = deleted.get(it.url);
                if (it.timestampMs <= clearedAt || (delAt != null && it.timestampMs <= delAt.longValue())) {
                    continue;
                }
                kept.add(it);
            }
            int removed = cur.size() - kept.size();
            if (removed > 0) {
                saveHistoryList(kept);
            }
            return removed;
        }
    }

    public List<Tombstone> loadTombstones() {
        synchronized (LOCK) {
            List<Tombstone> out = new ArrayList<Tombstone>();
            if (baseDir == null) {
                return out;
            }
            for (String line : readLines(new File(baseDir, "velo_sync_tombstones.tsv"))) {
                String[] p = line.split("\t", -1);
                if (p.length >= 3) {
                    out.add(new Tombstone(dec(p[0]), dec(p[1]), parseLongOrDefault(p[2], 0L)));
                }
            }
            return out;
        }
    }

    /** Adds tombstones (keeping the newest per item), prunes expired ones, and persists them. */
    public int mergeTombstones(List<Tombstone> incoming) {
        synchronized (LOCK) {
            if (baseDir == null || incoming == null || incoming.isEmpty()) {
                return 0;
            }
            java.util.LinkedHashMap<String, Tombstone> byKey = new java.util.LinkedHashMap<String, Tombstone>();
            for (Tombstone t : loadTombstones()) {
                putNewest(byKey, t);
            }
            int changed = 0;
            for (Tombstone t : incoming) {
                if (t != null && !t.kind.isEmpty() && putNewest(byKey, t)) {
                    changed++;
                }
            }
            if (changed > 0) {
                saveTombstones(new ArrayList<Tombstone>(byKey.values()));
            }
            return changed;
        }
    }

    private void addTombstone(Tombstone t) {
        mergeTombstones(Collections.singletonList(t));
    }

    private static boolean putNewest(Map<String, Tombstone> byKey, Tombstone t) {
        if (t.kind.equals(Tombstone.KIND_HISTORY_CLEAR_ALL)) {
            t = new Tombstone(t.kind, "", t.deletedAtMs);
        }
        Tombstone prev = byKey.get(t.key());
        if (prev == null || t.deletedAtMs > prev.deletedAtMs) {
            byKey.put(t.key(), t);
            return true;
        }
        return false;
    }

    private void saveTombstones(List<Tombstone> list) {
        long cutoff = System.currentTimeMillis() - TOMBSTONE_TTL_MS;
        List<Tombstone> keep = new ArrayList<Tombstone>(list.size());
        for (Tombstone t : list) {
            if (t.deletedAtMs >= cutoff || t.kind.equals(Tombstone.KIND_HISTORY_CLEAR_ALL)) {
                keep.add(t);
            }
        }
        Collections.sort(keep, new java.util.Comparator<Tombstone>() {
            @Override
            public int compare(Tombstone a, Tombstone b) {
                return Long.compare(b.deletedAtMs, a.deletedAtMs);
            }
        });
        List<String> lines = new ArrayList<String>();
        for (int i = 0; i < Math.min(MAX_TOMBSTONES, keep.size()); i++) {
            Tombstone t = keep.get(i);
            lines.add(enc(t.kind) + "\t" + enc(t.url) + "\t" + t.deletedAtMs);
        }
        writeLinesAtomic(new File(baseDir, "velo_sync_tombstones.tsv"), lines);
    }

    private Map<String, Long> tombstoneTimes(String kind) {
        Map<String, Long> out = new java.util.HashMap<String, Long>();
        for (Tombstone t : loadTombstones()) {
            if (t.kind.equals(kind)) {
                Long prev = out.get(t.url);
                if (prev == null || t.deletedAtMs > prev.longValue()) {
                    out.put(t.url, Long.valueOf(t.deletedAtMs));
                }
            }
        }
        return out;
    }

    private long latestClearAll() {
        long best = 0L;
        for (Tombstone t : loadTombstones()) {
            if (t.kind.equals(Tombstone.KIND_HISTORY_CLEAR_ALL) && t.deletedAtMs > best) {
                best = t.deletedAtMs;
            }
        }
        return best;
    }

    /** Records a visit on the storage thread so page loads never block the UI on disk I/O. */
    public void recordHistoryAsync(final String title, final String url, final long timestampMs, boolean incognito) {
        if (incognito || baseDir == null || url == null || url.isEmpty() || url.startsWith("velo://")) {
            return;
        }
        IO.execute(new Runnable() {
            @Override
            public void run() {
                recordHistory(title, url, timestampMs, false);
            }
        });
    }

    /**
     * Saves the tab list on the storage thread. Rapid successive calls (title updates, redirects)
     * coalesce into a single write of the newest list.
     */
    public void saveTabsAsync(List<TabState> tabs, boolean incognito) {
        if (incognito || baseDir == null) {
            return;
        }
        final Object[] job = new Object[]{this, new ArrayList<TabState>(tabs != null ? tabs : Collections.<TabState>emptyList())};
        if (PENDING_TABS.getAndSet(job) != null) {
            return; // A write is already queued; it will pick up this newest list.
        }
        IO.execute(new Runnable() {
            @Override
            @SuppressWarnings("unchecked")
            public void run() {
                Object[] latest = PENDING_TABS.getAndSet(null);
                if (latest != null) {
                    ((BrowserStorage) latest[0]).saveTabs((List<TabState>) latest[1], false);
                }
            }
        });
    }

    public List<ShortcutItem> loadShortcuts() {
        synchronized (LOCK) {
            File f = new File(baseDir, "velo_shortcuts.tsv");
            if (!f.isFile()) {
                return new ArrayList<ShortcutItem>(DEFAULT_SHORTCUTS);
            }
            List<ShortcutItem> out = new ArrayList<ShortcutItem>();
            for (String line : readLines(f)) {
                String[] p = line.split("\t", -1);
                if (p.length >= 2 && !dec(p[1]).isEmpty()) {
                    out.add(new ShortcutItem(dec(p[0]), dec(p[1])));
                }
            }
            return out;
        }
    }

    public void saveShortcuts(List<ShortcutItem> list) {
        synchronized (LOCK) {
            List<String> lines = new ArrayList<String>();
            if (list != null) {
                for (ShortcutItem s : list) {
                    if (s != null && !s.url.isEmpty()) {
                        lines.add(enc(s.title) + "\t" + enc(s.url));
                    }
                }
            }
            writeLinesAtomic(new File(baseDir, "velo_shortcuts.tsv"), lines);
        }
    }

    public void recordDownload(String fileName, String sourceUrl, long timestampMs, boolean incognito) {
        synchronized (LOCK) {
            recordDownload(new DownloadItem(fileName, sourceUrl, timestampMs), incognito);
        }
    }

    public void recordDownload(DownloadItem item, boolean incognito) {
        synchronized (LOCK) {
            if (item == null || item.fileName.isEmpty()) {
                return;
            }
            if (incognito) {
                synchronized (INCOGNITO_DOWNLOADS) {
                    removeMatchingDownload(INCOGNITO_DOWNLOADS, item.timestampMs, item.fileName);
                    INCOGNITO_DOWNLOADS.add(0, item);
                    while (INCOGNITO_DOWNLOADS.size() > 100) {
                        INCOGNITO_DOWNLOADS.remove(INCOGNITO_DOWNLOADS.size() - 1);
                    }
                }
                return;
            }
            if (baseDir == null) {
                return;
            }
            List<DownloadItem> cur = new ArrayList<DownloadItem>(loadDownloads(false));
            removeMatchingDownload(cur, item.timestampMs, item.fileName);
            cur.add(0, item);
            saveNormalDownloadsList(cur);
        }
    }

    /** (1.1.8) Same, renaming the entry (an HLS stream recorded as .ts and saved as .mp4). */
    public void updateDownloadCompletion(long timestampMs, String fileName, String finalName,
                                         long finalSizeBytes, String finalLocalUri, boolean incognito) {
        final String shownName = finalName == null || finalName.isEmpty() ? fileName : finalName;
        synchronized (LOCK) {
            if (incognito) {
                synchronized (INCOGNITO_DOWNLOADS) {
                    for (int i = 0; i < INCOGNITO_DOWNLOADS.size(); i++) {
                        DownloadItem d = INCOGNITO_DOWNLOADS.get(i);
                        if (d.timestampMs == timestampMs && d.fileName.equals(fileName)) {
                            INCOGNITO_DOWNLOADS.set(i, new DownloadItem(
                                    shownName, d.sourceUrl, d.timestampMs, -1L, finalSizeBytes, finalLocalUri));
                            return;
                        }
                    }
                }
                return;
            }
            if (baseDir == null) {
                return;
            }
            List<DownloadItem> cur = new ArrayList<DownloadItem>(loadDownloads(false));
            boolean updated = false;
            for (int i = 0; i < cur.size(); i++) {
                DownloadItem d = cur.get(i);
                if (d.timestampMs == timestampMs && d.fileName.equals(fileName)) {
                    cur.set(i, new DownloadItem(
                            shownName, d.sourceUrl, d.timestampMs, -1L, finalSizeBytes, finalLocalUri));
                    updated = true;
                    break;
                }
            }
            if (updated) {
                saveNormalDownloadsList(cur);
            }
        }
    }

    public void deleteDownloadItem(long timestampMs, String fileName, boolean incognito) {
        synchronized (LOCK) {
            if (incognito) {
                synchronized (INCOGNITO_DOWNLOADS) {
                    removeMatchingDownload(INCOGNITO_DOWNLOADS, timestampMs, fileName);
                }
                return;
            }
            if (baseDir == null) {
                return;
            }
            List<DownloadItem> cur = new ArrayList<DownloadItem>(loadDownloads(false));
            if (removeMatchingDownload(cur, timestampMs, fileName)) {
                saveNormalDownloadsList(cur);
            }
        }
    }

    public void clearDownloads(boolean incognito) {
        synchronized (LOCK) {
            if (incognito) {
                clearIncognitoDownloads();
                return;
            }
            if (baseDir == null) {
                return;
            }
            writeLinesAtomic(new File(baseDir, "velo_downloads.tsv"), Collections.<String>emptyList());
        }
    }

    private static boolean removeMatchingDownload(List<DownloadItem> list, long timestampMs, String fileName) {
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            DownloadItem d = list.get(i);
            if (d.timestampMs == timestampMs && d.fileName.equals(fileName)) {
                list.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    private void saveNormalDownloadsList(List<DownloadItem> list) {
        List<String> lines = new ArrayList<String>();
        for (int i = 0; i < Math.min(200, list.size()); i++) {
            DownloadItem d = list.get(i);
            lines.add(enc(d.fileName) + "\t" + enc(d.sourceUrl) + "\t" + d.timestampMs
                    + "\t" + d.systemDownloadId + "\t" + d.sizeBytes + "\t" + enc(d.localUri));
        }
        writeLinesAtomic(new File(baseDir, "velo_downloads.tsv"), lines);
    }

    public List<DownloadItem> loadDownloads() {
        synchronized (LOCK) {
            return loadDownloads(false);
        }
    }

    public List<DownloadItem> loadDownloads(boolean incognito) {
        synchronized (LOCK) {
            if (incognito) {
                synchronized (INCOGNITO_DOWNLOADS) {
                    return new ArrayList<DownloadItem>(INCOGNITO_DOWNLOADS);
                }
            }
            List<DownloadItem> out = new ArrayList<DownloadItem>();
            if (baseDir == null) {
                return out;
            }
            for (String line : readLines(new File(baseDir, "velo_downloads.tsv"))) {
                String[] p = line.split("\t", -1);
                if (p.length >= 3) {
                    long ts = parseLongOrDefault(p[2], 0L);
                    long dlId = p.length >= 4 ? parseLongOrDefault(p[3], -1L) : -1L;
                    long sz = p.length >= 5 ? parseLongOrDefault(p[4], -1L) : -1L;
                    String uri = p.length >= 6 ? dec(p[5]) : "";
                    out.add(new DownloadItem(dec(p[0]), dec(p[1]), ts, dlId, sz, uri));
                }
            }
            return out;
        }
    }

    private static long parseLongOrDefault(String s, long fallback) {
        if (s == null || s.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            VeloLog.w(TAG, "Invalid numeric field in TSV", e);
            return fallback;
        }
    }

    // ------------------------------------------------------------------ cached files + write-behind
    //
    // Every list (history, searches, bookmarks, downloads, tombstones…) used to be re-read from disk and
    // re-written with fsync on every change. Now each file is read once and kept in memory; a change
    // updates memory at once and is written to disk FLUSH_DELAY_MS later, so a burst of visits / title
    // updates costs one write. flushPending() writes everything right away (app goes to the background).
    // A file changed on disk by another process (incognito reads, sync) is noticed by its size/mtime.

    static final long FLUSH_DELAY_MS = 800L;

    private static final class CachedFile {
        final File file;
        List<String> lines;
        long length;
        long modified;
        boolean dirty;

        CachedFile(File file) {
            this.file = file;
        }
    }

    private static final Object FILE_LOCK = new Object();
    private static final Map<String, CachedFile> FILES = new java.util.HashMap<String, CachedFile>();
    private static java.util.concurrent.ScheduledFuture<?> pendingFlush;

    private static List<String> readLines(File f) {
        if (f == null) {
            return new ArrayList<String>();
        }
        synchronized (FILE_LOCK) {
            CachedFile c = FILES.get(f.getAbsolutePath());
            if (c != null && (c.dirty || (f.length() == c.length && f.lastModified() == c.modified))) {
                return new ArrayList<String>(c.lines);
            }
            List<String> lines = readLinesFromDisk(f);
            if (c == null) {
                c = new CachedFile(f);
                FILES.put(f.getAbsolutePath(), c);
            }
            c.lines = lines;
            c.length = f.length();
            c.modified = f.lastModified();
            c.dirty = false;
            return new ArrayList<String>(lines);
        }
    }

    private static List<String> readLinesFromDisk(File f) {
        List<String> out = new ArrayList<String>();
        if (!f.isFile()) {
            return out;
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.isEmpty()) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            VeloLog.w(TAG, "Failed reading " + f.getName(), e);
        }
        return out;
    }

    /** Writes every changed file now (call when the app leaves the foreground or memory is low). */
    public static void flushPending() {
        List<CachedFile> dirty = new ArrayList<CachedFile>();
        synchronized (FILE_LOCK) {
            if (pendingFlush != null) {
                pendingFlush.cancel(false);
                pendingFlush = null;
            }
            for (CachedFile c : FILES.values()) {
                if (c.dirty) {
                    dirty.add(c);
                }
            }
        }
        for (CachedFile c : dirty) {
            flushOne(c);
        }
    }

    /** {@link #flushPending()} on the storage thread (never blocks the UI). */
    public static void flushPendingAsync() {
        IO.execute(new Runnable() {
            @Override
            public void run() {
                flushPending();
            }
        });
    }

    /** Drops the in-memory copies (after flushing). Used when memory is low. */
    public static void trimMemory() {
        flushPending();
        synchronized (FILE_LOCK) {
            java.util.Iterator<CachedFile> it = FILES.values().iterator();
            while (it.hasNext()) {
                if (!it.next().dirty) {
                    it.remove();
                }
            }
        }
    }

    private static final Object WRITE_LOCK = new Object();

    private static void flushOne(CachedFile c) {
        synchronized (WRITE_LOCK) {
            flushOneLocked(c);
        }
    }

    private static void flushOneLocked(CachedFile c) {
        List<String> snapshot;
        synchronized (FILE_LOCK) {
            if (!c.dirty) {
                return;
            }
            snapshot = c.lines;
            c.dirty = false;
        }
        writeLinesToDisk(c.file, snapshot);
        synchronized (FILE_LOCK) {
            if (!c.dirty) {
                c.length = c.file.length();
                c.modified = c.file.lastModified();
            }
        }
    }

    private static void scheduleFlushLocked() {
        if (pendingFlush != null && !pendingFlush.isDone()) {
            return;
        }
        pendingFlush = IO.schedule(new Runnable() {
            @Override
            public void run() {
                flushPending();
            }
        }, FLUSH_DELAY_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong> GENERATIONS =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();

    /**
     * Change counter for one storage file (e.g. {@code velo_history.tsv}); bumped on every write so UI
     * caches (omnibox suggestions, new-tab page) reload only when the data really changed.
     */
    public static long generation(String fileName) {
        java.util.concurrent.atomic.AtomicLong g = GENERATIONS.get(fileName);
        return g != null ? g.get() : 0L;
    }

    /** Sum of the generations of history, bookmarks and searches (omnibox suggestion sources). */
    public static long suggestionGeneration() {
        return generation("velo_history.tsv") + generation("velo_bookmarks.tsv") + generation("velo_searches.tsv")
                + generation("velo_sync_tombstones.tsv");
    }

    static void bumpGeneration(String fileName) {
        java.util.concurrent.atomic.AtomicLong g = GENERATIONS.get(fileName);
        if (g == null) {
            java.util.concurrent.atomic.AtomicLong fresh = new java.util.concurrent.atomic.AtomicLong();
            g = GENERATIONS.putIfAbsent(fileName, fresh);
            if (g == null) {
                g = fresh;
            }
        }
        g.incrementAndGet();
    }

    private static void writeLinesAtomic(File target, List<String> lines) {
        if (target == null) {
            return;
        }
        bumpGeneration(target.getName());
        synchronized (FILE_LOCK) {
            CachedFile c = FILES.get(target.getAbsolutePath());
            if (c == null) {
                c = new CachedFile(target);
                FILES.put(target.getAbsolutePath(), c);
            }
            c.lines = Collections.unmodifiableList(new ArrayList<String>(lines));
            c.dirty = true;
            scheduleFlushLocked();
        }
    }

    private static void writeLinesToDisk(File target, List<String> lines) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            VeloLog.i(TAG, "Parent dir exists check: " + parent);
        }
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(l).append('\n');
        }
        try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        } catch (IOException e) {
            VeloLog.w(TAG, "Failed writing " + tmp.getName(), e);
            return;
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target, false)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                VeloLog.w(TAG, "Fallback write failed for " + target.getName(), e);
            }
            if (tmp.exists() && !tmp.delete()) {
                VeloLog.i(TAG, "Temp cleanup pending: " + tmp.getName());
            }
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String enc(String s) {
        return safe(s).replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }

    private static String dec(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 't') out.append('\t');
                else if (n == 'n') out.append('\n');
                else out.append(n);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}

package com.velo.browser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.2.3: Multi-source web search & live real-time Vietnamese data engine for Trợ lý Velo.
 *
 * <ul>
 *   <li><b>LIVE</b>: verified real-time Vietnamese & global feeds (Open-Meteo weather + 3-day forecast,
 *   GiaVang.now SJC/DOJI/PNJ/world gold, Petrolimex retail fuel prices, ER-API exchange rates,
 *   VNDirect VNINDEX/VN30/HNX & Vietnamese stock tickers, Binance 24h crypto prices);</li>
 *   <li><b>NEWS</b>: parallel RSS of major Vietnamese newspapers (with DuckDuckGo fallback);</li>
 *   <li><b>SEARCH</b>: DuckDuckGo Vietnam organic web search + parallel deep article reader ({@link #htmlToDoc})
 *   of top pages + Vietnamese Wikipedia summary;</li>
 *   <li><b>URLS / PAGE</b>: direct page reading or current open Velo tab.</li>
 * </ul>
 * All planning and parsing helpers are pure Java (unit-tested on the JVM without network).
 */
public final class VeloAssistantWeb {

    public static final int NONE = 0;
    public static final int NEWS = 1;
    public static final int URLS = 2;
    public static final int PAGE = 3;
    public static final int SEARCH = 4;
    public static final int LIVE = 5;

    public static final int LIVE_NONE = 0;
    public static final int LIVE_WEATHER = 1;
    public static final int LIVE_GOLD = 2;
    public static final int LIVE_GOLD_ALL = 3;
    public static final int LIVE_FUEL = 4;
    public static final int LIVE_FX = 5;
    public static final int LIVE_INDEX = 6;
    public static final int LIVE_STOCK = 7;
    public static final int LIVE_CRYPTO = 8;

    static final int MAX_BYTES = 450 * 1024;
    static final int MAX_DOC_CHARS = 14_000;
    static final int MAX_SEARCH_PAGE_CHARS = 3_400;
    static final int MAX_CONTEXT_CHARS = 44_000;
    private static final String UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/131.0 Mobile Safari/537.36 Velo";
    private static final String WIKI_UA = "VeloAssistant/1.2.3 (Android; Vietnamese Browser Assistant)";

    private static final String PETROLIMEX_QUERY = "{\"FilterBy\":{\"And\":["
            + "{\"SystemID\":{\"Equals\":\"6783dc1271ff449e95b74a9520964169\"}},"
            + "{\"RepositoryID\":{\"Equals\":\"a95451e23b474fe5886bfb7cf843f53c\"}},"
            + "{\"RepositoryEntityID\":{\"Equals\":\"3801378fe1e045b1afa10de7c5776124\"}},"
            + "{\"Status\":{\"Equals\":\"Published\"}}]},"
            + "\"SortBy\":{\"LastModified\":\"Descending\"},"
            + "\"Pagination\":{\"TotalRecords\":-1,\"TotalPages\":0,\"PageSize\":0,\"PageNumber\":0}}";

    /** One source: display name, address. */
    public static final class Source {
        public final String name;
        public final String url;

        Source(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    /** What to read for a request. */
    public static final class Plan {
        public final int kind;
        public int liveKind = LIVE_NONE;
        public final List<Source> sources = new ArrayList<Source>();
        /** News topic label, live parameter (city / currency / ticker), or web search query. */
        public String topic;
        /** Secondary search query for live market context or Wikipedia lookup. */
        public String secondaryQuery;
        /** 1.3.4: weather asked without naming a city. */
        public boolean cityGuessed;
        /** 1.3.4: the question is about what is around the phone. */
        public boolean nearby;
        /** Where the phone roughly is, when the question needs it and the user allows it. */
        VeloAssistantPlace place;
        /** Items to take from each feed. */
        public int perFeed = 6;

        Plan(int kind) {
            this.kind = kind;
        }

        /** True when the answer depends on where the user is. */
        public boolean wantsPlace() {
            return nearby || cityGuessed;
        }

        void usePlace(VeloAssistantPlace p) {
            place = p;
            if (cityGuessed) {
                topic = p.label();
            } else if (nearby && p.name != null) {
                topic = topic.replaceAll("(?iU)\\s*\\b(ở |tại )?(gần đây|gần tôi|gần mình|quanh đây|xung quanh đây|đây|gần chỗ tôi|"
                        + "gần nhất|gan day|gan nhat|quanh day)\\b", "").trim() + " gần " + p.name;
            }
        }

        /** Human-readable status label ("VnExpress, Tuổi Trẻ", "Thời tiết Đà Nẵng", "Tìm trên web…"). */
        public String label() {
            if (kind == LIVE) {
                switch (liveKind) {
                    case LIVE_WEATHER:
                        return "thời tiết " + (topic != null ? topic : "Hà Nội");
                    case LIVE_GOLD:
                    case LIVE_GOLD_ALL:
                        return "giá vàng trực tuyến";
                    case LIVE_FUEL:
                        return "giá xăng dầu Petrolimex";
                    case LIVE_FX:
                        return "tỷ giá " + (topic != null ? topic : "ngoại tệ");
                    case LIVE_INDEX:
                        return "chỉ số " + (topic != null ? topic : "VNINDEX");
                    case LIVE_STOCK:
                        return "cổ phiếu " + (topic != null ? topic : "");
                    case LIVE_CRYPTO:
                        return "giá " + (topic != null ? topic : "tiền số");
                    default:
                        return "dữ liệu trực tuyến";
                }
            }
            if (kind == SEARCH) {
                return topic != null && !topic.isEmpty() ? "\"" + topic + "\"" : "trên web";
            }
            StringBuilder b = new StringBuilder();
            for (Source s : sources) {
                if (b.indexOf(s.name) >= 0) {
                    continue;
                }
                if (b.length() > 0) {
                    b.append(", ");
                }
                b.append(s.name);
            }
            return b.toString();
        }
    }

    /** A document that was read. */
    public static final class Doc {
        public final String source;
        public final String title;
        public final String url;
        public final String text;

        Doc(String source, String title, String url, String text) {
            this.source = source;
            this.title = title;
            this.url = url;
            this.text = text;
        }
    }

    private VeloAssistantWeb() {
    }

    // ------------------------------------------------------------------ sources

    static final String[][] PAPERS = {
            {"vnexpress", "VnExpress", "https://vnexpress.net/rss/thoi-su.rss", "https://vnexpress.net/rss/the-gioi.rss",
                    "https://vnexpress.net/rss/kinh-doanh.rss", "https://vnexpress.net/rss/the-thao.rss",
                    "https://vnexpress.net/rss/khoa-hoc-cong-nghe.rss", "https://vnexpress.net/rss/giai-tri.rss",
                    "https://vnexpress.net/rss/suc-khoe.rss", "https://vnexpress.net/rss/phap-luat.rss"},
            {"tuoi tre", "Tuổi Trẻ", "https://tuoitre.vn/rss/thoi-su.rss", "https://tuoitre.vn/rss/the-gioi.rss",
                    "https://tuoitre.vn/rss/kinh-doanh.rss", "https://tuoitre.vn/rss/the-thao.rss",
                    "https://tuoitre.vn/rss/nhip-song-so.rss", "https://tuoitre.vn/rss/giai-tri.rss",
                    "https://tuoitre.vn/rss/suc-khoe.rss", "https://tuoitre.vn/rss/phap-luat.rss"},
            {"thanh nien", "Thanh Niên", "https://thanhnien.vn/rss/thoi-su.rss", "https://thanhnien.vn/rss/the-gioi.rss",
                    "https://thanhnien.vn/rss/kinh-te.rss", "https://thanhnien.vn/rss/the-thao.rss",
                    "https://thanhnien.vn/rss/cong-nghe.rss", "https://thanhnien.vn/rss/giai-tri.rss",
                    "https://thanhnien.vn/rss/suc-khoe.rss", "https://thanhnien.vn/rss/thoi-su/phap-luat.rss"},
            {"dan tri", "Dân trí", "https://dantri.com.vn/rss/thoi-su.rss", "https://dantri.com.vn/rss/the-gioi.rss",
                    "https://dantri.com.vn/rss/kinh-doanh.rss", "https://dantri.com.vn/rss/the-thao.rss",
                    "https://dantri.com.vn/rss/cong-nghe.rss", "https://dantri.com.vn/rss/giai-tri.rss",
                    "https://dantri.com.vn/rss/suc-khoe.rss", "https://dantri.com.vn/rss/phap-luat.rss"},
            {"bbc", "BBC Tiếng Việt", "https://feeds.bbci.co.uk/vietnamese/rss.xml",
                    "https://feeds.bbci.co.uk/vietnamese/rss.xml", null, null, null, null, null, null},
            {"vietnamnet", "VietNamNet", "https://vietnamnet.vn/thoi-su.rss", "https://vietnamnet.vn/the-gioi.rss",
                    "https://vietnamnet.vn/kinh-doanh.rss", "https://vietnamnet.vn/the-thao.rss",
                    "https://vietnamnet.vn/thong-tin-truyen-thong.rss", "https://vietnamnet.vn/giai-tri.rss",
                    "https://vietnamnet.vn/suc-khoe.rss", "https://vietnamnet.vn/phap-luat.rss"},
            {"cafef", "CafeF", null, null, "https://cafef.vn/thi-truong-chung-khoan.rss", null, null, null, null, null},
    };

    static final String[][] TOPICS = {
            {"the gioi", "1", "Thế giới"}, {"quoc te", "1", "Thế giới"},
            {"kinh doanh", "2", "Kinh doanh"}, {"kinh te", "2", "Kinh doanh"}, {"tai chinh", "2", "Kinh doanh"},
            {"chung khoan", "2", "Kinh doanh"}, {"thi truong", "2", "Kinh doanh"},
            {"the thao", "3", "Thể thao"}, {"bong da", "3", "Thể thao"},
            {"cong nghe", "4", "Công nghệ"}, {"so hoa", "4", "Công nghệ"}, {"khoa hoc", "4", "Công nghệ"},
            {"giai tri", "5", "Giải trí"}, {"showbiz", "5", "Giải trí"}, {"van hoa", "5", "Giải trí"},
            {"suc khoe", "6", "Sức khỏe"}, {"y te", "6", "Sức khỏe"},
            {"phap luat", "7", "Pháp luật"}, {"an ninh", "7", "Pháp luật"},
            {"thoi su", "0", "Thời sự"}, {"trong nuoc", "0", "Thời sự"}, {"xa hoi", "0", "Thời sự"},
    };

    private static final String[][] CURRENCIES = {
            {"do la my", "USD"}, {"do la uc", "AUD"}, {"do la sing", "SGD"}, {"do la canada", "CAD"},
            {"usd", "USD"}, {"do la", "USD"}, {"dola", "USD"}, {"dong do", "USD"},
            {"eur", "EUR"}, {"euro", "EUR"},
            {"jpy", "JPY"}, {"yen nhat", "JPY"}, {"dong yen", "JPY"}, {"yen", "JPY"},
            {"krw", "KRW"}, {"won han", "KRW"}, {"won", "KRW"},
            {"cny", "CNY"}, {"rmb", "CNY"}, {"nhan dan te", "CNY"}, {"dong te", "CNY"},
            {"gbp", "GBP"}, {"bang anh", "GBP"},
            {"aud", "AUD"}, {"do uc", "AUD"},
            {"sgd", "SGD"}, {"do sing", "SGD"},
            {"thb", "THB"}, {"baht", "THB"}, {"bat thai", "THB"},
            {"cad", "CAD"}, {"chf", "CHF"}, {"twd", "TWD"}, {"hkd", "HKD"}
    };

    private static final String[][] CRYPTOS = {
            {"bitcoin", "BTC"}, {"btc", "BTC"},
            {"ethereum", "ETH"}, {"ether", "ETH"}, {"eth", "ETH"},
            {"solana", "SOL"}, {"sol", "SOL"},
            {"bnb", "BNB"}, {"binance coin", "BNB"},
            {"xrp", "XRP"}, {"ripple", "XRP"},
            {"dogecoin", "DOGE"}, {"doge", "DOGE"},
            {"toncoin", "TON"}, {"cardano", "ADA"}, {"ada", "ADA"}
    };

    private static final Pattern NEWS_WORDS = Pattern.compile(
            "\\b(tin tuc|tin moi|tin nong|tin chinh|tin noi bat|ban tin|diem bao|doc bao|diem tin|thoi su|tong hop tin|"
                    + "tom tat tin|co tin gi|tin gi moi|tin hom nay|tin sang nay|tin toi nay|tin trong ngay|bao chi|"
                    + "headline|news|co gi moi|co gi hot|tin the thao|tin cong nghe|tin kinh te|tin the gioi|"
                    + "tin giai tri|tin suc khoe|tin phap luat|tin bong da|bao hom nay|tren bao)\\b");
    private static final Pattern URL_IN_TEXT = Pattern.compile(
            "(https?://[^\\s<>\"]+|\\b(?:www\\.)?[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:vn|com|net|org|io|info|gov|edu|co|tv|me|app)(?:/[^\\s<>\"]*)?)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE_WORDS = Pattern.compile(
            "\\b(trang nay|bai nay|bai bao nay|bai viet nay|video nay|trang dang mo|trang dang xem|tab nay|"
                    + "trang hien tai|noi dung nay|trang web nay)\\b");

    private static final Pattern CREATIVE_OR_LOCAL = Pattern.compile(
            "^(viet |soan |lam tho|ke chuyen|dich |sua loi chinh ta|tom tat doan|giai thich |phan tich doan|"
                    + "viet giup|soan giup|dat cau|viet code|viet ham|tinh nham)\\b");

    private static final Pattern CASUAL_OR_SELF = Pattern.compile(
            "^(?:(ban|em|may|velo|tro ly|anh|chi|thieu gia|bon thieu gia|bo may|tao)\\s+"
                    + "(la ai|ten gi|ten la gi|biet lam gi|lam duoc gi|bao nhieu tuoi|o dau)\\b|"
                    + "(chao|xin chao|alo|hi|hello|hey|cam on)\\b)|"
                    + "\\bhom nay\\s+(an gi|nau gi|mac gi|lam gi|minh buon|chan qua|met qua|vui qua)\\b");

    private static final Pattern SEARCH_SIGNALS = Pattern.compile(
            "\\b(tim |tim hieu|tra cuu|so sanh|danh gia|review|cau hinh|thong so|gia bao nhieu|bao nhieu tien|"
                    + "gia ban|lich thi dau|lich chieu|ket qua|ty so|bang xep hang|moi nhat|hien nay|hien tai|"
                    + "hom nay|nam nay|2024|2025|2026|2027|sinh nam|nam bao nhieu|la ai|o dau|dia chi|"
                    + "quan nao ngon|top \\d|nghi dinh|thong tu|luat |muc phat|phat bao nhieu|lai suat|thu tuc|huong dan dang ky|ra mat)\\b");

    private static final Pattern VOLATILE_FACT = Pattern.compile(
            "\\b(gia vang|ty gia|lai suat|nghi dinh|thong tu|muc phat|phat bao nhieu|bo luat|theo luat|"
                    + "luat (dat dai|lao dong|giao thong|nha o|dau tu|doanh nghiep|thue|hon nhan|hinh su|dan su|"
                    + "bao hiem|an ninh|cu tru|can cuoc|xay dung|dien luc)|thoi tiet|tin tuc|gia xang)\\b");

    /**
     * 1.3.4: prices, rates, law, weather and news change: without a source there is no answer, never one from
     * the model's memory.
     */
    static boolean mustHaveSource(String prompt, Plan plan) {
        if (plan == null) {
            return false;
        }
        return plan.kind == LIVE || plan.kind == NEWS || (plan.kind == SEARCH
                && VOLATILE_FACT.matcher(VeloAssistantCommands.fold(prompt == null ? "" : prompt)).find());
    }

    static boolean isCasual(String folded) {
        return CASUAL_OR_SELF.matcher(folded).find();
    }

    // ------------------------------------------------------------------ planning (pure)

    /** Backward-compatible overload assuming web search is enabled. */
    public static Plan plan(String prompt, boolean pageOpen) {
        return plan(prompt, pageOpen, true);
    }

    /** Explicit search plan used by the agentic {@code [[velo:search|…]]} second pass. */
    public static Plan planForSearch(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            return new Plan(NONE);
        }
        Plan p = plan(q, false, true);
        if (p.kind == LIVE || p.kind == NEWS || p.kind == URLS) {
            return p;
        }
        Plan s = new Plan(SEARCH);
        s.topic = cleanSearchQuery(q);
        return s;
    }

    /**
     * Decides what live feeds or web pages to read for {@code prompt}.
     * {@code pageOpen}: a tab is open in Velo; {@code webEnabled}: user allowed web search.
     */
    public static Plan plan(String prompt, boolean pageOpen, boolean webEnabled) {
        if (prompt == null) {
            return new Plan(NONE);
        }
        String trimmed = prompt.trim();
        if (trimmed.isEmpty()) {
            return new Plan(NONE);
        }
        String f = VeloAssistantCommands.fold(trimmed);
        if (pageOpen && PAGE_WORDS.matcher(f).find()) {
            return new Plan(PAGE);
        }
        // Explicit addresses (not e-mail addresses)
        Matcher um = URL_IN_TEXT.matcher(trimmed);
        Plan urls = new Plan(URLS);
        while (um.find() && urls.sources.size() < 3) {
            String u = um.group(1);
            int at = um.start(1);
            if (at > 0 && trimmed.charAt(at - 1) == '@') {
                continue;
            }
            u = u.replaceAll("[).,;!?]+$", "");
            if (!u.startsWith("http")) {
                u = "https://" + u;
            }
            String host = UrlClassifier.extractHost(u);
            if (host == null || host.isEmpty()) {
                continue;
            }
            urls.sources.add(new Source(host.startsWith("www.") ? host.substring(4) : host, u));
        }
        boolean newsy = NEWS_WORDS.matcher(f).find();
        if (!urls.sources.isEmpty() && !(newsy && isHomeOfPaper(urls.sources))) {
            return urls;
        }
        if (!webEnabled) {
            return new Plan(NONE);
        }

        // 1. News & newspaper requests ("tổng hợp tin tức", "VnExpress có gì mới", "tin tức về giá vàng")
        List<Integer> papers = new ArrayList<Integer>();
        for (int i = 0; i < PAPERS.length; i++) {
            String id = PAPERS[i][0];
            if (f.contains(id) || f.contains(id.replace(" ", ""))) {
                papers.add(i);
            }
        }
        if (newsy || (!papers.isEmpty()
                && f.matches(".*\\b(co gi|doc|tom tat|tong hop|diem|moi nhat|hom nay|dang noi|dua tin|viet gi)\\b.*"))) {
            return buildNewsPlan(trimmed, f, papers);
        }

        // 2. Live real-time data feeds (weather, gold, fuel, FX, VNINDEX, VN stocks, crypto)
        Plan live = detectLivePlan(trimmed, f);
        if (live != null) {
            return live;
        }

        // 3. General factual / web search queries (skip pure creative / local translation / identity & casual chat)
        String cleanF = f.replaceAll("^(velo oi|hey velo|cho minh hoi|cho hoi|hoi|giup minh|lam on)\\s*,?\\s*", "");
        if (CASUAL_OR_SELF.matcher(cleanF).find()) {
            return new Plan(NONE);
        }
        if (CREATIVE_OR_LOCAL.matcher(cleanF).find()
                && !cleanF.matches(".*\\b(hom nay|moi nhat|2025|2026|gia bao nhieu)\\b.*")) {
            return new Plan(NONE);
        }
        boolean nearby = VeloAssistantPlace.isNearby(trimmed);
        if (nearby || SEARCH_SIGNALS.matcher(cleanF).find()) {
            Plan s = new Plan(SEARCH);
            s.nearby = nearby;
            s.topic = cleanSearchQuery(trimmed);
            if (isEncyclopedic(cleanF)) {
                s.secondaryQuery = wikiSubject(trimmed, cleanF);
            }
            return s;
        }
        return new Plan(NONE);
    }

    private static Plan buildNewsPlan(String prompt, String f, List<Integer> papers) {
        int topic = 0;
        String topicLabel = null;
        for (String[] t : TOPICS) {
            if (f.contains(t[0])) {
                topic = Integer.parseInt(t[1]);
                topicLabel = t[2];
                break;
            }
        }
        Plan p = new Plan(NEWS);
        String subject = subject(prompt, f);
        if (subject != null && topicLabel == null && papers.isEmpty()) {
            p.topic = subject;
            p.secondaryQuery = subject + " tin mới nhất";
            p.perFeed = 10;
            p.sources.add(new Source("Google Tin tức", "https://news.google.com/rss/search?q=" + enc(subject)
                    + "&hl=vi&gl=VN&ceid=VN:vi"));
            return p;
        }
        p.topic = topicLabel;
        if (papers.isEmpty()) {
            papers.add(0);
            papers.add(1);
            papers.add(2);
            papers.add(3);
        }
        p.perFeed = papers.size() == 1 ? 12 : papers.size() == 2 ? 8 : 6;
        for (int i : papers) {
            String[] row = PAPERS[i];
            String u = row[2 + topic];
            if (u == null) {
                u = row[2];
            }
            if (u == null) {
                for (int k = 2; k < row.length && u == null; k++) {
                    u = row[k];
                }
            }
            if (u != null) {
                p.sources.add(new Source(row[1], u));
            }
        }
        return p;
    }

    private static Plan detectLivePlan(String orig, String f) {
        // Weather
        if (f.matches(".*\\b(thoi tiet|nhiet do|du bao thoi tiet|troi mua|co mua khong|troi nang|bao nhieu do c|"
                + "binh minh luc|hoang hon luc|mat troi (moc|lan)|may gio (binh minh|hoang hon))\\b.*")
                || (f.contains("troi") && f.matches(".*\\b(mua|nang|lanh|nong|am uot|bao)\\b.*")
                && f.matches(".*\\b(hom nay|ngay mai|mai|tuan nay|3 ngay|bay gio|hien tai|khong)\\b.*"))) {
            Plan p = new Plan(LIVE);
            p.liveKind = LIVE_WEATHER;
            String city = namedCity(orig, f);
            p.cityGuessed = city == null;
            p.topic = city == null ? DEFAULT_CITY : city;
            return p;
        }
        // Gold
        if (f.matches(".*\\b(gia vang|vang sjc|vang nhan|vang 9999|vang mieng|vang pnj|vang doji|vang the gioi)\\b.*")) {
            Plan p = new Plan(LIVE);
            p.liveKind = f.matches(".*\\b(nhan|pnj|doji|bao tin|thuong hieu|cac loai)\\b.*") ? LIVE_GOLD_ALL : LIVE_GOLD;
            p.topic = "giá vàng";
            p.secondaryQuery = "giá vàng hôm nay biến động";
            return p;
        }
        // Fuel (Petrolimex)
        if (f.matches(".*\\b(gia xang|xang ron|ron 95|xang e5|gia dau diesel|xang dau hom nay)\\b.*")) {
            Plan p = new Plan(LIVE);
            p.liveKind = LIVE_FUEL;
            p.topic = "giá xăng dầu";
            return p;
        }
        // Stock market indices
        Matcher idxM = Pattern.compile("\\b(vnindex|vn-index|vn30|hnx|hnx-index|upcom)\\b").matcher(f);
        if (idxM.find() || f.matches(".*\\b(chi so chung khoan|thi truong chung khoan hom nay)\\b.*")) {
            Plan p = new Plan(LIVE);
            p.liveKind = LIVE_INDEX;
            String sym = idxM.reset().find() ? idxM.group(1).replace("-", "").toUpperCase(Locale.ROOT) : "VNINDEX";
            if ("HNXINDEX".equals(sym)) {
                sym = "HNX";
            }
            p.topic = sym;
            return p;
        }
        // Individual Vietnamese stock ticker ("cổ phiếu FPT", "mã VNM")
        Matcher stkM = Pattern.compile("\\b(?:co phieu|ma co phieu|ma ck|gia ma)\\s+([a-z]{3})\\b").matcher(f);
        if (stkM.find()) {
            Plan p = new Plan(LIVE);
            p.liveKind = LIVE_STOCK;
            p.topic = stkM.group(1).toUpperCase(Locale.ROOT);
            p.secondaryQuery = "cổ phiếu " + p.topic;
            return p;
        }
        // Crypto
        if (f.matches(".*\\b(gia |ty gia |bao nhieu |hom nay |hien tai ).*\\b(bitcoin|btc|ethereum|eth|solana|bnb|xrp|dogecoin|doge|toncoin|cardano)\\b.*")
                || f.matches(".*\\b(bitcoin|btc|ethereum|eth|solana|bnb|xrp|dogecoin)\\b.*\\b(gia|usd|bao nhieu|hom nay|hien tai|tang|giam)\\b.*")) {
            for (String[] c : CRYPTOS) {
                if (Pattern.compile("\\b" + c[0] + "\\b").matcher(f).find()) {
                    Plan p = new Plan(LIVE);
                    p.liveKind = LIVE_CRYPTO;
                    p.topic = c[1];
                    return p;
                }
            }
        }
        // Foreign exchange rates ("tỷ giá USD", "1000 yên Nhật đổi ra tiền Việt")
        if (f.matches(".*\\b(ty gia|doi sang tien viet|doi ra tien viet|bao nhieu tien viet|bang bao nhieu vnd|doi ra vnd)\\b.*")
                || (f.contains("gia ") && f.matches(".*\\b(usd|do la|euro|eur|yen nhat|won|nhan dan te|bang anh)\\b.*"))) {
            String cur = "USD";
            for (String[] c : CURRENCIES) {
                if (Pattern.compile("\\b" + c[0] + "\\b").matcher(f).find()) {
                    cur = c[1];
                    break;
                }
            }
            Plan p = new Plan(LIVE);
            p.liveKind = LIVE_FX;
            p.topic = cur;
            return p;
        }
        return null;
    }

    static final String DEFAULT_CITY = "Hà Nội";

    static String extractCity(String orig, String f) {
        String c = namedCity(orig, f);
        return c == null ? DEFAULT_CITY : c;
    }

    /** The city named in a weather question, or null ("hôm nay thế nào", "ở đây"). */
    static String namedCity(String orig, String f) {
        Matcher m = Pattern.compile(
                "(?:thoi tiet|nhiet do|du bao thoi tiet)\\s+(?:o|tai|khu vuc|thanh pho|tp\\.?|tinh)?\\s*([^,?.;!]+)")
                .matcher(f);
        String raw = null;
        if (m.find() && orig.length() == f.length()) {
            raw = orig.substring(m.start(1), m.end(1));
        } else {
            Matcher m2 = Pattern.compile("\\b(?:o|tai)\\s+([A-ZÀ-ỸĐ][^,?.;!]+)").matcher(orig);
            if (m2.find()) {
                raw = m2.group(1);
            }
        }
        if (raw != null) {
            String c = raw.replaceAll("(?i)\\b(hôm nay|hom nay|ngày mai|ngay mai|mai|3 ngày|ba ngày|tuần này|"
                    + "bây giờ|hiện tại|thế nào|ra sao|như thế nào|có mưa|không|nhé|nha|ạ|vậy|sáng nay|tối nay|"
                    + "chiều nay|cuối tuần|tới|sắp tới)\\b.*$", "").trim();
            c = c.replaceAll("(?i)^(ở|tại|thành phố|tp\\.?|tỉnh)\\s+", "").trim();
            if (c.length() >= 2 && c.length() <= 40 && !VeloAssistantPlace.isHereWord(c)) {
                String cf = VeloAssistantCommands.fold(c);
                if (cf.equals("sai gon") || cf.equals("tphcm") || cf.equals("tp hcm") || cf.equals("hcm")) {
                    return "Thành phố Hồ Chí Minh";
                }
                return c;
            }
        }
        return null;
    }

    private static boolean isEncyclopedic(String cleanF) {
        return cleanF.matches(".*\\b(la ai|sinh nam|mat nam|tieu su|lich su|nguon goc|thu do cua)\\b.*");
    }

    private static String wikiSubject(String orig, String cleanF) {
        String s = cleanSearchQuery(orig);
        s = s.replaceAll("(?i)\\s+(là ai|la ai|sinh năm bao nhiêu|sinh năm nào|mất năm nào|là gì)\\s*$", "").trim();
        return s.length() >= 2 ? s : null;
    }

    static String cleanSearchQuery(String orig) {
        String s = orig.trim().replaceAll("[?!.]+$", "").trim();
        s = s.replaceAll("(?i)^(velo ơi|hey velo|cho mình hỏi|cho hỏi|giúp mình|làm ơn)\\s*,?\\s*", "");
        s = s.replaceAll("(?i)^(hãy\\s+)?(tìm kiếm|tìm hiểu về|tìm hiểu|tra cứu|tìm giúp mình|tìm cho mình|tìm)\\s+", "");
        s = s.replaceAll("(?i)\\s+(giúp mình|cho mình|nhé|nha|với|ạ)$", "").trim();
        return s.isEmpty() ? orig.trim() : s;
    }

    private static boolean isHomeOfPaper(List<Source> s) {
        for (Source x : s) {
            String path = x.url.replaceFirst("^https?://[^/]+", "");
            if (!(path.isEmpty() || path.equals("/"))) {
                return false;
            }
        }
        return true;
    }

    static String subject(String prompt, String folded) {
        Matcher m = Pattern.compile("\\b(ve|lien quan den|lien quan toi|xung quanh)\\s+(.+)$").matcher(folded);
        if (!m.find()) {
            return null;
        }
        String s = prompt.substring(m.start(2)).trim();
        s = s.replaceAll("(?i)[?.!]+$", "");
        s = s.replaceAll("(?i)\\s+(hôm nay|hom nay|mới nhất|moi nhat|gần đây|gan day|sáng nay|tối nay|trong ngày|nhé|nha|đi|giúp mình|giúp tôi)\\s*$", "");
        s = s.replaceAll("(?i)\\s+(hôm nay|hom nay|mới nhất|moi nhat|gần đây|gan day)\\s*$", "").trim();
        return s.length() >= 2 && s.length() <= 80 ? s : null;
    }

    static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    private static String base64(byte[] data) {
        final char[] tbl = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = (i + 1 < data.length) ? (data[i + 1] & 0xFF) : 0;
            int b2 = (i + 2 < data.length) ? (data[i + 2] & 0xFF) : 0;
            sb.append(tbl[b0 >> 2]);
            sb.append(tbl[((b0 & 3) << 4) | (b1 >> 4)]);
            sb.append(i + 1 < data.length ? tbl[((b1 & 15) << 2) | (b2 >> 6)] : '=');
            sb.append(i + 2 < data.length ? tbl[b2 & 63] : '=');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ pure parsers (tested)

    private static final Pattern DDG_LINK = Pattern.compile(
            "<a\\b[^>]*class=\"[^\"]*\\bresult__a\\b[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern DDG_SNIPPET = Pattern.compile(
            "class=\"[^\"]*\\bresult__snippet\\b[^\"]*\"[^>]*>(.*?)</(?:a|div|span)>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern UDDG_PARAM = Pattern.compile("(?:[?&]|&amp;)uddg=([^&\"]+)");

    /** Parses DuckDuckGo HTML organic search results (skipping DDG ad redirects). */
    public static List<Doc> parseDuckDuckGo(String html, int max) {
        List<Doc> out = new ArrayList<Doc>();
        if (html == null || html.isEmpty() || max <= 0) {
            return out;
        }
        List<String> snippets = new ArrayList<String>();
        Matcher sm = DDG_SNIPPET.matcher(html);
        while (sm.find()) {
            snippets.add(clean(sm.group(1)));
        }
        Matcher lm = DDG_LINK.matcher(html);
        int idx = 0;
        while (lm.find() && out.size() < max) {
            String rawHref = unescape(lm.group(1)).trim();
            String title = clean(lm.group(2));
            String snip = idx < snippets.size() ? snippets.get(idx) : "";
            idx++;
            String realUrl = rawHref;
            Matcher um = UDDG_PARAM.matcher(rawHref);
            if (um.find()) {
                try {
                    realUrl = URLDecoder.decode(um.group(1), "UTF-8");
                } catch (Exception e) {
                    realUrl = um.group(1);
                }
            } else if (realUrl.startsWith("//")) {
                realUrl = "https:" + realUrl;
            }
            if (!realUrl.startsWith("https://") && !realUrl.startsWith("http://")) {
                continue;
            }
            String host = UrlClassifier.extractHost(realUrl);
            if (host == null || host.isEmpty() || host.contains("duckduckgo.com") || rawHref.contains("ad_domain=")) {
                continue;
            }
            String displayHost = host.startsWith("www.") ? host.substring(4) : host;
            boolean dup = false;
            for (Doc d : out) {
                if (d.url.equals(realUrl)) {
                    dup = true;
                    break;
                }
            }
            if (!dup && !title.isEmpty()) {
                out.add(new Doc(displayHost, title, realUrl, snip));
            }
        }
        return out;
    }

    /** Parses Vietnamese Wikipedia search + REST summary JSON into a single verified document. */
    public static Doc parseWikipedia(String searchJson, String summaryJson) {
        Object sRoot = MiniJson.parse(searchJson);
        String foundTitle = MiniJson.str(MiniJson.path(sRoot, "query", "search", 0, "title"));
        Object sumRoot = MiniJson.parse(summaryJson);
        if (sumRoot == null) {
            return null;
        }
        String title = MiniJson.str(MiniJson.get(sumRoot, "title"));
        if (title == null || title.isEmpty()) {
            title = foundTitle;
        }
        String extract = MiniJson.str(MiniJson.get(sumRoot, "extract"));
        if (extract == null || extract.trim().isEmpty()) {
            return null;
        }
        String pageUrl = MiniJson.str(MiniJson.path(sumRoot, "content_urls", "desktop", "page"));
        if (pageUrl == null || !pageUrl.startsWith("http")) {
            pageUrl = "https://vi.wikipedia.org/wiki/" + enc((title != null ? title : "").replace(' ', '_'));
        }
        String text = extract.length() > 1800 ? extract.substring(0, 1800) + "…" : extract;
        return new Doc("Wikipedia", title != null ? title : "Wikipedia", pageUrl, text.trim());
    }

    /** Parses Open-Meteo geocoding + 3-day forecast JSON into a rich Vietnamese weather report. */
    public static Doc parseWeather(String geoJson, String forecastJson) {
        Object g = MiniJson.parse(geoJson);
        String name = MiniJson.str(MiniJson.path(g, "results", 0, "name"));
        Object fc = MiniJson.parse(forecastJson);
        Object cur = MiniJson.get(fc, "current");
        if (cur == null) {
            return null;
        }
        double temp = num(MiniJson.get(cur, "temperature_2m"), Double.NaN);
        if (Double.isNaN(temp)) {
            return null;
        }
        double feels = num(MiniJson.get(cur, "apparent_temperature"), temp);
        int hum = (int) Math.round(num(MiniJson.get(cur, "relative_humidity_2m"), 0));
        int code = (int) Math.round(num(MiniJson.get(cur, "weather_code"), -1));
        double wind = num(MiniJson.get(cur, "wind_speed_10m"), 0);

        String place = (name == null || name.isEmpty()) ? "Khu vực tra cứu" : name;
        StringBuilder b = new StringBuilder(420);
        b.append("Thời tiết ").append(place).append(" hiện tại: ")
                .append(fmt1(temp)).append("°C (cảm giác như ").append(fmt1(feels)).append("°C), ")
                .append(weatherConditionVi(code)).append(", độ ẩm ").append(hum)
                .append("%, gió ").append(fmt1(wind)).append(" km/h.");

        Object daily = MiniJson.get(fc, "daily");
        String rise = MiniJson.str(MiniJson.path(daily, "sunrise", 0));
        String set = MiniJson.str(MiniJson.path(daily, "sunset", 0));
        if (rise != null && set != null && rise.length() >= 16 && set.length() >= 16) {
            b.append("\nHôm nay mặt trời mọc lúc ").append(rise, 11, 16).append(", lặn lúc ").append(set, 11, 16).append('.');
        }
        List<Object> dates = MiniJson.arr(MiniJson.get(daily, "time"));
        List<Object> maxs = MiniJson.arr(MiniJson.get(daily, "temperature_2m_max"));
        List<Object> mins = MiniJson.arr(MiniJson.get(daily, "temperature_2m_min"));
        List<Object> rains = MiniJson.arr(MiniJson.get(daily, "precipitation_probability_max"));
        List<Object> codes = MiniJson.arr(MiniJson.get(daily, "weather_code"));
        if (dates != null && maxs != null && mins != null) {
            b.append("\nDự báo 3 ngày tới:");
            int n = Math.min(3, Math.min(dates.size(), Math.min(maxs.size(), mins.size())));
            for (int i = 0; i < n; i++) {
                String dayLabel = i == 0 ? "Hôm nay (" + dates.get(i) + ")"
                        : i == 1 ? "Ngày mai (" + dates.get(i) + ")" : "Ngày kia (" + dates.get(i) + ")";
                b.append("\n- ").append(dayLabel).append(": ")
                        .append(fmt1(num(mins.get(i), 0))).append("–").append(fmt1(num(maxs.get(i), 0))).append("°C");
                if (codes != null && i < codes.size()) {
                    b.append(", ").append(weatherConditionVi((int) Math.round(num(codes.get(i), -1))));
                }
                if (rains != null && i < rains.size()) {
                    b.append(", khả năng mưa ").append((int) Math.round(num(rains.get(i), 0))).append("%");
                }
            }
        }
        return new Doc("Open-Meteo", "Thời tiết " + place, "https://open-meteo.com/", b.toString());
    }

    static String weatherConditionVi(int code) {
        if (code == 0) {
            return "trời quang đãng";
        }
        if (code == 1 || code == 2) {
            return "ít mây";
        }
        if (code == 3) {
            return "nhiều mây";
        }
        if (code == 45 || code == 48) {
            return "có sương mù";
        }
        if (code >= 51 && code <= 57) {
            return "mưa phùn";
        }
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) {
            return code == 65 || code == 82 ? "mưa to" : "có mưa rào";
        }
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) {
            return "có tuyết";
        }
        if (code >= 95 && code <= 99) {
            return "mưa dông";
        }
        return "thời tiết ổn định";
    }

    /** Parses GiaVang.now JSON (both VND/lượng domestic brands and USD/oz world gold). */
    public static Doc parseGold(String json) {
        Object root = MiniJson.parse(json);
        if (root == null) {
            return null;
        }
        String time = MiniJson.str(MiniJson.get(root, "time"));
        String date = MiniJson.str(MiniJson.get(root, "date"));
        String when = ((time != null ? time + " " : "") + (date != null ? date : "")).trim();
        Map<String, Object> prices = MiniJson.obj(MiniJson.get(root, "prices"));
        StringBuilder b = new StringBuilder(600);
        b.append("Bảng giá vàng cập nhật").append(when.isEmpty() ? "" : " lúc " + when).append(':');
        int count = 0;
        if (prices != null) {
            for (Map.Entry<String, Object> e : prices.entrySet()) {
                Map<String, Object> item = MiniJson.obj(e.getValue());
                if (item == null) {
                    continue;
                }
                appendGoldLine(b, item);
                count++;
            }
        } else if (MiniJson.get(root, "buy") != null) {
            appendGoldLine(b, MiniJson.obj(root));
            count++;
        }
        if (count == 0) {
            return null;
        }
        return new Doc("GiaVang.now", "Giá vàng SJC, vàng nhẫn & thế giới", "https://giavang.now/", b.toString());
    }

    private static void appendGoldLine(StringBuilder b, Map<String, Object> item) {
        if (item == null) {
            return;
        }
        String name = MiniJson.str(item.get("name"));
        String cur = MiniJson.str(item.get("currency"));
        double buy = num(item.get("buy"), 0);
        double sell = num(item.get("sell"), 0);
        double chg = num(item.get("change_sell"), 0);
        if (buy <= 0 && sell <= 0) {
            return;
        }
        b.append("\n- ").append(name != null ? name : "Vàng").append(": ");
        if ("USD".equalsIgnoreCase(cur)) {
            b.append("mua ").append(fmt2(buy)).append(" USD/oz, bán ").append(fmt2(sell)).append(" USD/oz");
            if (Math.abs(chg) >= 0.01) {
                b.append(" (biến động ").append(chg > 0 ? "+" : "").append(fmt2(chg)).append(" USD)");
            }
        } else {
            b.append("mua vào ").append(fmtVnd(Math.round(buy))).append(" đ/lượng, bán ra ")
                    .append(fmtVnd(Math.round(sell))).append(" đ/lượng");
            if (Math.abs(chg) >= 1) {
                long c = Math.round(chg);
                b.append(" (thay đổi ").append(c > 0 ? "+" : "").append(fmtVnd(c)).append(" đ)");
            }
        }
    }

    /** Parses Petrolimex retail fuel JSON (Zone 1 & Zone 2 VND/litre). */
    public static Doc parseFuel(String json) {
        Object root = MiniJson.parse(json);
        List<Object> objs = MiniJson.arr(MiniJson.get(root, "Objects"));
        if (objs == null || objs.isEmpty()) {
            return null;
        }
        String updated = "";
        StringBuilder b = new StringBuilder(480);
        for (Object o : objs) {
            String title = MiniJson.str(MiniJson.get(o, "Title"));
            long z1 = Math.round(num(MiniJson.get(o, "Zone1Price"), 0));
            long z2 = Math.round(num(MiniJson.get(o, "Zone2Price"), 0));
            if (updated.isEmpty()) {
                String lm = MiniJson.str(MiniJson.get(o, "LastModified"));
                if (lm != null && lm.length() >= 10) {
                    updated = lm.substring(0, 10);
                }
            }
            if (title != null && z1 > 0) {
                b.append("\n- ").append(title).append(": Vùng 1 ").append(fmtVnd(z1))
                        .append(" đ/lít, Vùng 2 ").append(fmtVnd(z2)).append(" đ/lít");
            }
        }
        if (b.length() == 0) {
            return null;
        }
        String head = "Giá bán lẻ xăng dầu Petrolimex" + (updated.isEmpty() ? "" : " (kỳ điều hành " + updated + ")") + ":";
        return new Doc("Petrolimex", "Giá xăng dầu Petrolimex", "https://www.petrolimex.com.vn/", head + b);
    }

    /** Parses ER-API foreign exchange rate against VND. */
    public static Doc parseExchangeRate(String json, String currency) {
        Object root = MiniJson.parse(json);
        double vnd = num(MiniJson.path(root, "rates", "VND"), 0);
        if (vnd <= 0) {
            return null;
        }
        String cur = (currency == null || currency.isEmpty()) ? "USD" : currency.toUpperCase(Locale.ROOT);
        String rateStr = vnd >= 100 ? fmtVnd(Math.round(vnd)) : fmt2(vnd);
        StringBuilder b = new StringBuilder(200);
        b.append("Tỷ giá ngoại tệ tham khảo thị trường quốc tế:\n- 1 ").append(cur).append(" = ")
                .append(rateStr).append(" đồng (VND)");
        b.append("\n- 100 ").append(cur).append(" = ").append(fmtVnd(Math.round(vnd * 100))).append(" đồng");
        if ("JPY".equals(cur) || "KRW".equals(cur)) {
            b.append("\n- 1.000 ").append(cur).append(" = ").append(fmtVnd(Math.round(vnd * 1000))).append(" đồng");
        }
        return new Doc("ExchangeRate-API", "Tỷ giá " + cur + "/VND", "https://open.er-api.com/", b.toString());
    }

    /** Parses VNDirect daily close history for an index (VNINDEX/VN30/HNX) or a Vietnamese stock ticker. */
    public static Doc parseStock(String json, String symbol, boolean isIndex) {
        Object root = MiniJson.parse(json);
        List<Object> closes = MiniJson.arr(MiniJson.get(root, "c"));
        if (closes == null || closes.isEmpty()) {
            return null;
        }
        double last = num(closes.get(closes.size() - 1), Double.NaN);
        if (Double.isNaN(last)) {
            return null;
        }
        double prev = closes.size() > 1 ? num(closes.get(closes.size() - 2), last) : last;
        double diff = last - prev;
        double pct = prev != 0 ? (diff / prev) * 100.0 : 0.0;
        String sym = symbol == null ? "VNINDEX" : symbol.toUpperCase(Locale.ROOT);
        String sign = diff > 0 ? "+" : "";
        String text;
        if (isIndex) {
            text = "Chỉ số " + sym + ": " + fmt2(last) + " điểm (" + sign + fmt2(diff) + " điểm, "
                    + sign + fmt2(pct) + "% so với phiên trước " + fmt2(prev) + " điểm).";
        } else {
            long lastVnd = Math.round(last * 1000);
            long prevVnd = Math.round(prev * 1000);
            long diffVnd = lastVnd - prevVnd;
            text = "Cổ phiếu " + sym + ": giá gần nhất " + fmtVnd(lastVnd) + " đ/cổ phiếu ("
                    + (diffVnd > 0 ? "+" : "") + fmtVnd(diffVnd) + " đ, " + sign + fmt2(pct)
                    + "% so với phiên trước " + fmtVnd(prevVnd) + " đ).";
        }
        return new Doc("VNDirect", (isIndex ? "Chỉ số " : "Cổ phiếu ") + sym, "https://dstock.vndirect.com.vn/", text);
    }

    /** Parses Binance 24h crypto ticker JSON. */
    public static Doc parseCrypto(String json, String symbol) {
        Object root = MiniJson.parse(json);
        String lp = MiniJson.str(MiniJson.get(root, "lastPrice"));
        if (lp == null) {
            return null;
        }
        double last = parseDouble(lp, Double.NaN);
        if (Double.isNaN(last)) {
            return null;
        }
        double pct = parseDouble(MiniJson.str(MiniJson.get(root, "priceChangePercent")), 0);
        double high = parseDouble(MiniJson.str(MiniJson.get(root, "highPrice")), 0);
        double low = parseDouble(MiniJson.str(MiniJson.get(root, "lowPrice")), 0);
        String sym = symbol == null ? "BTC" : symbol.toUpperCase(Locale.ROOT);
        String sign = pct > 0 ? "+" : "";
        StringBuilder b = new StringBuilder(220);
        b.append("Giá tiền mã hoá ").append(sym).append(" trực tuyến: ").append(fmt2(last))
                .append(" USDT (biến động 24h: ").append(sign).append(fmt2(pct)).append("%");
        if (high > 0 && low > 0) {
            b.append(", cao nhất 24h: ").append(fmt2(high)).append(" USD, thấp nhất 24h: ").append(fmt2(low)).append(" USD");
        }
        b.append(").");
        return new Doc("Binance", "Giá " + sym + "/USDT", "https://www.binance.com/vi/trade/" + sym + "_USDT", b.toString());
    }

    private static double num(Object o, double def) {
        return o instanceof Number ? ((Number) o).doubleValue() : def;
    }

    private static double parseDouble(String s, double def) {
        if (s == null) {
            return def;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    static String fmtVnd(long v) {
        boolean neg = v < 0;
        String s = Long.toString(Math.abs(v));
        StringBuilder b = new StringBuilder(s.length() + 6);
        int rem = s.length() % 3;
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (i - rem) % 3 == 0) {
                b.append('.');
            }
            b.append(s.charAt(i));
        }
        return neg ? "-" + b : b.toString();
    }

    private static String fmt1(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String fmt2(double v) {
        long whole = (long) Math.abs(v);
        int frac = (int) Math.round((Math.abs(v) - whole) * 100);
        if (frac == 100) {
            whole++;
            frac = 0;
        }
        return (v < 0 ? "-" : "") + fmtVnd(whole) + "," + (frac < 10 ? "0" + frac : Integer.toString(frac));
    }

    // ------------------------------------------------------------------ RSS & HTML parsing (pure)

    private static final Pattern ITEM = Pattern.compile("<(item|entry)\\b[^>]*>(.*?)</\\1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    /** RSS/Atom items as documents (title, link, short description, time), at most {@code max}. */
    public static List<Doc> parseFeed(String xml, String sourceName, int max) {
        List<Doc> out = new ArrayList<Doc>();
        if (xml == null) {
            return out;
        }
        Matcher m = ITEM.matcher(xml);
        while (m.find() && out.size() < max) {
            String body = m.group(2);
            String title = clean(tag(body, "title"));
            if (title.isEmpty()) {
                continue;
            }
            String link = tag(body, "link");
            if (link.isEmpty()) {
                Matcher href = Pattern.compile("<link[^>]+href=\"([^\"]+)\"").matcher(body);
                if (href.find()) {
                    link = href.group(1);
                }
            }
            link = unescape(stripCdata(link)).trim();
            String desc = clean(tag(body, "description"));
            if (desc.isEmpty()) {
                desc = clean(tag(body, "summary"));
            }
            if (desc.length() > 360) {
                desc = desc.substring(0, 357).trim() + "…";
            }
            String when = clean(tag(body, "pubDate"));
            if (when.isEmpty()) {
                when = clean(tag(body, "updated"));
            }
            String src = sourceName;
            String gnSource = clean(tag(body, "source"));
            if (!gnSource.isEmpty()) {
                src = gnSource;
                if (title.endsWith(" - " + gnSource)) {
                    title = title.substring(0, title.length() - gnSource.length() - 3).trim();
                }
            }
            if (desc.equals(title) || desc.startsWith(title)) {
                desc = "";
            }
            StringBuilder t = new StringBuilder();
            if (!desc.isEmpty()) {
                t.append(desc);
            }
            if (!when.isEmpty()) {
                t.append(t.length() > 0 ? " " : "").append("(").append(shortTime(when)).append(")");
            }
            out.add(new Doc(src, title, link, t.toString()));
        }
        return out;
    }

    static String shortTime(String s) {
        Matcher m = Pattern.compile("(\\d{1,2} \\w{3})(?: \\d{2,4})? (\\d{2}:\\d{2})").matcher(s);
        if (m.find()) {
            return m.group(1) + " " + m.group(2);
        }
        return s.length() > 25 ? s.substring(0, 25) : s;
    }

    private static String tag(String body, String name) {
        Matcher m = Pattern.compile("<" + name + "\\b[^>]*>(.*?)</" + name + ">", Pattern.DOTALL | Pattern.CASE_INSENSITIVE)
                .matcher(body);
        return m.find() ? m.group(1) : "";
    }

    private static String stripCdata(String s) {
        return s.replace("<![CDATA[", "").replace("]]>", "");
    }

    static String clean(String s) {
        String t = stripCdata(s);
        t = unescape(t);
        t = t.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ");
        t = t.replaceAll("<[^>]+>", " ");
        t = unescape(t);
        return t.replaceAll("\\s+", " ").trim();
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        StringBuilder b = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '&') {
                int semi = s.indexOf(';', i);
                if (semi > i && semi - i <= 10) {
                    String ent = s.substring(i + 1, semi);
                    String rep = null;
                    if (ent.startsWith("#x") || ent.startsWith("#X")) {
                        try {
                            rep = new String(Character.toChars(Integer.parseInt(ent.substring(2), 16)));
                        } catch (IllegalArgumentException e) {
                            rep = null;
                        }
                    } else if (ent.startsWith("#")) {
                        try {
                            rep = new String(Character.toChars(Integer.parseInt(ent.substring(1))));
                        } catch (IllegalArgumentException e) {
                            rep = null;
                        }
                    } else if (ent.equals("amp")) {
                        rep = "&";
                    } else if (ent.equals("lt")) {
                        rep = "<";
                    } else if (ent.equals("gt")) {
                        rep = ">";
                    } else if (ent.equals("quot")) {
                        rep = "\"";
                    } else if (ent.equals("apos")) {
                        rep = "'";
                    } else if (ent.equals("nbsp")) {
                        rep = " ";
                    } else if (ent.equals("ndash")) {
                        rep = "–";
                    } else if (ent.equals("mdash")) {
                        rep = "—";
                    } else if (ent.equals("hellip")) {
                        rep = "…";
                    } else if (ent.equals("rsquo") || ent.equals("lsquo")) {
                        rep = "'";
                    } else if (ent.equals("rdquo") || ent.equals("ldquo")) {
                        rep = "\"";
                    } else {
                        rep = accented(ent);
                    }
                    if (rep != null) {
                        b.append(rep);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            b.append(c);
            i++;
        }
        return b.toString();
    }

    private static final String[][] MARKS = {{"grave", "\u0300"}, {"acute", "\u0301"}, {"circ", "\u0302"},
            {"tilde", "\u0303"}, {"uml", "\u0308"}, {"cedil", "\u0327"}, {"ring", "\u030A"}};

    static String accented(String ent) {
        if (ent.length() < 4) {
            return null;
        }
        char base = ent.charAt(0);
        if (!Character.isLetter(base) || base > 'z') {
            return null;
        }
        String rest = ent.substring(1);
        for (String[] m : MARKS) {
            if (rest.equals(m[0])) {
                return java.text.Normalizer.normalize(base + m[1], java.text.Normalizer.Form.NFC);
            }
        }
        return null;
    }

    /** Readable text of an HTML page: title + headings, paragraphs and list items of the main content. */
    public static Doc htmlToDoc(String html, String url, String sourceName) {
        if (html == null) {
            return null;
        }
        String title = clean(tag(html, "title"));
        Matcher og = Pattern.compile("<meta[^>]+property=\"og:title\"[^>]+content=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE)
                .matcher(html);
        if (og.find() && !og.group(1).trim().isEmpty()) {
            title = clean(og.group(1));
        }
        String body = html.replaceAll("(?is)<(script|style|noscript|svg|template|iframe|form|button|select)\\b[^>]*>.*?</\\1>", " ");
        body = body.replaceAll("(?is)<!--.*?-->", " ");
        String main = body;
        Matcher art = Pattern.compile("(?is)<article\\b[^>]*>(.*)</article>").matcher(body);
        if (art.find() && art.group(1).length() > 1500) {
            main = art.group(1);
        } else {
            Matcher mm = Pattern.compile("(?is)<main\\b[^>]*>(.*)</main>").matcher(body);
            if (mm.find() && mm.group(1).length() > 1500) {
                main = mm.group(1);
            } else {
                main = main.replaceAll("(?is)<(header|footer|nav|aside)\\b[^>]*>.*?</\\1>", " ");
            }
        }
        StringBuilder out = new StringBuilder();
        Matcher blocks = Pattern.compile("(?is)<(h1|h2|h3|p|li|blockquote|td)\\b[^>]*>(.*?)</\\1>").matcher(main);
        while (blocks.find() && out.length() < MAX_DOC_CHARS) {
            String t = clean(blocks.group(2));
            if (t.length() < 2) {
                continue;
            }
            String tagName = blocks.group(1).toLowerCase(Locale.ROOT);
            if (tagName.startsWith("h")) {
                out.append("\n## ").append(t).append('\n');
            } else if (tagName.equals("li")) {
                if (t.length() < 12) {
                    continue;
                }
                out.append("- ").append(t).append('\n');
            } else {
                out.append(t).append('\n');
            }
        }
        String text = out.toString().trim();
        if (text.length() < 300) {
            text = clean(main);
        }
        if (text.length() > MAX_DOC_CHARS) {
            text = text.substring(0, MAX_DOC_CHARS) + "…";
        }
        if (text.isEmpty()) {
            return null;
        }
        return new Doc(sourceName, title.isEmpty() ? sourceName : title, url, text);
    }

    // ------------------------------------------------------------------ prompt augmentation (pure)

    /** Grounded prompt sent to Gemini: numbered verified documents + user question + strict synthesis rules. */
    public static String augment(String prompt, int kind, String topic, List<Doc> docs, boolean voice, long nowMs) {
        StringBuilder b = new StringBuilder(MAX_CONTEXT_CHARS + 1600);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.ROOT);
        f.setTimeZone(VeloAssistant.VN_TIME);
        String label = kind == NEWS ? " tin" : kind == LIVE ? " nguồn dữ liệu trực tuyến" : " nguồn web";
        b.append("[DỮ LIỆU TRA CỨU THỰC TẾ — Velo vừa đọc ").append(docs.size()).append(label)
                .append(" lúc ").append(f.format(new java.util.Date(nowMs))).append("]\n\n");
        int n = 0;
        for (Doc d : docs) {
            n++;
            String block = "[" + n + "] " + d.source + " — " + d.title + "\n" + (d.text.isEmpty() ? "" : d.text + "\n");
            if (b.length() + block.length() > MAX_CONTEXT_CHARS) {
                int room = MAX_CONTEXT_CHARS - b.length() - 40;
                if (room > 400) {
                    b.append(block, 0, room).append("…\n");
                }
                break;
            }
            b.append(block).append('\n');
        }
        b.append("---\nCâu hỏi của người dùng: ").append(prompt).append("\n\n");
        if (kind == NEWS) {
            b.append("Hãy tổng hợp các tin trên").append(topic != null ? " (chủ đề: " + topic + ")" : "")
                    .append(": gộp tin trùng nhau, xếp theo mức quan trọng, nêu rõ số liệu/diễn biến chính của từng tin");
            if (!voice) {
                b.append(" và ghi nguồn bằng số trong ngoặc vuông như [1], [3]. Nhóm theo chủ đề nếu có nhiều mảng");
            } else {
                b.append(". Đây là bản tin đọc thành tiếng: chọn 4 đến 6 tin đáng chú ý nhất, câu ngắn, không đọc số nguồn");
            }
            b.append(". Chỉ dùng thông tin trong các tin trên, không bịa thêm.");
        } else if (kind == LIVE || kind == SEARCH) {
            b.append("YÊU CẦU TRẢ LỜI THÔNG MINH & CHUẨN XÁC:\n")
                    .append("- Trả lời thẳng đúng điều chủ nhân hỏi ngay ở câu đầu tiên bằng ĐÚNG con số/thông tin trong dữ liệu trên.\n")
                    .append("- Đưa đầy đủ thông tin hữu ích liên quan từ dữ liệu (chênh lệch mua/bán, biến động tăng/giảm, xu hướng dự báo, ")
                    .append("so sánh các lựa chọn hoặc 1 lời khuyên/lưu ý thực tế giúp dễ quyết định). Không dùng thẻ [[velo:search|…]] nữa");
            if (!voice) {
                b.append("; dẫn nguồn bằng [1], [2] khi trích số liệu hoặc nhận định");
            }
            b.append(".\n- Tuyệt đối không bịa thêm số liệu ngoài dữ liệu trên; nếu chi tiết được hỏi không xuất hiện trong dữ liệu, ")
                    .append("phải nói rõ là chưa tìm thấy thông tin chính xác về chi tiết này.");
        } else {
            b.append("Trả lời chính xác dựa trên nội dung các trang trên");
            if (!voice) {
                b.append(", ghi nguồn bằng [số] khi dẫn ý");
            }
            b.append(". Nếu trang không có thông tin cần thiết, nói rõ điều đó và không đoán thêm.");
        }
        b.append("\n- GIỌNG ĐIỆU NHÂN VẬT: Bắt buộc giữ nguyên 100% cách xưng hô, thái độ và khẩu khí của CHẾ ĐỘ NHÂN CÁCH ")
                .append("đang bật trong systemInstruction khi trình bày các số liệu/thông tin trên (tuyệt đối không quay về giọng trung tính khô khan, và tuyệt đối không làm sai lệch con số).");
        return b.toString();
    }

    // ------------------------------------------------------------------ network fetching

    /** Reads every source of {@code plan} (live APIs, DuckDuckGo + deep article pages, or RSS feeds) in parallel. */
    public static List<Doc> read(Plan plan, final AtomicBoolean cancel) {
        if (plan == null) {
            return new ArrayList<Doc>();
        }
        if (plan.kind == LIVE) {
            List<Doc> live = readLive(plan, cancel);
            // the feed is down: today's articles are still a source
            return live.isEmpty() ? searchWeb(plan.label() + " hôm nay", null, cancel) : live;
        }
        if (plan.kind == SEARCH) {
            return searchWeb(plan.topic, plan.secondaryQuery, cancel);
        }
        List<Doc> out = readSources(plan, cancel);
        if (out.isEmpty() && plan.kind == NEWS && plan.topic != null) {
            // Google News RSS rate-limited or unreachable -> fall back to DuckDuckGo VN news search
            return searchWeb(plan.topic + " tin mới nhất", null, cancel);
        }
        return out;
    }

    private static List<Doc> readLive(final Plan plan, final AtomicBoolean cancel) {
        final List<Doc> out = new ArrayList<Doc>();
        final Doc[] primary = new Doc[1];
        final List<Doc> contextDocs = new ArrayList<Doc>();
        final boolean wantContext = plan.secondaryQuery != null && !plan.secondaryQuery.isEmpty();
        final CountDownLatch latch = new CountDownLatch(wantContext ? 2 : 1);

        Thread t1 = VeloExecutors.newThread("VeloLiveFeed", new Runnable() {
            @Override
            public void run() {
                try {
                    if (cancel == null || !cancel.get()) {
                        primary[0] = fetchLiveDoc(plan);
                    }
                } catch (IOException | RuntimeException e) {
                    VeloLog.w("VeloAssistantWeb", "live " + plan.liveKind, e);
                } finally {
                    latch.countDown();
                }
            }
        });
        t1.setDaemon(true);
        t1.start();

        if (wantContext) {
            Thread t2 = VeloExecutors.newThread("VeloLiveCtx", new Runnable() {
                @Override
                public void run() {
                    try {
                        if (cancel == null || !cancel.get()) {
                            String html = fetch("https://html.duckduckgo.com/html/?kl=vn-vi&q=" + enc(plan.secondaryQuery));
                            synchronized (contextDocs) {
                                contextDocs.addAll(parseDuckDuckGo(html, 3));
                            }
                        }
                    } catch (IOException | RuntimeException e) {
                        VeloLog.i("VeloAssistantWeb", "live context: " + e.getMessage());
                    } finally {
                        latch.countDown();
                    }
                }
            });
            t2.setDaemon(true);
            t2.start();
        }

        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (primary[0] != null) {
            out.add(primary[0]);
        }
        synchronized (contextDocs) {
            out.addAll(contextDocs);
        }
        return out;
    }

    private static Doc fetchLiveDoc(Plan plan) throws IOException {
        switch (plan.liveKind) {
            case LIVE_WEATHER: {
                String city = plan.topic != null && !plan.topic.isEmpty() ? plan.topic : DEFAULT_CITY;
                String geo = plan.place != null
                        ? "{\"results\":[{\"name\":" + MiniJson.quote(city) + ",\"latitude\":" + plan.place.lat
                        + ",\"longitude\":" + plan.place.lon + "}]}"
                        : fetch("https://geocoding-api.open-meteo.com/v1/search?count=1&language=vi&name=" + enc(city));
                Object g = MiniJson.parse(geo);
                double lat = num(MiniJson.path(g, "results", 0, "latitude"), Double.NaN);
                double lon = num(MiniJson.path(g, "results", 0, "longitude"), Double.NaN);
                if (Double.isNaN(lat) || Double.isNaN(lon)) {
                    return null;
                }
                String fc = fetch("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                        + "&timezone=auto&forecast_days=3&current=temperature_2m,apparent_temperature,"
                        + "relative_humidity_2m,weather_code,wind_speed_10m&daily=temperature_2m_max,"
                        + "temperature_2m_min,precipitation_probability_max,weather_code,sunrise,sunset");
                return parseWeather(geo, fc);
            }
            case LIVE_GOLD:
            case LIVE_GOLD_ALL:
                return parseGold(fetch("https://giavang.now/api/prices"));
            case LIVE_FUEL: {
                String b64 = base64(PETROLIMEX_QUERY.getBytes(StandardCharsets.UTF_8));
                return parseFuel(fetch("https://portals.petrolimex.com.vn/~apis/portals/cms.item/search?x-request=" + enc(b64)));
            }
            case LIVE_FX: {
                String cur = plan.topic != null ? plan.topic : "USD";
                return parseExchangeRate(fetch("https://open.er-api.com/v6/latest/" + enc(cur)), cur);
            }
            case LIVE_INDEX:
            case LIVE_STOCK: {
                String sym = plan.topic != null ? plan.topic : "VNINDEX";
                long nowSec = System.currentTimeMillis() / 1000L;
                String body = fetch("https://dchart-api.vndirect.com.vn/dchart/history?resolution=D&symbol="
                        + enc(sym) + "&from=" + (nowSec - 1209600L) + "&to=" + nowSec);
                return parseStock(body, sym, plan.liveKind == LIVE_INDEX);
            }
            case LIVE_CRYPTO: {
                String sym = plan.topic != null ? plan.topic : "BTC";
                return parseCrypto(fetch("https://api.binance.com/api/v3/ticker/24hr?symbol=" + enc(sym + "USDT")), sym);
            }
            default:
                return null;
        }
    }

    /**
     * Searches DuckDuckGo Vietnam + optional Wikipedia summary in parallel, then fetches & extracts the readable
     * body text of the top 3 non-video organic web pages so Gemini answers with deep, verified facts.
     */
    static List<Doc> searchWeb(final String query, final String wikiQuery, final AtomicBoolean cancel) {
        final List<Doc> out = new ArrayList<Doc>();
        if (query == null || query.trim().isEmpty()) {
            return out;
        }
        final List<Doc> ddgResults = new ArrayList<Doc>();
        final Doc[] wikiDoc = new Doc[1];
        final String wq = (wikiQuery != null && !wikiQuery.isEmpty()) ? wikiQuery : query;
        final CountDownLatch step1 = new CountDownLatch(2);

        Thread tSearch = VeloExecutors.newThread("VeloWebSearch", new Runnable() {
            @Override
            public void run() {
                try {
                    if (cancel == null || !cancel.get()) {
                        String html = fetch("https://html.duckduckgo.com/html/?kl=vn-vi&q=" + enc(query));
                        List<Doc> parsed = parseDuckDuckGo(html, 6);
                        synchronized (ddgResults) {
                            ddgResults.addAll(parsed);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    VeloLog.w("VeloAssistantWeb", "ddg search", e);
                } finally {
                    step1.countDown();
                }
            }
        });
        tSearch.setDaemon(true);
        tSearch.start();

        Thread tWiki = VeloExecutors.newThread("VeloWikiSearch", new Runnable() {
            @Override
            public void run() {
                try {
                    if (cancel == null || !cancel.get()) {
                        String sj = fetchWithUa("https://vi.wikipedia.org/w/api.php?action=query&list=search"
                                + "&format=json&srlimit=1&srsearch=" + enc(wq), WIKI_UA);
                        String title = MiniJson.str(MiniJson.path(MiniJson.parse(sj), "query", "search", 0, "title"));
                        if (title != null && !title.isEmpty()) {
                            String sum = fetchWithUa("https://vi.wikipedia.org/api/rest_v1/page/summary/"
                                    + enc(title.replace(' ', '_')), WIKI_UA);
                            wikiDoc[0] = parseWikipedia(sj, sum);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    VeloLog.i("VeloAssistantWeb", "wiki lookup: " + e.getMessage());
                } finally {
                    step1.countDown();
                }
            }
        });
        tWiki.setDaemon(true);
        tWiki.start();

        try {
            step1.await(4, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (cancel != null && cancel.get()) {
            return out;
        }

        List<Doc> hits;
        synchronized (ddgResults) {
            hits = new ArrayList<Doc>(ddgResults);
        }
        // Deep-read up to 3 top non-video organic pages in parallel
        List<Integer> deepTargets = new ArrayList<Integer>();
        for (int i = 0; i < hits.size() && deepTargets.size() < 3; i++) {
            String u = hits.get(i).url.toLowerCase(Locale.ROOT);
            if (!u.contains("youtube.com") && !u.contains("tiktok.com") && !u.contains("facebook.com")
                    && !u.endsWith(".pdf")) {
                deepTargets.add(i);
            }
        }
        if (!deepTargets.isEmpty()) {
            final Doc[] enriched = new Doc[hits.size()];
            final CountDownLatch step2 = new CountDownLatch(deepTargets.size());
            for (final int idx : deepTargets) {
                final Doc base = hits.get(idx);
                Thread tp = VeloExecutors.newThread("VeloDeepRead", new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (cancel == null || !cancel.get()) {
                                Doc full = htmlToDoc(fetch(base.url), base.url, base.source);
                                if (full != null && !full.text.isEmpty()) {
                                    String body = full.text.length() > MAX_SEARCH_PAGE_CHARS
                                            ? full.text.substring(0, MAX_SEARCH_PAGE_CHARS) + "…" : full.text;
                                    String merged = (base.text.isEmpty() ? "" : "Tóm tắt kết quả: " + base.text + "\n")
                                            + "Nội dung chi tiết: " + body;
                                    enriched[idx] = new Doc(base.source,
                                            !full.title.isEmpty() ? full.title : base.title, base.url, merged);
                                }
                            }
                        } catch (IOException | RuntimeException e) {
                            VeloLog.i("VeloAssistantWeb", "deep read " + base.source + ": " + e.getMessage());
                        } finally {
                            step2.countDown();
                        }
                    }
                });
                tp.setDaemon(true);
                tp.start();
            }
            try {
                step2.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (cancel != null && cancel.get()) {
                return out;
            }
            for (int i = 0; i < hits.size(); i++) {
                if (enriched[i] != null) {
                    hits.set(i, enriched[i]);
                }
            }
        }

        if (wikiQuery != null && wikiDoc[0] != null) {
            out.add(wikiDoc[0]);
        }
        out.addAll(hits);
        if (wikiQuery == null && wikiDoc[0] != null && out.size() < 7) {
            boolean hasWiki = false;
            for (Doc d : out) {
                if (d.url.contains("wikipedia.org")) {
                    hasWiki = true;
                    break;
                }
            }
            if (!hasWiki) {
                out.add(wikiDoc[0]);
            }
        }
        return out;
    }

    private static List<Doc> readSources(Plan plan, final AtomicBoolean cancel) {
        final List<Doc> out = new ArrayList<Doc>();
        if (plan.sources.isEmpty()) {
            return out;
        }
        final int n = plan.sources.size();
        @SuppressWarnings("unchecked")
        final List<Doc>[] results = new List[n];
        final CountDownLatch done = new CountDownLatch(n);
        final int per = plan.perFeed;
        final boolean feeds = plan.kind == NEWS;
        for (int i = 0; i < n; i++) {
            final int idx = i;
            final Source s = plan.sources.get(i);
            Thread t = VeloExecutors.newThread("VeloWebRead", new Runnable() {
                @Override
                public void run() {
                    try {
                        if (cancel != null && cancel.get()) {
                            return;
                        }
                        String body = fetch(s.url);
                        if (feeds) {
                            results[idx] = parseFeed(body, s.name, per);
                        } else {
                            Doc d = htmlToDoc(body, s.url, s.name);
                            List<Doc> one = new ArrayList<Doc>();
                            if (d != null) {
                                one.add(d);
                            }
                            results[idx] = one;
                        }
                    } catch (IOException | RuntimeException e) {
                        VeloLog.w("VeloAssistantWeb", "read " + s.name, e);
                    } finally {
                        done.countDown();
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }
        try {
            done.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int round = 0;
        boolean any = true;
        while (any) {
            any = false;
            for (int i = 0; i < n; i++) {
                List<Doc> r = results[i];
                if (r != null && round < r.size()) {
                    out.add(r.get(round));
                    any = true;
                }
            }
            round++;
        }
        return out;
    }

    static String fetch(String url) throws IOException {
        return fetchWithUa(url, UA);
    }

    static String fetchWithUa(String url, String userAgent) throws IOException {
        HttpURLConnection c = null;
        String u = url;
        for (int hop = 0; hop < 4; hop++) {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(3500);
            c.setReadTimeout(4500);
            c.setRequestProperty("User-Agent", userAgent);
            c.setRequestProperty("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6");
            c.setRequestProperty("Accept", "application/json,text/html,application/xhtml+xml,application/rss+xml,application/xml;q=0.9,*/*;q=0.8");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) {
                    throw new IOException("redirect without location");
                }
                u = new URL(new URL(u), loc).toString();
                if (!u.startsWith("https://") && !u.startsWith("http://")) {
                    throw new IOException("bad redirect");
                }
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new IOException("HTTP " + code);
            }
            break;
        }
        if (c == null) {
            throw new IOException("no connection");
        }
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16 * 1024];
            int r;
            while ((r = in.read(buf)) > 0 && bo.size() < MAX_BYTES) {
                bo.write(buf, 0, r);
            }
            String cs = charsetOf(c.getContentType());
            return new String(bo.toByteArray(), Charset.forName(cs));
        } finally {
            c.disconnect();
        }
    }

    static String charsetOf(String contentType) {
        if (contentType != null) {
            Matcher m = Pattern.compile("charset=([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(contentType);
            if (m.find()) {
                try {
                    if (Charset.isSupported(m.group(1))) {
                        return m.group(1);
                    }
                } catch (IllegalArgumentException e) {
                    return "UTF-8";
                }
            }
        }
        return "UTF-8";
    }
}

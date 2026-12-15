package com.velo.browser;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.2.3: things the Velo assistant does on the phone without asking Gemini (fast, works with no key and no
 * quota): open a website or an app, search the web, play something on YouTube, set an alarm or a timer,
 * switch the flashlight, stop the conversation.
 *
 * <p>Pure Java (tested). Matching runs on an accent-free copy of the utterance that keeps every character at
 * the same index, so the target is cut from the original text with its accents.
 */
public final class VeloAssistantCommands {

    public static final int NONE = 0;
    public static final int OPEN = 1;
    public static final int SEARCH = 2;
    public static final int YOUTUBE = 3;
    public static final int ALARM = 4;
    public static final int TIMER = 5;
    public static final int TORCH = 6;
    public static final int STOP = 7;
    public static final int BYE = 8;
    /** 1.2.3 test2: phone call (arg: contact name, or {@link Command#number}). */
    public static final int CALL = 9;
    /** Text message: arg contact / number, {@link Command#extra} the message body. */
    public static final int SMS = 10;
    /** Directions in the maps app to {@code arg}. */
    public static final int NAVIGATE = 11;
    /** A settings screen: {@link Command#extra} = wifi, bluetooth, data, sound, display, battery, location, ... */
    public static final int SETTINGS = 12;
    /** Volume: hour = +1 up, -1 down, 0 mute, 2 unmute, 3 max. */
    public static final int VOLUME = 13;
    /** Camera: hour 0 photo, 1 video, 2 selfie. */
    public static final int CAMERA = 14;
    /** Browser: open a new tab. */
    public static final int NEW_TAB = 15;
    /** Browser: read the open page aloud. */
    public static final int READ_PAGE = 16;

    /** A recognised command. */
    public static final class Command {
        public final int type;
        /** OPEN: site/app name as spoken; SEARCH/YOUTUBE: the query. */
        public final String arg;
        /** OPEN: a known or typed web address (null: look for an installed app with that name). */
        public final String url;
        /** ALARM: hour 0-23 / minute; TIMER: seconds in {@link #hour}; TORCH: 1 on, 0 off. */
        public final int hour;
        public final int minute;
        /** SMS body, settings key, or the system app category for OPEN. */
        public final String extra;
        /** CALL/SMS: digits when a phone number was said. */
        public final String number;
        /** OPEN: the user asked for the website ("trang", "web", an address), never the app. */
        public final boolean web;

        Command(int type, String arg, String url, int hour, int minute) {
            this(type, arg, url, hour, minute, null, null, false);
        }

        Command(int type, String arg, String url, int hour, int minute, String extra, String number, boolean web) {
            this.type = type;
            this.arg = arg;
            this.url = url;
            this.hour = hour;
            this.minute = minute;
            this.extra = extra;
            this.number = number;
            this.web = web;
        }

        public int seconds() {
            return hour;
        }

        @Override
        public String toString() {
            return type + "|" + arg + "|" + url + "|" + hour + ":" + minute + "|" + extra + "|" + number + "|" + web;
        }
    }

    private VeloAssistantCommands() {
    }

    /** Known sites: spoken name (accent-free, lower case) → address. Longest names first where they overlap. */
    static final String[][] SITES = {
            {"youtube music", "https://music.youtube.com/"},
            {"youtube", "https://m.youtube.com/"},
            {"you tube", "https://m.youtube.com/"},
            {"facebook", "https://m.facebook.com/"},
            {"phay buc", "https://m.facebook.com/"},
            {"messenger", "https://www.messenger.com/"},
            {"instagram", "https://www.instagram.com/"},
            {"tiktok", "https://www.tiktok.com/"},
            {"tik tok", "https://www.tiktok.com/"},
            {"zalo", "https://chat.zalo.me/"},
            {"shopee", "https://shopee.vn/"},
            {"lazada", "https://www.lazada.vn/"},
            {"tiki", "https://tiki.vn/"},
            {"google maps", "https://www.google.com/maps"},
            {"ban do", "https://www.google.com/maps"},
            {"gmail", "https://mail.google.com/"},
            {"google dich", "https://translate.google.com/"},
            {"google translate", "https://translate.google.com/"},
            {"google", "https://www.google.com/"},
            {"gemini", "https://gemini.google.com/app"},
            {"chatgpt", "https://chatgpt.com/"},
            {"chat gpt", "https://chatgpt.com/"},
            {"claude", "https://claude.ai/"},
            {"twitter", "https://x.com/"},
            {"netflix", "https://www.netflix.com/"},
            {"spotify", "https://open.spotify.com/"},
            {"wikipedia", "https://vi.wikipedia.org/"},
            {"vnexpress", "https://vnexpress.net/"},
            {"vn express", "https://vnexpress.net/"},
            {"dan tri", "https://dantri.com.vn/"},
            {"tuoi tre", "https://tuoitre.vn/"},
            {"thanh nien", "https://thanhnien.vn/"},
            {"zing mp3", "https://zingmp3.vn/"},
            {"github", "https://github.com/"},
            {"reddit", "https://www.reddit.com/"},
    };

    /** Spoken app name (accent-free) → package names to try, in order. */
    static final String[][] APPS = {
            {"youtube music", "com.google.android.apps.youtube.music"},
            {"youtube", "com.google.android.youtube"},
            {"you tube", "com.google.android.youtube"},
            {"facebook", "com.facebook.katana", "com.facebook.lite"},
            {"phay buc", "com.facebook.katana", "com.facebook.lite"},
            {"messenger", "com.facebook.orca", "com.facebook.mlite"},
            {"instagram", "com.instagram.android"},
            {"tiktok", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically"},
            {"tik tok", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically"},
            {"zalo", "com.zing.zalo"},
            {"shopee", "com.shopee.vn"},
            {"lazada", "com.lazada.android"},
            {"tiki", "vn.tiki.app.tikiandroid"},
            {"google maps", "com.google.android.apps.maps"},
            {"gmail", "com.google.android.gm"},
            {"google dich", "com.google.android.apps.translate"},
            {"google translate", "com.google.android.apps.translate"},
            {"gemini", "com.google.android.apps.bard"},
            {"chatgpt", "com.openai.chatgpt"},
            {"chat gpt", "com.openai.chatgpt"},
            {"claude", "com.anthropic.claude"},
            {"twitter", "com.twitter.android"},
            {"netflix", "com.netflix.mediaclient"},
            {"spotify", "com.spotify.music"},
            {"zing mp3", "com.zing.mp3"},
            {"telegram", "org.telegram.messenger"},
            {"grab", "com.grabtaxi.passenger"},
            {"momo", "com.mservice.momotransfer"},
            {"vi momo", "com.mservice.momotransfer"},
            {"cho play", "com.android.vending"},
            {"play store", "com.android.vending"},
            {"cua hang play", "com.android.vending"},
            {"vnexpress", "fr.playsoft.vnexpress"},
            {"google drive", "com.google.android.apps.docs"},
            {"google photos", "com.google.android.apps.photos"},
            {"google anh", "com.google.android.apps.photos"},
    };

    /** Spoken name → a system app category (resolved on the phone: the user's default app for it). */
    static final String[][] SYSTEM_APPS = {
            {"dien thoai", "dialer"}, {"cuoc goi", "dialer"}, {"ban phim so", "dialer"},
            {"tin nhan", "android.intent.category.APP_MESSAGING"},
            {"danh ba", "android.intent.category.APP_CONTACTS"},
            {"thu vien anh", "android.intent.category.APP_GALLERY"}, {"bo suu tap", "android.intent.category.APP_GALLERY"},
            {"album anh", "android.intent.category.APP_GALLERY"}, {"anh", "android.intent.category.APP_GALLERY"},
            {"lich", "android.intent.category.APP_CALENDAR"},
            {"may tinh", "android.intent.category.APP_CALCULATOR"},
            {"nhac", "android.intent.category.APP_MUSIC"}, {"trinh phat nhac", "android.intent.category.APP_MUSIC"},
            {"email", "android.intent.category.APP_EMAIL"}, {"thu dien tu", "android.intent.category.APP_EMAIL"},
            {"ban do", "android.intent.category.APP_MAPS"},
            {"dong ho", "alarms"}, {"bao thuc", "alarms"},
            {"cai dat", "settings"}, {"thiet lap", "settings"},
    };

    /** Settings words (accent-free) → settings key. */
    static final String[][] SETTINGS_KEYS = {
            {"wifi", "wifi"}, {"wi fi", "wifi"}, {"wai phai", "wifi"}, {"mang wifi", "wifi"},
            {"bluetooth", "bluetooth"}, {"blu tut", "bluetooth"}, {"bluetut", "bluetooth"},
            {"du lieu di dong", "data"}, {"du lieu", "data"}, {"4g", "data"}, {"5g", "data"}, {"3g", "data"},
            {"mang", "data"}, {"internet", "data"},
            {"am thanh", "sound"}, {"chuong", "sound"}, {"nhac chuong", "sound"},
            {"man hinh", "display"}, {"do sang", "display"},
            {"pin", "battery"}, {"tiet kiem pin", "battery"},
            {"vi tri", "location"}, {"gps", "location"}, {"dinh vi", "location"},
            {"nfc", "nfc"}, {"ung dung", "apps"}, {"che do may bay", "airplane"}, {"may bay", "airplane"},
            {"diem phat song", "hotspot"}, {"hotspot", "hotspot"}, {"phat wifi", "hotspot"},
            {"khong lam phien", "dnd"}, {"ngon ngu", "language"}, {"bo nho", "storage"},
            {"tro ly", "assistant"}, {"tro ly mac dinh", "assistant"},
    };

    private static final String[] PREFIXES = {
            "velo oi", "ve lo oi", "hey velo", "hi velo", "ok velo", "okay velo", "velo", "tro ly oi", "lam on",
            "lam on hay", "ban oi", "ban hay", "ban giup minh", "ban giup toi", "giup minh", "giup toi", "hay",
            "cho minh", "cho toi", "minh muon", "toi muon", "please", "vui long"
    };

    private static final Pattern TIME_HM = Pattern.compile("(\\d{1,2})\\s*(?:gio|h|:)\\s*(\\d{1,2})?");
    private static final Pattern DURATION = Pattern.compile("(\\d{1,3})\\s*(giay|s\\b|phut|p\\b|tieng|gio|h\\b)");

    /** Accent-free, lower-case copy with exactly one character per input character (đ → d). */
    static String fold(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 'đ' || c == 'Đ') {
                b.append('d');
                continue;
            }
            if (c < 0x80) {
                b.append(Character.toLowerCase(c));
                continue;
            }
            String d = java.text.Normalizer.normalize(String.valueOf(c), java.text.Normalizer.Form.NFD);
            char base = d.isEmpty() ? c : d.charAt(0);
            b.append(Character.toLowerCase(base < 0x80 || Character.isLetter(base) ? base : c));
        }
        return b.toString();
    }

    /** Recognises a command, or returns null (the text goes to Gemini). */
    public static Command parse(String text) {
        if (text == null) {
            return null;
        }
        String orig = text.trim();
        // drop trailing punctuation the recogniser or keyboard added
        while (!orig.isEmpty() && ".!?\u3002,;:".indexOf(orig.charAt(orig.length() - 1)) >= 0) {
            orig = orig.substring(0, orig.length() - 1).trim();
        }
        if (orig.isEmpty() || orig.length() > 90) {
            return null;
        }
        String f = fold(orig);
        // strip polite openings ("Velo ơi, ...", "làm ơn ...")
        boolean again = true;
        while (again) {
            again = false;
            for (String p : PREFIXES) {
                if (f.startsWith(p) && (f.length() == p.length() || !Character.isLetterOrDigit(f.charAt(p.length())))) {
                    int cut = p.length();
                    while (cut < f.length() && (f.charAt(cut) == ' ' || f.charAt(cut) == ',')) {
                        cut++;
                    }
                    f = f.substring(cut);
                    orig = orig.substring(cut);
                    again = !f.isEmpty();
                    break;
                }
            }
        }
        if (f.isEmpty()) {
            return null;
        }

        // ---- stop / bye
        if (f.matches("(dung lai|dung|thoi|im lang|im di|stop|ngung lai|ngung|huy|thoi khong can nua|khong can nua)( nhe| nha| di)?")) {
            return new Command(STOP, null, null, 0, 0);
        }
        if (f.matches("(cam on( ban| nhe| nha)?[, ]*)?(tam biet|bye|bye bye|goodbye|hen gap lai)( nhe| nha| ban)?")) {
            return new Command(BYE, null, null, 0, 0);
        }

        // ---- flashlight
        if (f.matches("(bat|mo|tat|dong)? ?(den pin|den flash|flash|den)( len| di| giup)?( nhe| nha)?")
                && (f.contains("den") || f.contains("flash"))) {
            boolean off = f.startsWith("tat") || f.startsWith("dong");
            return new Command(TORCH, null, null, off ? 0 : 1, 0);
        }

        // ---- alarm
        if (f.startsWith("dat bao thuc") || f.startsWith("bao thuc") || f.startsWith("dat chuong")
                || f.startsWith("danh thuc") || f.startsWith("goi day")) {
            int[] hm = parseClock(f);
            if (hm != null) {
                return new Command(ALARM, null, null, hm[0], hm[1]);
            }
            return null;
        }

        // ---- timer
        if (f.startsWith("hen gio") || f.startsWith("dem nguoc") || f.startsWith("bam gio")
                || f.startsWith("dat hen gio") || f.startsWith("timer")) {
            int sec = parseDuration(f);
            if (sec > 0) {
                return new Command(TIMER, null, null, sec, 0);
            }
            return null;
        }

        // ---- phone call ("gọi điện cho mẹ", "gọi 0912 345 678", "gọi cho anh Tuấn")
        Matcher call = Pattern.compile("^(goi dien thoai|goi dien|goi dt|goi|quay so|bam so|call|alo)\\s+"
                + "(video\\s+)?(cho|toi|den|ve|so)?\\s*(.+)$").matcher(f);
        if (call.find()) {
            String tf = cleanTarget(call.group(4));
            if (!tf.isEmpty() && !tf.equals("y") && !tf.startsWith("y ") && !tf.startsWith("mon ")
                    && !tf.startsWith("do an") && !tf.startsWith("ten ") && !tf.startsWith("la ") && !tf.equals("la")
                    && (tf.split("\\s+").length <= 6 || phoneNumber(tf) != null)) {
                String num = phoneNumber(tf);
                String name = num != null ? null : cleanTarget(orig.substring(call.start(4)));
                return new Command(CALL, num != null ? num : stripPolite(name), null, 0, 0, null, num, false);
            }
        }

        // ---- chat apps ("mở Telegram và nhắn alo cho nhóm Honor Việt Nam", "nhắn Zalo cho Lan là mình tới"):
        // Velo writes the text, opens the app's share screen and (when allowed) picks the chat and taps Send
        Command chat = parseChat(f, orig);
        if (chat != null) {
            return chat;
        }

        // ---- text message ("nhắn tin cho mẹ là con về muộn")
        Matcher sms = Pattern.compile("^(nhan tin|gui tin nhan|gui tin|soan tin nhan|soan tin|sms|nhan(?= cho ))\\s+(cho|toi|den)?\\s*(.+)$")
                .matcher(f);
        if (sms.find()) {
            String restF = sms.group(3);
            int base = sms.start(3);
            Matcher sep = Pattern.compile("\\s+(la|rang|noi dung|voi noi dung|bao|nhan la|:)\\s+").matcher(restF);
            String whoF;
            String body = null;
            if (sep.find()) {
                whoF = restF.substring(0, sep.start());
                body = orig.substring(base + sep.end()).trim();
            } else {
                whoF = restF;
            }
            int bodyFirst = -1;
            if (body == null && sms.group(2) == null) {
                Matcher cho = Pattern.compile("\\s+(cho|toi|den)\\s+").matcher(restF);
                while (cho.find()) {
                    bodyFirst = cho.start();
                }
                if (bodyFirst > 0) {
                    Matcher ch2 = Pattern.compile("\\s+(cho|toi|den)\\s+").matcher(restF);
                    ch2.find(bodyFirst);
                    String tail = cleanTarget(restF.substring(ch2.end()));
                    if (!tail.isEmpty() && tail.split("\\s+").length <= 4) {
                        body = orig.substring(base, base + bodyFirst).trim();
                        String who = stripPolite(cleanTarget(orig.substring(base + ch2.end())));
                        String num = phoneNumber(tail);
                        return new Command(SMS, num != null ? num : who, null, 0, 0, body, num, false);
                    }
                }
            }
            whoF = cleanTarget(whoF);
            int words = whoF.isEmpty() ? 0 : whoF.split("\\s+").length;
            // "nhắn tin cho mẹ chúc ngủ ngon" (no "là"): too long for a name → Gemini writes it
            if (words > 0 && (body != null ? words <= 5 : words <= 3)) {
                String num = phoneNumber(whoF);
                String who = num != null ? num : stripPolite(cleanTarget(orig.substring(base, base + whoF.length())));
                return new Command(SMS, who, null, 0, 0, body, num, false);
            }
        }

        // ---- directions ("chỉ đường đến hồ Gươm")
        Matcher nav = Pattern.compile("^(chi duong|dan duong|tim duong|duong di|duong|chi duong di)\\s+(den|toi|ve|sang|ra)\\s+(.+)$")
                .matcher(f);
        if (nav.find() && !f.matches(".*\\b(bao xa|bao lau|bao nhieu|the nao|nhu the nao|ra sao|khong|co xa)\\b.*")) {
            String place = cleanTarget(orig.substring(nav.start(3)));
            place = place.replaceAll("(?i)\\s+(bằng|bang|trên|tren)\\s+(bản đồ|ban do|google maps)$", "").trim();
            if (!place.isEmpty()) {
                return new Command(NAVIGATE, place, null, 0, 0);
            }
        }
        Matcher navTo = Pattern.compile("^(chi duong|dan duong|tim duong)\\s+(.+)$").matcher(f);
        if (navTo.find()) {
            String place = cleanTarget(orig.substring(navTo.start(2)));
            if (!place.isEmpty()) {
                return new Command(NAVIGATE, place, null, 0, 0);
            }
        }

        // ---- volume
        if (f.matches("(tang|to|vang)( am luong| tieng| loa)?( len| to len| them)?( mot chut| chut)?( nua)?")
                || f.matches("(cho|bat|van)? ?(am luong|tieng|loa) to (len|hon)( nua)?") || f.equals("to len")
                || f.equals("tang am luong") || f.equals("to len nua")) {
            return new Command(VOLUME, null, null, 1, 0);
        }
        if (f.matches("(giam|nho|ha)( am luong| tieng| loa)?( xuong| nho lai| lai| bot)?( mot chut| chut)?( nua)?")
                || f.matches("(cho|van)? ?(am luong|tieng|loa) nho (lai|xuong|hon)( nua)?") || f.equals("nho lai")) {
            return new Command(VOLUME, null, null, -1, 0);
        }
        if (f.matches("(tat tieng|tat am thanh|im lang may|che do im lang|tat am|mute)( di)?")) {
            return new Command(VOLUME, null, null, 0, 0);
        }
        if (f.matches("(bat tieng|bat am thanh|mo tieng|unmute)( lai| len)?")) {
            return new Command(VOLUME, null, null, 2, 0);
        }
        if (f.matches("(am luong|tieng|loa|vang) (toi da|lon nhat|max|het co)") || f.matches("(tang|mo) (am luong|loa) (toi da|het co|max)")) {
            return new Command(VOLUME, null, null, 3, 0);
        }

        // ---- camera
        if (f.matches("(mo |bat )?(may anh|camera|cam)( len| di)?") || f.matches("(chup|chup mot) (anh|hinh|tam anh|buc anh)( di| nhe)?")) {
            return new Command(CAMERA, null, null, 0, 0);
        }
        if (f.matches("(chup|chup anh|chup hinh) (selfie|tu suong|cam truoc)( di| nhe)?") || f.equals("selfie")) {
            return new Command(CAMERA, null, null, 2, 0);
        }
        if (f.matches("(quay|quay mot) (video|phim|clip)( di| nhe)?")) {
            return new Command(CAMERA, null, null, 1, 0);
        }

        // ---- settings ("mở cài đặt wifi", "bật wifi", "cài đặt bluetooth")
        Matcher set = Pattern.compile("^(mo |vao |bat |tat |chinh |)(cai dat|thiet lap|cau hinh)\\s*(.*)$").matcher(f);
        if (set.find()) {
            String key = settingsKey(cleanTarget(set.group(3)));
            return new Command(SETTINGS, set.group(3).trim(), null, 0, 0, key != null ? key : "settings", null, false);
        }
        Matcher toggle = Pattern.compile("^(bat|tat|mo|dong|ket noi|ngat)\\s+(.+)$").matcher(f);
        if (toggle.find()) {
            String key = settingsKey(cleanTarget(toggle.group(2)), false);
            if (key != null && !key.equals("apps") && !key.equals("language") && !key.equals("storage")
                    && !key.equals("assistant") && !key.equals("display")) {
                boolean on = toggle.group(1).equals("bat") || toggle.group(1).equals("mo") || toggle.group(1).equals("ket noi");
                return new Command(SETTINGS, cleanTarget(orig.substring(toggle.start(2))), null, on ? 1 : 0, 0, key, null,
                        false);
            }
        }

        // ---- browser
        if (f.matches("(mo|them|tao) (mot )?(tab|the) moi( di| nhe)?")) {
            return new Command(NEW_TAB, null, null, 0, 0);
        }
        if (f.matches("(doc|doc to|doc giup|doc cho (minh|toi) nghe|doc to len) (trang|bai|bai bao|bai viet|trang web|noi dung)( nay| dang mo| dang xem| nay len)?( cho (minh|toi) nghe)?( di| nhe)?")) {
            return new Command(READ_PAGE, null, null, 0, 0);
        }

        // ---- play on YouTube ("phát bài ...", "mở nhạc ...", "nghe bài ...")
        Matcher play = Pattern.compile("^(phat|bat|mo|nghe|xem|cho nghe|cho xem)\\s+(bai hat|bai|nhac|video|clip|phim)\\s+(.+)$")
                .matcher(f);
        if (play.find()) {
            String q = cleanTarget(orig.substring(play.start(3)));
            q = q.replaceAll("(?i)\\s+(tren|trên)\\s+(youtube|you tube)$", "");
            if (!q.isEmpty()) {
                return new Command(YOUTUBE, q, null, 0, 0);
            }
        }
        Matcher onYt = Pattern.compile("^(tim|phat|mo|xem|nghe)\\s+(.+?)\\s+tren\\s+(youtube|you tube)$").matcher(f);
        if (onYt.find()) {
            String q = cleanTarget(orig.substring(onYt.start(2), onYt.end(2)));
            if (!q.isEmpty()) {
                return new Command(YOUTUBE, q, null, 0, 0);
            }
        }

        // ---- search
        Matcher search = Pattern.compile("^(tim kiem|tra cuu|tra google|tim tren google|search|google)\\s+(.+)$").matcher(f);
        if (search.find()) {
            String verb = search.group(1);
            String q = cleanTarget(orig.substring(search.start(2)));
            boolean browser = verb.contains("google")
                    || q.matches("(?i).*\\s+(tren|trên)\\s+(google|mang|mạng|web|trinh duyet|trình duyệt)$");
            q = q.replaceAll("(?i)\\s+(tren|trên)\\s+(google|mang|mạng|web|trinh duyet|trình duyệt)$", "");
            if (!q.isEmpty()) {
                return new Command(SEARCH, q, null, 0, 0, null, null, browser);
            }
        }
        Matcher searchOn = Pattern.compile("^tim\\s+(.+?)\\s+tren\\s+(google|mang|web|internet|trinh duyet)$").matcher(f);
        if (searchOn.find()) {
            String q = cleanTarget(orig.substring(searchOn.start(1), searchOn.end(1)));
            if (!q.isEmpty()) {
                return new Command(SEARCH, q, null, 0, 0, null, null, true);
            }
        }

        // ---- open a site or an app
        Matcher open = Pattern.compile("^(mo|vao|truy cap|open|khoi dong|chay)\\s+(ung dung|app|trang web|trang|website|web)?\\s*(.+)$")
                .matcher(f);
        if (open.find()) {
            String kind = open.group(2) != null ? open.group(2) : "";
            boolean web = kind.startsWith("trang") || kind.startsWith("web");
            String targetF = open.group(3).trim();
            String target = cleanTarget(orig.substring(open.start(3)));
            targetF = cleanTarget(targetF);
            if (targetF.endsWith(" tren web") || targetF.endsWith(" ban web")) {
                web = true;
                targetF = targetF.replaceAll(" (tren|ban) web$", "");
                target = target.replaceAll("(?i)\\s+(trên|tren|bản|ban) web$", "");
            }
            if (target.isEmpty() || targetF.split("\\s+").length > 4) {
                return null;
            }
            if (targetF.matches("[a-z0-9-]+(\\.[a-z0-9-]+)+(/\\S*)?")) {
                return new Command(OPEN, target, "https://" + targetF.replace(" ", ""), 0, 0, null, null, true);
            }
            if (targetF.matches("[a-z0-9-]+ cham (com|vn|net|org|io|com vn)")) {
                return new Command(OPEN, target, "https://" + targetF.replace(" cham ", ".").replace(" ", "."), 0, 0,
                        null, null, true);
            }
            String sys = web ? null : systemAppFor(targetF);
            // a known site keeps its address as the fallback when the app is not installed
            return new Command(OPEN, target, siteFor(targetF), 0, 0, sys, null, web);
        }
        return null;
    }

    /** Known site address for an accent-free name, or null. */
    static String siteFor(String folded) {
        String t = folded.trim();
        for (String[] s : SITES) {
            if (t.equals(s[0]) || t.equals(s[0].replace(" ", ""))) {
                return s[1];
            }
        }
        return null;
    }

    /** Package names to try for a spoken app name, or null. */
    public static String[] packagesFor(String name) {
        if (name == null) {
            return null;
        }
        String t = fold(name).trim();
        for (String[] a : APPS) {
            if (t.equals(a[0]) || t.equals(a[0].replace(" ", "")) || t.equals("app " + a[0])
                    || t.equals("ung dung " + a[0])) {
                String[] out = new String[a.length - 1];
                System.arraycopy(a, 1, out, 0, out.length);
                return out;
            }
        }
        return null;
    }

    static String systemAppFor(String folded) {
        String t = folded.trim();
        for (String[] a : SYSTEM_APPS) {
            if (t.equals(a[0]) || t.equals("ung dung " + a[0]) || t.equals("app " + a[0])) {
                return a[1];
            }
        }
        return null;
    }

    static String settingsKey(String folded) {
        return settingsKey(folded, true);
    }

    static String settingsKey(String folded, boolean loose) {
        String t = folded.trim().replaceAll("^(phan |muc |trang )", "");
        if (t.isEmpty()) {
            return null;
        }
        for (String[] k : SETTINGS_KEYS) {
            if (t.equals(k[0])) {
                return k[1];
            }
        }
        for (String[] k : SETTINGS_KEYS) {
            if (loose && k[0].length() >= 3 && (t.startsWith(k[0] + " ") || t.endsWith(" " + k[0]))) {
                return k[1];
            }
        }
        return null;
    }

    /** "0912 345 678", "không chín một hai ...", "+84 912..." → digits (3+), else null. */
    static String phoneNumber(String folded) {
        String t = folded.trim();
        StringBuilder d = new StringBuilder();
        String[] w = t.split("[\\s.\\-]+");
        for (String x : w) {
            if (x.isEmpty()) {
                continue;
            }
            if (x.matches("\\+?\\d+")) {
                d.append(x);
                continue;
            }
            int u = -1;
            for (int i = 0; i < UNITS.length; i++) {
                if (UNITS[i].equals(x)) {
                    u = i;
                }
            }
            if (x.equals("linh") || x.equals("le")) {
                u = 0;
            } else if (x.equals("tu")) {
                u = 4;
            } else if (x.equals("lam") || x.equals("nham")) {
                u = 5;
            }
            if (u < 0) {
                return null;
            }
            d.append(u);
        }
        String s = d.toString();
        if (s.startsWith("+84")) {
            s = "0" + s.substring(3);
        }
        return s.replace("+", "").length() >= 3 && s.length() <= 15 ? s : null;
    }

    private static final String[] POLITE_HEADS = {"anh", "chi", "em", "co", "chu", "bac", "ong", "ba", "thay",
            "di", "cau", "mo", "ban", "a", "e", "c"};

    /** Name as said, without a trailing "nhé/nha/giúp mình". Kinship words stay (the contact may be "Anh Tuấn"). */
    static String stripPolite(String s) {
        return s == null ? null : s.replaceAll("(?i)\\s+(nhé|nhe|nha|nhá|giúp|giup|giùm|gium|ngay|luôn|luon)$", "").trim();
    }

    /**
     * How well a contact's display name matches what was said (0 = not at all, 100 = exact). Tries the spoken name
     * with and without a leading kinship word ("anh Tuấn" also matches "Tuấn").
     */
    public static int nameScore(String spoken, String display) {
        if (spoken == null || display == null) {
            return 0;
        }
        String q = fold(spoken).trim().replaceAll("\\s+", " ");
        String d = fold(display).trim().replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        if (q.isEmpty() || d.isEmpty()) {
            return 0;
        }
        int best = score1(q, d);
        int sp = q.indexOf(' ');
        if (sp > 0) {
            String head = q.substring(0, sp);
            for (String h : POLITE_HEADS) {
                if (h.equals(head)) {
                    best = Math.max(best, score1(q.substring(sp + 1), d) - 5);
                    break;
                }
            }
        }
        return best;
    }

    private static int score1(String q, String d) {
        if (q.equals(d)) {
            return 100;
        }
        if (q.replace(" ", "").equals(d.replace(" ", ""))) {
            return 95;
        }
        String pd = " " + d + " ";
        if (pd.contains(" " + q + " ")) {
            // whole words: "tuan" in "anh tuan cty"; prefer short display names
            return d.startsWith(q + " ") || d.endsWith(" " + q) ? 85 : 75;
        }
        if (q.length() >= 3 && d.startsWith(q)) {
            return 60;
        }
        return 0;
    }

    /** Chat apps Velo can write in: key, label, packages (first installed wins). */
    static final String[][] CHAT_APPS = {
            {"zalo", "Zalo", "com.zing.zalo"},
            {"telegram", "Telegram", "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram",
                    "org.telegram.plus"},
            {"messenger", "Messenger", "com.facebook.orca", "com.facebook.mlite"},
            {"whatsapp", "WhatsApp", "com.whatsapp", "com.whatsapp.w4b"},
            {"viber", "Viber", "com.viber.voip"},
    };

    private static final Pattern CHAT_APP_WORD = Pattern.compile(
            "\\b(zalo|telegram|tele|tele gram|messenger|mess|mes|whatsapp|whats app|viber)\\b");
    private static final Pattern CHAT_VERB = Pattern.compile(
            "\\b(nhan tin|nhan|gui tin nhan|gui tin|gui loi nhan|soan tin nhan|soan tin|chat|inbox|ib)\\b");

    /** "tele" → "telegram"; null when the word is not a chat app. */
    static String chatAppKey(String word) {
        if (word == null) {
            return null;
        }
        String w = fold(word).trim().replace(" ", "");
        if (w.equals("zalo")) {
            return "zalo";
        }
        if (w.equals("telegram") || w.equals("tele")) {
            return "telegram";
        }
        if (w.equals("messenger") || w.equals("mess") || w.equals("mes")) {
            return "messenger";
        }
        if (w.equals("whatsapp")) {
            return "whatsapp";
        }
        if (w.equals("viber")) {
            return "viber";
        }
        return null;
    }

    static String[] chatApp(String key) {
        for (String[] a : CHAT_APPS) {
            if (a[0].equals(key)) {
                return a;
            }
        }
        return null;
    }

    static String chatLabel(String key) {
        String[] a = chatApp(key);
        return a == null ? key : a[1];
    }

    /** Removes [s, e) from both the folded and the original text (they have the same length). */
    private static String[] cut(String f, String o, int s, int e) {
        return new String[]{f.substring(0, s) + " " + f.substring(e), o.substring(0, s) + " " + o.substring(e)};
    }

    /** Collapses runs of spaces in both texts at the same places. */
    private static String[] squeeze(String f, String o) {
        StringBuilder bf = new StringBuilder();
        StringBuilder bo = new StringBuilder();
        for (int i = 0; i < f.length(); i++) {
            char c = f.charAt(i);
            boolean sp = c == ' ' || c == ',';
            if (sp && (bf.length() == 0 || bf.charAt(bf.length() - 1) == ' ')) {
                continue;
            }
            bf.append(sp ? ' ' : c);
            bo.append(sp ? ' ' : o.charAt(i));
        }
        String rf = bf.toString().trim();
        String ro = bo.toString().trim();
        return new String[]{rf, ro.length() == rf.length() ? ro : ro.trim()};
    }

    /** A message to send in Zalo / Telegram / Messenger / WhatsApp / Viber (SMS command with url = app key). */
    static Command parseChat(String f, String orig) {
        Matcher am = CHAT_APP_WORD.matcher(f);
        if (!am.find() || !CHAT_VERB.matcher(f).find()) {
            return null;
        }
        if (f.matches(".*\\b(lam sao|the nao|nhu the nao|cach nao|cach|duoc khong|co duoc|tai sao|vi sao)\\b.*")
                || f.endsWith(" khong") || f.endsWith("?")) {
            return null;
        }
        String app = chatAppKey(am.group(1));
        if (app == null || orig.length() != f.length()) {
            return null;
        }
        String appRe = "(zalo|telegram|tele|tele gram|messenger|mess|mes|whatsapp|whats app|viber)";
        String[] t = {f, orig};
        Pattern[] drop = {
                // "mở Telegram và (bấm) ..." at the start
                Pattern.compile("^(mo|vao|bat|len)\\s+(app\\s+|ung dung\\s+)?" + appRe
                        + "(\\s+len)?(\\s*,)?(\\s+(va|roi|xong|de|sau do))*(\\s+(bam|an|cham|vao|chon|hay))*\\b"),
                // "... trên/qua/bằng Zalo"
                Pattern.compile("\\s(tren|qua|bang|o|trong|tu|voi|vao)\\s+(app\\s+|ung dung\\s+)?" + appRe + "\\b"),
                // "nhắn Zalo cho ..."
                Pattern.compile("\\b" + appRe + "\\b"),
        };
        for (Pattern p : drop) {
            Matcher m = p.matcher(t[0]);
            if (m.find()) {
                t = cut(t[0], t[1], m.start(), m.end());
                t = squeeze(t[0], t[1]);
            }
        }
        String rf = t[0];
        String ro = t[1];
        Matcher lead = Pattern.compile("^((bam|an|cham|hay|giup|toi|minh|em)\\s+)+").matcher(rf);
        if (lead.find()) {
            rf = rf.substring(lead.end());
            ro = ro.substring(lead.end());
        }
        Matcher v = Pattern.compile("^(nhan tin|gui tin nhan|gui loi nhan|gui tin|soan tin nhan|soan tin|nhan|gui|chat|inbox|ib)\\b\\s*(.*)$")
                .matcher(rf);
        if (!v.find()) {
            return null;
        }
        int base = v.start(2);
        String restF = v.group(2);
        String who = null;
        String body = null;
        Matcher first = Pattern.compile("^(cho|toi|den|vao|vo)\\s+(.*)$").matcher(restF);
        if (first.find()) {
            int b2 = base + first.start(2);
            String r2 = first.group(2);
            Matcher sep = Pattern.compile("\\s+(la|rang|noi dung|voi noi dung|bao|nhan la|:)\\s+").matcher(r2);
            if (sep.find()) {
                who = ro.substring(b2, b2 + sep.start());
                body = ro.substring(b2 + sep.end());
            } else {
                who = ro.substring(b2);
            }
        } else if (!restF.trim().isEmpty()) {
            Matcher cho = Pattern.compile("\\s+(cho|toi|den|vao)\\s+").matcher(restF);
            int at = -1;
            int after = -1;
            while (cho.find()) {
                at = cho.start();
                after = cho.end();
            }
            if (at > 0) {
                body = ro.substring(base, base + at);
                who = ro.substring(base + after);
            } else {
                Matcher sep = Pattern.compile("^(la|rang|noi dung|:)\\s+").matcher(restF);
                body = sep.find() ? ro.substring(base + sep.end()) : ro.substring(base);
            }
        }
        who = who == null ? null : stripPolite(cleanTarget(who));
        body = body == null ? null : body.trim();
        if (body != null && body.isEmpty()) {
            body = null;
        }
        if (who != null && (who.isEmpty() || who.split("\\s+").length > 7)) {
            who = null;
        }
        return new Command(SMS, who, app, 0, 0, body, null, false);
    }

    /** "nhóm Honor Việt Nam" → "Honor Việt Nam" (what to type in a chat app's search box). */
    static String chatSearchName(String who) {
        if (who == null) {
            return null;
        }
        return who.replaceAll("(?i)^(nhóm chat|nhom chat|nhóm|nhom|group|kênh|kenh|channel|chat|bạn|ban)\\s+", "").trim();
    }

    private static String cleanTarget(String s) {
        String t = s.trim().replaceAll("\\s+", " ");
        t = t.replaceAll("(?i)\\s+(giúp|giup|giùm|gium)\\s+(mình|minh|tôi|toi|tớ|to|em|anh|chị|chi)$", "");
        t = t.replaceAll("(?i)\\s+(lên|len|ra|đi|di|nhé|nhe|nha|với|voi|giúp|giup|giùm|gium|ngay)$", "");
        t = t.replaceAll("(?i)\\s+(lên|len|ra|đi|di|nhé|nhe|nha|với|voi|ngay)$", "");
        return t.trim();
    }

    /** "6 giờ 30 chiều" → {18, 30}; "7h" → {7, 0}; "6 giờ rưỡi" → {6, 30}; "6 giờ kém 15" → {5, 45}. */
    static int[] parseClock(String f) {
        String s = wordsToDigits(f);
        Matcher m = TIME_HM.matcher(s);
        if (!m.find()) {
            return null;
        }
        int h = Integer.parseInt(m.group(1));
        int min = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
        String rest = s.substring(m.end());
        if (m.group(2) == null) {
            if (rest.trim().startsWith("ruoi")) {
                min = 30;
            } else {
                Matcher kem = Pattern.compile("^\\s*kem\\s*(\\d{1,2})").matcher(rest);
                if (kem.find()) {
                    int k = Integer.parseInt(kem.group(1));
                    if (k > 0 && k < 60) {
                        h = h - 1;
                        min = 60 - k;
                        if (h < 0) {
                            h = 23;
                        }
                    }
                }
            }
        }
        if (h > 23 || min > 59) {
            return null;
        }
        boolean pm = s.contains("chieu") || s.contains("toi") || s.contains(" pm");
        boolean night = s.contains("dem");
        boolean noon = s.contains("trua");
        if (pm && h < 12) {
            h += 12;
        } else if (noon && h < 5) {
            h += 12; // "1 giờ trưa"
        } else if (night && h == 12) {
            h = 0;
        } else if (night && h >= 8 && h < 12) {
            h += 12; // "11 giờ đêm"
        }
        return new int[]{h, min};
    }

    /** "5 phút" → 300; "1 tiếng 30 phút" → 5400; "nửa tiếng" → 1800; "30 giây" → 30. */
    static int parseDuration(String f) {
        String s = wordsToDigits(f);
        int total = 0;
        if (s.contains("nua tieng") || s.contains("nua gio")) {
            total += 1800;
        }
        Matcher m = DURATION.matcher(s);
        while (m.find()) {
            int n = Integer.parseInt(m.group(1));
            String u = m.group(2);
            if (u.startsWith("giay") || u.startsWith("s")) {
                total += n;
            } else if (u.startsWith("phut") || u.startsWith("p")) {
                total += n * 60;
            } else {
                total += n * 3600;
            }
        }
        return total > 0 && total <= 24 * 3600 ? total : 0;
    }

    private static final String[] UNITS = {"khong", "mot", "hai", "ba", "bon", "nam", "sau", "bay", "tam", "chin"};

    /** Small spoken numbers ("năm", "mười lăm", "hai mươi") → digits, on folded text. */
    static String wordsToDigits(String f) {
        String[] w = f.split(" ");
        StringBuilder out = new StringBuilder(f.length());
        for (int i = 0; i < w.length; i++) {
            int val = -1;
            int used = 1;
            String a = w[i];
            String b = i + 1 < w.length ? w[i + 1] : "";
            String c = i + 2 < w.length ? w[i + 2] : "";
            if (a.equals("muoi")) {
                val = 10;
                int u = unit(b, true);
                if (u > 0) {
                    val += u;
                    used = 2;
                }
            } else if (unit(a, false) >= 1 && (b.equals("muoi") || b.equals("chuc"))) {
                val = unit(a, false) * 10;
                used = 2;
                int u = unit(c, true);
                if (u > 0) {
                    val += u;
                    used = 3;
                }
            } else if (unit(a, false) >= 1 && isUnitWord(b)) {
                val = unit(a, false);
            } else if (a.equals("mot") && i == w.length - 1) {
                val = 1;
            }
            if (val >= 0) {
                out.append(val);
                i += used - 1;
            } else {
                out.append(a);
            }
            if (i < w.length - 1) {
                out.append(' ');
            }
        }
        return out.toString();
    }

    private static boolean isUnitWord(String w) {
        return w.equals("gio") || w.equals("phut") || w.equals("giay") || w.equals("tieng") || w.equals("h");
    }

    private static int unit(String w, boolean afterTens) {
        if (afterTens) {
            if (w.equals("lam") || w.equals("nham")) {
                return 5;
            }
            if (w.equals("mot")) {
                return 1;
            }
            if (w.equals("tu")) {
                return 4;
            }
        }
        for (int i = 1; i < UNITS.length; i++) {
            if (UNITS[i].equals(w)) {
                return i;
            }
        }
        return -1;
    }

    /** Answer to a yes/no question ("Gửi nhé?"): 1 yes, 0 no, -1 something else (a new request). */
    public static int yesNo(String text) {
        if (text == null) {
            return -1;
        }
        String f = fold(text.trim()).replaceAll("[.!?,]+", " ").replaceAll("\\s+", " ").trim();
        f = f.replaceAll("^(velo oi|ok velo) ", "");
        if (f.matches("(co|co a|ok|oke|okay|okie|dong y|gui|gui di|gui luon|gui nhe|gui tin|duoc|duoc roi|duoc do|u|uh|um|ung|vang|da|da vang|chac chan|goi|goi di|goi luon|goi nhe|goi ngay|dung roi|dung vay|yes|lam di|tiep tuc|nhan di|chuan|chuan roi|tot)( di| nhe| nha| luon| a| roi| ban oi)?")) {
            return 1;
        }
        if (f.matches("(khong|khong can|khong a|thoi|thoi khong|huy|huy di|huy bo|dung lai|khong gui|dung gui|khong goi|dung goi|sai roi|sai|no|chua|de sau|khoan|khoan da|tu tu|cancel)( nhe| nha| di| a| thoi)?")) {
            return 0;
        }
        return -1;
    }

    /** "số 2", "người thứ hai", "cái đầu tiên" → 0-based index, else -1. */
    public static int ordinal(String text) {
        if (text == null) {
            return -1;
        }
        String f = wordsToDigits(fold(text.trim()).replaceAll("[.!?,]+", " ").trim());
        if (f.matches(".*\\b(dau tien|thu nhat|so mot|nguoi dau)\\b.*")) {
            return 0;
        }
        if (f.matches(".*\\b(thu hai|so hai)\\b.*")) {
            return 1;
        }
        if (f.matches(".*\\b(thu ba|so ba)\\b.*")) {
            return 2;
        }
        if (f.matches(".*\\b(cuoi|cuoi cung)\\b.*")) {
            return 99;
        }
        Matcher m = Pattern.compile("^(so|nguoi|cai|lua chon|so thu tu)?\\s*(\\d)$").matcher(f);
        if (m.find()) {
            return Integer.parseInt(m.group(2)) - 1;
        }
        return -1;
    }

    /** The spoken confirmation after a command ran. */
    public static String confirmation(Command c, String appLabel) {
        switch (c.type) {
            case CALL:
                return "Đang gọi " + (appLabel != null ? appLabel : c.arg) + ".";
            case SMS:
                return "Đã soạn tin nhắn cho " + (appLabel != null ? appLabel : c.arg) + ", bạn kiểm tra rồi bấm Gửi nhé.";
            case NAVIGATE:
                return "Đang chỉ đường đến " + c.arg + ".";
            case SETTINGS:
                return "Đang mở " + settingsLabel(c.extra) + ".";
            case VOLUME:
                return c.hour == 1 ? "Đã tăng âm lượng." : c.hour == -1 ? "Đã giảm âm lượng."
                        : c.hour == 0 ? "Đã tắt tiếng." : c.hour == 2 ? "Đã bật tiếng." : "Đã đặt âm lượng tối đa.";
            case CAMERA:
                return c.hour == 1 ? "Đang mở máy quay." : "Đang mở máy ảnh.";
            case NEW_TAB:
                return "Đã mở tab mới.";
            case READ_PAGE:
                return "Đang đọc to trang đang mở.";
            case OPEN:
                return "Đang mở " + (appLabel != null ? appLabel : c.arg) + ".";
            case SEARCH:
                return "Đây là kết quả tìm kiếm cho \"" + c.arg + "\".";
            case YOUTUBE:
                return "Đang tìm \"" + c.arg + "\" trên YouTube.";
            case ALARM:
                return String.format(Locale.ROOT, "Đã đặt báo thức lúc %d:%02d.", c.hour, c.minute);
            case TIMER:
                return "Đã hẹn giờ " + durationLabel(c.seconds()) + ".";
            case TORCH:
                return c.hour == 1 ? "Đã bật đèn pin." : "Đã tắt đèn pin.";
            case BYE:
                return "Tạm biệt bạn, hẹn gặp lại!";
            default:
                return "";
        }
    }

    static String settingsLabel(String key) {
        if (key == null) {
            return "Cài đặt";
        }
        switch (key) {
            case "wifi":
                return "Wi-Fi";
            case "bluetooth":
                return "Bluetooth";
            case "data":
                return "Internet và dữ liệu di động";
            case "sound":
                return "Âm thanh";
            case "display":
                return "Màn hình";
            case "battery":
                return "Pin";
            case "location":
                return "Vị trí";
            case "nfc":
                return "NFC";
            case "apps":
                return "Ứng dụng";
            case "airplane":
                return "Chế độ máy bay";
            case "hotspot":
                return "Điểm phát sóng";
            case "dnd":
                return "Không làm phiền";
            case "language":
                return "Ngôn ngữ";
            case "storage":
                return "Bộ nhớ";
            case "assistant":
                return "Trợ lý mặc định";
            default:
                return "Cài đặt";
        }
    }

    static String durationLabel(int sec) {
        int h = sec / 3600;
        int m = (sec % 3600) / 60;
        int s = sec % 60;
        StringBuilder b = new StringBuilder();
        if (h > 0) {
            b.append(h).append(" tiếng");
        }
        if (m > 0) {
            b.append(b.length() > 0 ? " " : "").append(m).append(" phút");
        }
        if (s > 0) {
            b.append(b.length() > 0 ? " " : "").append(s).append(" giây");
        }
        return b.toString();
    }
}

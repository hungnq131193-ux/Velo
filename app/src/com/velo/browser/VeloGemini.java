package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Gemini assistant through the official Gemini API with the user's own free Google AI Studio key.
 *
 * <p>No Google cookies are ever used for AI calls: the key belongs to the user's own AI Studio project and
 * its free quota. The key is stored encrypted with an Android Keystore AES-GCM key. Model names change
 * often (Gemini 4 Hydrogen, 3.5 Flash-Lite, 3.8 Flash in Dec 2026), so the model is chosen from the
 * account's own {@code models.list} with a preference order, and a busy/exhausted model (429/503/404)
 * falls through to the next one.
 */
public final class VeloGemini {

    private static final String TAG = "VeloGemini";
    static final String BASE = "https://generativelanguage.googleapis.com/v1beta/";
    public static final String AI_STUDIO_KEY_URL = "https://aistudio.google.com/apikey";
    private static final String PREFS = "velo_gemini";
    private static final String KEY_SEALED = "key_sealed";
    private static final String KEY_MODELS = "models";
    private static final String KEY_MODELS_AT = "models_at";
    private static final String KEY_LAST_GOOD = "last_good_model";
    private static final String KEY_CONSENT = "consent_v1";
    private static final String KEY_CONNECT_PENDING_AT = "connect_pending_at";
    private static final String KEY_USES_DAY = "uses_day";
    private static final String KEY_USES = "uses";
    /** "query" when the key is only accepted as {@code ?key=} (fallback found while verifying). */
    private static final String KEY_AUTH_MODE = "auth_mode";
    /** Mirrors {@link #KEY_AUTH_MODE}; refreshed by {@link #loadKey} before every request. */
    private static volatile boolean sQueryAuth;
    private static final String KS_ALIAS = "velo_gemini_key";
    static final long MODELS_TTL_MS = 24L * 3600L * 1000L;
    /** Characters of page text sent with a request (about 10k tokens): enough for long articles. */
    public static final int MAX_PAGE_CHARS = 40_000;
    static final int MAX_CHAIN = 3;

    /** Preferred models, best first. Anything else the account lists is ranked by {@link #heuristicRank}. */
    static final String[] PREFERRED = {
            "gemini-4-hydrogen", "gemini-3.5-flash-lite", "gemini-flash-lite-latest", "gemini-3.8-flash",
            "gemini-3.6-flash", "gemini-flash-latest", "gemini-3.1-flash-lite", "gemini-2.5-flash-lite",
            "gemini-2.5-flash"
    };

    private static final Map<String, String> CACHE = new LinkedHashMap<String, String>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) {
            return size() > 40;
        }
    };

    private VeloGemini() {
    }

    // ------------------------------------------------------------------ pure helpers (tested)

    /** Shortest / longest accepted "AQ." Auth key (AI Studio copies 53 characters in Dec 2026). */
    static final int AQ_MIN = 40;
    static final int AQ_MAX = 512;

    /**
     * True for a Gemini API key in either format AI Studio has issued:
     * <ul>
     * <li>Auth key (default since mid-2026, the only kind AI Studio creates now): {@code "AQ."} + URL-safe
     * characters and dots, about 53 characters;</li>
     * <li>legacy standard key: {@code "AIza"} + 35 URL-safe characters (39 in total).</li>
     * </ul>
     * The masked form AI Studio shows in its key list ({@code "AQ.Ab8RN6..."}) is not a key.
     */
    public static boolean looksLikeKey(String s) {
        if (s == null) {
            return false;
        }
        String t = s.trim();
        if (t.startsWith("AIza")) {
            if (t.length() != 39) {
                return false;
            }
            for (int i = 4; i < t.length(); i++) {
                if (!isUrlSafe(t.charAt(i))) {
                    return false;
                }
            }
            return true;
        }
        if (t.startsWith("AQ.")) {
            if (t.length() < AQ_MIN || t.length() > AQ_MAX || t.contains("..") || t.endsWith(".")) {
                return false;
            }
            for (int i = 3; i < t.length(); i++) {
                char c = t.charAt(i);
                if (!isUrlSafe(c) && c != '.') {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /** True for an "AQ." Auth key (the new format). */
    public static boolean isAuthKey(String s) {
        return s != null && s.trim().startsWith("AQ.");
    }

    /** True when the text holds only the shortened "AQ.xxxx..." / "AIza...xxxx" form from AI Studio's key list. */
    public static boolean looksLikeMaskedKey(String text) {
        if (text == null) {
            return false;
        }
        String t = text.trim();
        return (t.startsWith("AQ.") || t.startsWith("AIza")) && (t.contains("...") || t.contains("…"))
                && findKey(t) == null;
    }

    /** Finds a key inside copied text (AI Studio sometimes copies it with surrounding words). */
    public static String findKey(String text) {
        if (text == null) {
            return null;
        }
        int n = text.length();
        for (int i = 0; i < n; i++) {
            boolean aq = text.startsWith("AQ.", i);
            if (!aq && !text.startsWith("AIza", i)) {
                continue;
            }
            if (i > 0 && (isUrlSafe(text.charAt(i - 1)) || text.charAt(i - 1) == '.')) {
                continue;
            }
            int end = i + (aq ? 3 : 4);
            while (end < n && (isUrlSafe(text.charAt(end)) || (aq && text.charAt(end) == '.'))) {
                end++;
            }
            if (aq) {
                while (end > i + 3 && text.charAt(end - 1) == '.') {
                    end--; // full stop after the key in a sentence
                }
            }
            String cand = text.substring(i, end);
            if (looksLikeKey(cand)) {
                return cand;
            }
        }
        return null;
    }

    private static boolean isUrlSafe(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
    }

    /** Model ids ("gemini-…", without "models/") that support generateContent and produce text. */
    public static List<String> parseModels(String json) {
        List<String> out = new ArrayList<String>();
        List<Object> models = MiniJson.arr(MiniJson.get(MiniJson.parse(json), "models"));
        if (models == null) {
            return out;
        }
        for (Object m : models) {
            String name = MiniJson.str(MiniJson.get(m, "name"));
            List<Object> methods = MiniJson.arr(MiniJson.get(m, "supportedGenerationMethods"));
            if (name == null || methods == null || !methods.contains("generateContent")) {
                continue;
            }
            String id = name.startsWith("models/") ? name.substring(7) : name;
            if (isTextModel(id)) {
                out.add(id);
            }
        }
        return out;
    }

    static boolean isTextModel(String id) {
        String l = id.toLowerCase(Locale.ROOT);
        if (!l.startsWith("gemini")) {
            return false;
        }
        String[] bad = {"tts", "image", "live", "audio", "embedding", "banana", "transcribe", "translate",
                "robotics", "computer-use", "exp", "learnlm", "aqa", "veo", "imagen", "lyria"};
        for (String b : bad) {
            if (l.contains(b)) {
                return false;
            }
        }
        return true;
    }

    /** Lower is better. Unknown names: small fast models first, previews last. */
    static int heuristicRank(String id) {
        for (int i = 0; i < PREFERRED.length; i++) {
            if (PREFERRED[i].equals(id)) {
                return i;
            }
        }
        String l = id.toLowerCase(Locale.ROOT);
        int r = 100;
        if (l.contains("hydrogen") || l.contains("flash-lite")) {
            r = 110;
        } else if (l.contains("flash") || l.contains("neon")) {
            r = 120;
        } else {
            r = 150; // pro / carbon: slower, little or no free quota
        }
        if (l.contains("preview")) {
            r += 40;
        }
        return r;
    }

    /**
     * Up to {@link #MAX_CHAIN} models to try, best first. {@code lastGood} (the model that answered last)
     * goes first when the account still lists it. With no list yet, the preferred names are used.
     */
    public static List<String> modelChain(List<String> available, String lastGood) {
        List<String> pool = new ArrayList<String>();
        if (available == null || available.isEmpty()) {
            for (String p : PREFERRED) {
                pool.add(p);
            }
        } else {
            pool.addAll(available);
            java.util.Collections.sort(pool, new java.util.Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    int d = heuristicRank(a) - heuristicRank(b);
                    return d != 0 ? d : b.compareTo(a); // newer version strings sort higher
                }
            });
        }
        List<String> out = new ArrayList<String>();
        if (lastGood != null && pool.contains(lastGood)) {
            out.add(lastGood);
        }
        for (String m : pool) {
            if (out.size() >= MAX_CHAIN) {
                break;
            }
            if (!out.contains(m)) {
                out.add(m);
            }
        }
        return out;
    }

    /** Text pieces of one streamed SSE "data:" JSON chunk (thought parts are skipped). */
    public static String deltaText(String dataJson) {
        Object root = MiniJson.parse(dataJson);
        List<Object> parts = MiniJson.arr(MiniJson.path(root, "candidates", 0, "content", "parts"));
        if (parts == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (Object p : parts) {
            if (Boolean.TRUE.equals(MiniJson.get(p, "thought"))) {
                continue;
            }
            String t = MiniJson.str(MiniJson.get(p, "text"));
            if (t != null) {
                b.append(t);
            }
        }
        return b.toString();
    }

    /** Why Gemini stopped without text ("SAFETY", "blocked: OTHER"…), or null. */
    public static String blockReason(String dataJson) {
        Object root = MiniJson.parse(dataJson);
        String pf = MiniJson.str(MiniJson.path(root, "promptFeedback", "blockReason"));
        if (pf != null) {
            return "blocked: " + pf;
        }
        String fr = MiniJson.str(MiniJson.path(root, "candidates", 0, "finishReason"));
        if (fr != null && !"STOP".equals(fr) && !"MAX_TOKENS".equals(fr)) {
            return fr;
        }
        return null;
    }

    /** Error body → {status, reason, message}. */
    public static String[] parseError(String body) {
        Object e = MiniJson.get(MiniJson.parse(body), "error");
        String status = MiniJson.str(MiniJson.get(e, "status"));
        String message = MiniJson.str(MiniJson.get(e, "message"));
        String reason = null;
        List<Object> details = MiniJson.arr(MiniJson.get(e, "details"));
        if (details != null) {
            for (Object d : details) {
                String r = MiniJson.str(MiniJson.get(d, "reason"));
                if (r != null) {
                    reason = r;
                    break;
                }
            }
        }
        return new String[]{status == null ? "" : status, reason == null ? "" : reason,
                message == null ? "" : message};
    }

    /** Message the user sees for an HTTP failure. */
    public static String friendlyError(int code, String body) {
        String[] e = parseError(body);
        String msg = e[2].toLowerCase(Locale.ROOT);
        if ("API_KEY_INVALID".equals(e[1]) || (code == 400 && msg.contains("api key"))) {
            return "Key Gemini không hợp lệ hoặc đã bị xóa. Vào Cài đặt › Trợ lý Gemini để kết nối lại.";
        }
        if (code == 401 || "UNAUTHENTICATED".equals(e[0]) || "ACCESS_TOKEN_TYPE_UNSUPPORTED".equals(e[1])) {
            return "Google chưa nhận key này. Mở key trong AI Studio, bấm Copy key để chép đủ cả chuỗi AQ.… "
                    + "(không chép bản rút gọn có dấu …) rồi kết nối lại; nếu vẫn lỗi hãy tạo key mới.";
        }
        if (code == 403 && ("API_KEY_SERVICE_BLOCKED".equals(e[1]) || msg.contains("are blocked"))) {
            return "Google đã chặn loại key AIza… cũ cho Gemini API. Tạo key mới (dạng AQ.…) trong AI Studio rồi "
                    + "kết nối lại.";
        }
        if (code == 403) {
            return "Key này chưa được phép dùng Gemini API (bị chặn hoặc chưa bật). Hãy tạo key mới trong AI Studio.";
        }
        if (code == 429) {
            return "Đã hết lượt miễn phí của Gemini lúc này. Thử lại sau ít phút hoặc ngày mai.";
        }
        if (code == 400 && e[2].toLowerCase(Locale.ROOT).contains("location")) {
            return "Gemini API chưa hỗ trợ khu vực mạng hiện tại.";
        }
        if (code >= 500) {
            return "Máy chủ Gemini đang bận. Thử lại sau.";
        }
        return "Gemini báo lỗi " + code + (e[2].isEmpty() ? "" : (": " + e[2]));
    }

    /** True when the next model in the chain may still succeed. */
    static boolean tryNextModel(int code) {
        return code == 429 || code == 404 || code == 503 || code == 500 || code == 504;
    }

    /** Pages whose content should never leave the phone (banking, payment, sign-in, local pages). */
    public static boolean isSensitive(String url) {
        if (url == null || url.isEmpty()) {
            return true;
        }
        String host = UrlClassifier.extractHost(url).toLowerCase(Locale.ROOT);
        if (host.isEmpty() || url.startsWith("velo://") || url.startsWith("file:") || url.startsWith("content:")
                || UrlClassifier.isLoopbackUrl(url)) {
            return true;
        }
        String[] exact = {"accounts.google.com", "myaccount.google.com", "pay.google.com", "aistudio.google.com",
                "paypal.com", "www.paypal.com", "checkout.stripe.com", "me.momo.vn", "momo.vn", "zalopay.vn",
                "vnpay.vn", "sandbox.vnpayment.vn", "pay.vnpay.vn", "login.microsoftonline.com", "appleid.apple.com",
                "id.zalo.me", "www.facebook.com/login"};
        for (String e : exact) {
            if (host.equals(e)) {
                return true;
            }
        }
        String[] bankWords = {"vietcombank", "techcombank", "bidv", "vietinbank", "agribank", "mbbank", "tpb",
                "vpbank", "acb.com", "sacombank", "hdbank", "shb.com", "ocb.com", "seabank", "msb.com",
                "eximbank", "vib.com", "lpbank", "namabank", "bacabank", "pvcombank", "abbank", "kienlongbank",
                "cake.vn", "timo.vn", "banking", "ebank", "ibank", "netbank", "onlinebanking"};
        for (String w : bankWords) {
            if (host.contains(w)) {
                return true;
            }
        }
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains("/login") || lower.contains("/signin") || lower.contains("/checkout")
                || lower.contains("/payment");
    }

    /** Collapses blank runs and cuts at a paragraph/sentence end near {@code max} characters. */
    public static String trimForPrompt(String text, int max) {
        if (text == null) {
            return "";
        }
        String t = text.replace("\r", "").replaceAll("[ \\t\\x0B\\f]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
        if (t.length() <= max) {
            return t;
        }
        int cut = t.lastIndexOf("\n", max);
        if (cut < max * 3 / 4) {
            cut = t.lastIndexOf(". ", max);
        }
        if (cut < max * 3 / 4) {
            cut = max;
        }
        return t.substring(0, cut).trim() + "\n[…]";
    }

    /** One turn of a conversation. */
    public static final class Turn {
        public final boolean user;
        public final String text;

        public Turn(boolean user, String text) {
            this.user = user;
            this.text = text;
        }
    }

    static final String SYSTEM_PROMPT = "Bạn là trợ lý đọc web trong trình duyệt Velo. "
            + "Chỉ dựa vào nội dung trang hoặc video được cung cấp; không bịa thêm. "
            + "Trả lời bằng tiếng Việt, trừ khi người dùng hỏi bằng ngôn ngữ khác. "
            + "Viết ngắn gọn, dễ đọc trên điện thoại: câu ngắn, gạch đầu dòng bắt đầu bằng \"- \", "
            + "in đậm ý quan trọng bằng **…**, không dùng bảng và không dùng tiêu đề #. "
            + "Nếu trang không có thông tin để trả lời, nói rõ như vậy.";

    /**
     * Request body: system instruction, the page (or a YouTube video as file data) in the first user turn,
     * then the conversation.
     */
    public static String buildBody(String title, String url, String pageText, String youtubeUrl,
                                   List<Turn> turns) {
        StringBuilder b = new StringBuilder(pageText == null ? 1024 : pageText.length() + 2048);
        b.append("{\"systemInstruction\":{\"parts\":[{\"text\":").append(MiniJson.quote(SYSTEM_PROMPT))
                .append("}]},\"contents\":[");
        for (int i = 0; i < turns.size(); i++) {
            Turn t = turns.get(i);
            if (i > 0) {
                b.append(',');
            }
            b.append("{\"role\":\"").append(t.user ? "user" : "model").append("\",\"parts\":[");
            String text = t.text;
            if (i == 0) {
                if (youtubeUrl != null) {
                    b.append("{\"fileData\":{\"fileUri\":").append(MiniJson.quote(youtubeUrl)).append("}},");
                    text = "Video YouTube: " + (title == null ? "" : title) + "\n\n" + t.text;
                } else {
                    text = "Tiêu đề: " + (title == null ? "" : title) + "\nĐịa chỉ: " + (url == null ? "" : url)
                            + "\n\nNỘI DUNG TRANG:\n" + (pageText == null ? "" : pageText)
                            + "\n\n---\n" + t.text;
                }
            }
            b.append("{\"text\":").append(MiniJson.quote(text)).append("}]}");
        }
        b.append("]}");
        return b.toString();
    }

    public static final String PROMPT_SUMMARY = "Tóm tắt trang này cho tôi: một câu ý chính, "
            + "sau đó 3–6 gạch đầu dòng các điểm quan trọng nhất (số liệu, tên, mốc thời gian nếu có).";
    public static final String PROMPT_VIDEO = "Tóm tắt video này: một câu ý chính, sau đó các phần chính "
            + "theo thứ tự thời gian, mỗi dòng bắt đầu bằng mốc [mm:ss] hoặc [h:mm:ss].";

    /** Seconds for a "[mm:ss]" / "[h:mm:ss]" mark, or -1. */
    public static int parseTimestamp(String mark) {
        if (mark == null) {
            return -1;
        }
        String m = mark.trim();
        if (m.startsWith("[")) {
            m = m.substring(1);
        }
        if (m.endsWith("]")) {
            m = m.substring(0, m.length() - 1);
        }
        String[] p = m.split(":");
        if (p.length < 2 || p.length > 3) {
            return -1;
        }
        int total = 0;
        for (String x : p) {
            if (x.isEmpty() || x.length() > 2) {
                return -1;
            }
            for (int i = 0; i < x.length(); i++) {
                if (!Character.isDigit(x.charAt(i))) {
                    return -1;
                }
            }
            total = total * 60 + Integer.parseInt(x);
        }
        return total;
    }

    static String today(long nowMs) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        return f.format(new Date(nowMs));
    }

    // ------------------------------------------------------------------ settings & key storage

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isConnected(Context ctx) {
        return prefs(ctx).contains(KEY_SEALED);
    }

    public static boolean hasConsent(Context ctx) {
        return prefs(ctx).getBoolean(KEY_CONSENT, false);
    }

    public static void setConsent(Context ctx) {
        prefs(ctx).edit().putBoolean(KEY_CONSENT, true).apply();
    }

    public static void markConnectPending(Context ctx) {
        prefs(ctx).edit().putLong(KEY_CONNECT_PENDING_AT, System.currentTimeMillis()).apply();
    }

    /** The user went to AI Studio to make a key in the last 15 minutes. */
    public static boolean isConnectPending(Context ctx) {
        long at = prefs(ctx).getLong(KEY_CONNECT_PENDING_AT, 0L);
        return at > 0L && System.currentTimeMillis() - at < 15L * 60L * 1000L;
    }

    public static void clearConnectPending(Context ctx) {
        prefs(ctx).edit().remove(KEY_CONNECT_PENDING_AT).apply();
    }

    public static int usesToday(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return today(System.currentTimeMillis()).equals(p.getString(KEY_USES_DAY, "")) ? p.getInt(KEY_USES, 0) : 0;
    }

    private static void countUse(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String d = today(System.currentTimeMillis());
        int n = d.equals(p.getString(KEY_USES_DAY, "")) ? p.getInt(KEY_USES, 0) : 0;
        p.edit().putString(KEY_USES_DAY, d).putInt(KEY_USES, n + 1).apply();
    }

    public static String lastModel(Context ctx) {
        return prefs(ctx).getString(KEY_LAST_GOOD, null);
    }

    public static String statusLine(Context ctx) {
        if (!isConnected(ctx)) {
            return "Chưa kết nối • Tóm tắt trang, hỏi đáp, tóm tắt video bằng key miễn phí của bạn";
        }
        String m = lastModel(ctx);
        return "Đã kết nối" + (m != null ? " • " + m : "") + " • Hôm nay: " + usesToday(ctx) + " lượt";
    }

    public static void disconnect(Context ctx) {
        prefs(ctx).edit().remove(KEY_SEALED).remove(KEY_MODELS).remove(KEY_MODELS_AT).remove(KEY_LAST_GOOD).remove(KEY_AUTH_MODE).apply();
        sQueryAuth = false;
        synchronized (CACHE) {
            CACHE.clear();
        }
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            ks.deleteEntry(KS_ALIAS);
        } catch (Exception e) {
            VeloLog.w(TAG, "keystore delete", e);
        }
    }

    private static SecretKey keystoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        KeyStore.Entry e = ks.getEntry(KS_ALIAS, null);
        if (e instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) e).getSecretKey();
        }
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(KS_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }

    static void saveKey(Context ctx, String apiKey) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, keystoreKey());
        byte[] iv = c.getIV();
        byte[] ct = c.doFinal(apiKey.trim().getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[1 + iv.length + ct.length];
        all[0] = (byte) iv.length;
        System.arraycopy(iv, 0, all, 1, iv.length);
        System.arraycopy(ct, 0, all, 1 + iv.length, ct.length);
        prefs(ctx).edit().putString(KEY_SEALED, Base64.encodeToString(all, Base64.NO_WRAP)).apply();
    }

    static String loadKey(Context ctx) {
        sQueryAuth = "query".equals(prefs(ctx).getString(KEY_AUTH_MODE, null));
        String sealed = prefs(ctx).getString(KEY_SEALED, null);
        if (sealed == null) {
            return null;
        }
        try {
            byte[] all = Base64.decode(sealed, Base64.NO_WRAP);
            int ivLen = all[0] & 0xFF;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(128, all, 1, ivLen));
            byte[] pt = c.doFinal(all, 1 + ivLen, all.length - 1 - ivLen);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            VeloLog.w(TAG, "key unreadable (keystore reset?)", e);
            return null;
        }
    }

    private static List<String> cachedModels(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String s = p.getString(KEY_MODELS, "");
        List<String> out = new ArrayList<String>();
        if (s.isEmpty() || System.currentTimeMillis() - p.getLong(KEY_MODELS_AT, 0L) > MODELS_TTL_MS) {
            return out;
        }
        for (String m : s.split(",")) {
            if (!m.isEmpty()) {
                out.add(m);
            }
        }
        return out;
    }

    private static void storeModels(Context ctx, List<String> models) {
        StringBuilder b = new StringBuilder();
        for (String m : models) {
            if (b.length() > 0) {
                b.append(',');
            }
            b.append(m);
        }
        prefs(ctx).edit().putString(KEY_MODELS, b.toString()).putLong(KEY_MODELS_AT, System.currentTimeMillis())
                .apply();
    }

    // ------------------------------------------------------------------ network

    /** Result of {@link #verifyAndSave}: null on success, otherwise the message to show. */
    public static String verifyAndSave(Context ctx, String apiKey) {
        if (looksLikeMaskedKey(apiKey)) {
            return "Đây là key rút gọn. Mở key trong AI Studio và bấm Copy key để chép đủ cả chuỗi.";
        }
        if (!looksLikeKey(apiKey)) {
            return "Đây không phải key Gemini (key bắt đầu bằng AQ.… hoặc AIza…).";
        }
        String key = apiKey.trim();
        HttpURLConnection c = null;
        try {
            boolean query = false;
            c = open(BASE + "models?pageSize=200", key, false);
            int code = c.getResponseCode();
            String body = readAll(code < 400 ? c.getInputStream() : c.getErrorStream(), 2 * 1024 * 1024);
            if (code == 401 || (code == 400 && isAuthKey(key))) {
                // Some accounts' Auth keys were reported to work only as ?key=; try that before giving up.
                c.disconnect();
                c = open(BASE + "models?pageSize=200", key, true);
                int qCode = c.getResponseCode();
                if (qCode == 200) {
                    code = 200;
                    query = true;
                    body = readAll(c.getInputStream(), 2 * 1024 * 1024);
                }
            }
            if (code != 200) {
                return friendlyError(code, body);
            }
            List<String> models = parseModels(body);
            saveKey(ctx, key);
            setQueryAuth(ctx, query);
            storeModels(ctx, models);
            clearConnectPending(ctx);
            return null;
        } catch (IOException e) {
            return "Không kết nối được tới Gemini. Kiểm tra mạng rồi thử lại.";
        } catch (Exception e) {
            VeloLog.w(TAG, "save key", e);
            return "Không lưu được key trên máy này.";
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    public interface StreamListener {
        /** Text so far (called on a background thread). */
        void onText(String fullText);

        void onDone(String fullText, String model);

        void onError(String message);
    }

    public static String cacheKey(String url, String mode) {
        return mode + "|" + url;
    }

    public static String cached(String key) {
        synchronized (CACHE) {
            return CACHE.get(key);
        }
    }

    /**
     * Streams an answer on the calling (background) thread. {@code cacheKeyOrNull} stores the final text.
     */
    public static void stream(Context ctx, String body, String cacheKeyOrNull, AtomicBoolean cancel,
                              StreamListener l) {
        String key = loadKey(ctx);
        if (key == null) {
            l.onError("Chưa kết nối Gemini. Vào Cài đặt › Trợ lý Gemini.");
            return;
        }
        List<String> available = cachedModels(ctx);
        if (available.isEmpty()) {
            available = refreshModels(ctx, key);
        }
        List<String> chain = modelChain(available, lastModel(ctx));
        String lastError = "Không nhận được câu trả lời từ Gemini.";
        for (String model : chain) {
            if (cancel.get()) {
                return;
            }
            HttpURLConnection c = null;
            try {
                c = open(BASE + "models/" + model + ":streamGenerateContent?alt=sse", key);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(payload.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(payload);
                }
                int code = c.getResponseCode();
                if (code != 200) {
                    String err = readAll(c.getErrorStream(), 256 * 1024);
                    lastError = friendlyError(code, err);
                    VeloLog.i(TAG, "model " + model + " → HTTP " + code);
                    if (tryNextModel(code)) {
                        continue;
                    }
                    l.onError(lastError);
                    return;
                }
                StringBuilder full = new StringBuilder();
                String blocked = null;
                BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                String line;
                long lastEmit = 0L;
                while ((line = r.readLine()) != null) {
                    if (cancel.get()) {
                        return;
                    }
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String data = line.substring(5).trim();
                    String d = deltaText(data);
                    if (!d.isEmpty()) {
                        full.append(d);
                        long now = System.currentTimeMillis();
                        if (now - lastEmit > 70L) {
                            lastEmit = now;
                            l.onText(full.toString());
                        }
                    }
                    String br = blockReason(data);
                    if (br != null) {
                        blocked = br;
                    }
                }
                if (full.length() == 0) {
                    lastError = blocked != null
                            ? "Gemini từ chối trả lời nội dung này (" + blocked + ")."
                            : "Gemini không trả lời. Thử lại sau.";
                    l.onError(lastError);
                    return;
                }
                String text = full.toString().trim();
                prefs(ctx).edit().putString(KEY_LAST_GOOD, model).apply();
                countUse(ctx);
                if (cacheKeyOrNull != null) {
                    synchronized (CACHE) {
                        CACHE.put(cacheKeyOrNull, text);
                    }
                }
                l.onDone(text, model);
                return;
            } catch (IOException e) {
                VeloLog.w(TAG, "stream " + model, e);
                lastError = "Mất kết nối tới Gemini. Kiểm tra mạng rồi thử lại.";
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        if (!cancel.get()) {
            l.onError(lastError);
        }
    }

    private static List<String> refreshModels(Context ctx, String key) {
        HttpURLConnection c = null;
        try {
            c = open(BASE + "models?pageSize=200", key);
            if (c.getResponseCode() == 200) {
                List<String> models = parseModels(readAll(c.getInputStream(), 2 * 1024 * 1024));
                if (!models.isEmpty()) {
                    storeModels(ctx, models);
                }
                return models;
            }
        } catch (IOException e) {
            VeloLog.w(TAG, "models.list", e);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return new ArrayList<String>();
    }

    private static HttpURLConnection open(String url, String key) throws IOException {
        return open(url, key, sQueryAuth);
    }

    private static HttpURLConnection open(String url, String key, boolean query) throws IOException {
        HttpURLConnection c = connect(url, key, query);
        c.setConnectTimeout(12_000);
        c.setReadTimeout(60_000);
        c.setRequestProperty("Accept", "application/json, text/event-stream");
        return c;
    }

    /**
     * Opens a Gemini API connection carrying the key. Both key formats ("AQ." Auth keys and legacy "AIza")
     * go in the {@code x-goog-api-key} header, which Google documents for both; {@code query} sends it as
     * {@code ?key=} instead (only when verification found the header refused). Never both: Google answers
     * "Multiple authentication credentials received" to a request carrying two credentials.
     */
    static HttpURLConnection connect(String url, String key, boolean query) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(query ? withKeyParam(url, key) : url).openConnection();
        if (!query) {
            c.setRequestProperty("x-goog-api-key", key);
        }
        return c;
    }

    /** Request with the key in the way verification found working. */
    static HttpURLConnection connect(String url, String key) throws IOException {
        return connect(url, key, sQueryAuth);
    }

    static String withKeyParam(String url, String key) {
        try {
            return url + (url.indexOf('?') < 0 ? '?' : '&') + "key=" + java.net.URLEncoder.encode(key, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void setQueryAuth(Context ctx, boolean query) {
        sQueryAuth = query;
        prefs(ctx).edit().putString(KEY_AUTH_MODE, query ? "query" : "header").apply();
    }

    static String readAll(InputStream in, int max) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream s = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int r;
            while ((r = s.read(buf)) != -1 && b.size() < max) {
                b.write(buf, 0, r);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}

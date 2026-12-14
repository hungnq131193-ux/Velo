package com.netease.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 1.1.8 test3: read-aloud voices from the Gemini API with the user's own AI Studio key (the same key as the
 * Gemini assistant). The TTS models detect the language of the text themselves (Vietnamese included).
 *
 * <p>Request: {@code models/{m}:generateContent} with {@code responseModalities: ["AUDIO"]} and a prebuilt
 * voice; when a model only answers the newer Interactions API, the same text goes to
 * {@code /v1beta/interactions}. Audio comes back as base64 PCM (16-bit, 24 kHz, mono) or WAV and is handed
 * to the player as WAV. Quota (429) moves on to the next TTS model.
 */
final class VeloGeminiTts {

    private static final String TAG = "VeloGeminiTts";
    private static final String PREFS = "velo_gemini";
    private static final String KEY_TTS_MODELS = "tts_models";
    private static final String KEY_TTS_MODELS_AT = "tts_models_at";
    private static final String KEY_TTS_LAST_GOOD = "tts_last_good";

    /** Fast models first: the listener is waiting. */
    static final String[] PREFERRED = {
            "gemini-3.8-flash-lite-tts",
            "gemini-3.8-flash-tts",
            "gemini-3.1-flash-tts-preview",
            "gemini-2.5-flash-preview-tts",
    };
    static final String VOICE_FEMALE = "Kore";
    static final String VOICE_MALE = "Charon";
    static final int DEFAULT_RATE = 24000;

    /** Thrown when every TTS model is out of quota; {@link #retryAfterSeconds} from the error, or -1. */
    static final class QuotaException extends IOException {
        final int retryAfterSeconds;

        QuotaException(String msg, int retryAfterSeconds) {
            super(msg);
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    private VeloGeminiTts() {
    }

    interface Cancel {
        boolean isCancelled();
    }

    static boolean available(Context ctx) {
        return VeloGemini.isConnected(ctx);
    }

    static String voiceFor(boolean male) {
        return male ? VOICE_MALE : VOICE_FEMALE;
    }

    // ------------------------------------------------------------------ pure helpers (tested)

    /** TTS model ids from a models.list answer, best first. */
    static List<String> parseTtsModels(String json) {
        List<String> found = new ArrayList<String>();
        List<Object> models = MiniJson.arr(MiniJson.get(MiniJson.parse(json), "models"));
        if (models == null) {
            return found;
        }
        for (Object m : models) {
            String name = MiniJson.str(MiniJson.get(m, "name"));
            if (name == null) {
                continue;
            }
            String id = name.startsWith("models/") ? name.substring(7) : name;
            String l = id.toLowerCase(Locale.ROOT);
            if (l.startsWith("gemini") && l.contains("tts") && !found.contains(id)) {
                found.add(id);
            }
        }
        return rank(found);
    }

    /** Preferred names in order, then other flash models, then the rest (pro last). */
    static List<String> rank(List<String> ids) {
        List<String> out = new ArrayList<String>();
        for (String p : PREFERRED) {
            if (ids.contains(p)) {
                out.add(p);
            }
        }
        for (int pass = 0; pass < 2; pass++) {
            for (String id : ids) {
                boolean pro = id.contains("-pro");
                if (!out.contains(id) && (pass == 0) != pro) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    /** Models to try: the one that worked last first, at most four. */
    static List<String> chain(List<String> available, String lastGood) {
        List<String> base = available == null || available.isEmpty() ? java.util.Arrays.asList(PREFERRED) : available;
        List<String> out = new ArrayList<String>();
        if (lastGood != null && base.contains(lastGood)) {
            out.add(lastGood);
        }
        for (String m : base) {
            if (!out.contains(m) && out.size() < 4) {
                out.add(m);
            }
        }
        return out;
    }

    static String generateBody(String text, String voice) {
        return generateBody(text, voice, null, null, false);
    }

    /**
     * Builds a generateContent AUDIO payload. On Gemini 3.8+ TTS, {@code text} stays strictly verbatim and
     * accent/style lives in {@code speechMetadata.style}; on legacy 2.5/3.1 preview TTS, director's notes sit
     * above a {@code #### TRANSCRIPT} delimiter so instructions are never spoken aloud.
     */
    static String generateBody(String text, String voice, String style, String languageCode,
                               boolean legacyDirectorBlock) {
        String payloadText = (style != null && !style.isEmpty() && legacyDirectorBlock)
                ? ("### DIRECTOR'S NOTES\nStyle: " + style + "\n\n#### TRANSCRIPT\n" + text)
                : text;
        StringBuilder b = new StringBuilder(256 + payloadText.length());
        b.append("{\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":").append(MiniJson.quote(payloadText));
        if (style != null && !style.isEmpty() && !legacyDirectorBlock) {
            b.append(",\"speechMetadata\":{\"style\":").append(MiniJson.quote(style)).append('}');
        }
        b.append("}]}],\"generationConfig\":{\"responseModalities\":[\"AUDIO\"],\"speechConfig\":{");
        if (languageCode != null && !languageCode.isEmpty()) {
            b.append("\"languageCode\":").append(MiniJson.quote(languageCode)).append(',');
        }
        b.append("\"voiceConfig\":{\"prebuiltVoiceConfig\":{\"voiceName\":").append(MiniJson.quote(voice))
                .append("}}}}}");
        return b.toString();
    }

    static String interactionsBody(String model, String text, String voice) {
        return interactionsBody(model, text, voice, null);
    }

    static String interactionsBody(String model, String text, String voice, String style) {
        StringBuilder b = new StringBuilder(256 + text.length());
        b.append("{\"model\":").append(MiniJson.quote(model))
                .append(",\"input\":[{\"type\":\"user_input\",\"content\":[{\"type\":\"text\",\"text\":")
                .append(MiniJson.quote(text));
        if (style != null && !style.isEmpty()) {
            b.append(",\"annotations\":[{\"type\":\"speech_metadata\",\"style\":")
                    .append(MiniJson.quote(style)).append("}]");
        }
        b.append("}]}],\"response_format\":{\"type\":\"audio\",\"mime_type\":\"audio/wav\"},")
                .append("\"generation_config\":{\"speech_config\":[{\"voice\":").append(MiniJson.quote(voice))
                .append("}]}}");
        return b.toString();
    }

    /** Accent & delivery directive: standard Hanoi Northern Vietnamese for vi, native pronunciation for others. */
    static String styleFor(String lang) {
        String l = lang == null || lang.isEmpty() ? "vi" : lang.trim().toLowerCase(Locale.ROOT);
        if (l.equals("vi") || l.startsWith("vi-") || l.startsWith("vi_")) {
            return "Standard Northern Vietnamese (Hanoi) accent, clear six-tone articulation, warm natural broadcast "
                    + "pacing; pronounce any embedded foreign words in their authentic native accent";
        }
        return "Authentic native " + VeloLang.englishNameFor(l)
                + " accent and pronunciation, clear natural warm narration";
    }

    /** Explicit BCP-47 locale for pure single-language chunks; null when vi+en mix so Gemini code-switches freely. */
    static String speechLangCode(String text, String lang) {
        String l = lang == null || lang.isEmpty() ? "vi" : lang.trim().toLowerCase(Locale.ROOT);
        if (l.equals("vi") || l.startsWith("vi-") || l.startsWith("vi_")) {
            return VeloLang.segments(text, "vi").size() > 1 ? null : "vi-VN";
        }
        return VeloLang.bcp47For(l);
    }

    static boolean isLegacyPreviewModel(String model) {
        if (model == null) {
            return false;
        }
        String l = model.toLowerCase(Locale.ROOT);
        return l.startsWith("gemini-2.5-") || l.startsWith("gemini-3.1-");
    }

    /**
     * Audio parts of either answer shape: every object holding a long base64 "data" string (inlineData of
     * generateContent, content items of interactions), in order. Returns {mime, base64} pairs.
     */
    static List<String[]> findAudio(Object node) {
        List<String[]> out = new ArrayList<String[]>();
        collect(node, out, 0);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void collect(Object node, List<String[]> out, int depth) {
        if (node == null || depth > 12) {
            return;
        }
        if (node instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) node;
            Object d = m.get("data");
            if (d instanceof String && ((String) d).length() >= 64) {
                String mime = MiniJson.str(m.get("mimeType"));
                if (mime == null) {
                    mime = MiniJson.str(m.get("mime_type"));
                }
                out.add(new String[]{mime == null ? "" : mime, (String) d});
                return;
            }
            for (Object v : m.values()) {
                collect(v, out, depth + 1);
            }
        } else if (node instanceof List) {
            for (Object v : (List<Object>) node) {
                collect(v, out, depth + 1);
            }
        }
    }

    /** "audio/L16;codec=pcm;rate=24000" → 24000; WAV or unknown → default. */
    static int sampleRate(String mime) {
        if (mime == null) {
            return DEFAULT_RATE;
        }
        int i = mime.toLowerCase(Locale.ROOT).indexOf("rate=");
        if (i < 0) {
            return DEFAULT_RATE;
        }
        int j = i + 5;
        int k = j;
        while (k < mime.length() && Character.isDigit(mime.charAt(k))) {
            k++;
        }
        try {
            int r = Integer.parseInt(mime.substring(j, k));
            return r >= 8000 && r <= 96000 ? r : DEFAULT_RATE;
        } catch (NumberFormatException e) {
            return DEFAULT_RATE;
        }
    }

    static boolean isWav(byte[] b) {
        return b != null && b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'A' && b[10] == 'V' && b[11] == 'E';
    }

    /** 16-bit mono PCM → WAV file bytes (MediaPlayer plays WAV from memory). */
    static byte[] wav(byte[] pcm, int sampleRate) {
        int len = pcm.length & ~1;
        byte[] out = new byte[44 + len];
        putAscii(out, 0, "RIFF");
        putLe32(out, 4, 36 + len);
        putAscii(out, 8, "WAVE");
        putAscii(out, 12, "fmt ");
        putLe32(out, 16, 16);
        putLe16(out, 20, 1);
        putLe16(out, 22, 1);
        putLe32(out, 24, sampleRate);
        putLe32(out, 28, sampleRate * 2);
        putLe16(out, 32, 2);
        putLe16(out, 34, 16);
        putAscii(out, 36, "data");
        putLe32(out, 40, len);
        System.arraycopy(pcm, 0, out, 44, len);
        return out;
    }

    private static void putAscii(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) {
            b[off + i] = (byte) s.charAt(i);
        }
    }

    private static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    private static void putLe32(byte[] b, int off, int v) {
        putLe16(b, off, v);
        putLe16(b, off + 2, v >>> 16);
    }

    /** "retryDelay": "23s" inside a 429 body → 23; -1 when absent. */
    static int retryDelaySeconds(String body) {
        if (body == null) {
            return -1;
        }
        int i = body.indexOf("\"retryDelay\"");
        if (i < 0) {
            return -1;
        }
        int q = body.indexOf('"', body.indexOf(':', i) + 1);
        if (q < 0) {
            return -1;
        }
        int k = q + 1;
        int start = k;
        while (k < body.length() && Character.isDigit(body.charAt(k))) {
            k++;
        }
        if (k == start) {
            return -1;
        }
        try {
            return Integer.parseInt(body.substring(start, k));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ network

    /** WAV audio for {@code text}. Tries the TTS models in turn; quota on all of them → {@link QuotaException}. */
    static byte[] synthesize(Context ctx, String text, boolean male, Cancel cancel) throws IOException {
        return synthesize(ctx, text, VeloLang.detectLang(text, "vi"), male, cancel);
    }

    static byte[] synthesize(Context ctx, String text, String lang, boolean male, Cancel cancel) throws IOException {
        String key = VeloGemini.loadKey(ctx);
        if (key == null) {
            throw new IOException("no key");
        }
        String voice = voiceFor(male);
        String style = styleFor(lang);
        String langCode = speechLangCode(text, lang);
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<String> models = chain(models(ctx, key), p.getString(KEY_TTS_LAST_GOOD, null));
        IOException last = null;
        int minRetry = -1;
        boolean allQuota = true;
        for (String model : models) {
            if (cancel != null && cancel.isCancelled()) {
                throw new IOException("cancelled");
            }
            int[] code = new int[1];
            String[] errBody = new String[1];
            boolean legacy = isLegacyPreviewModel(model);
            String genUrl = BASE() + "models/" + model + ":generateContent";
            byte[] audio = request(genUrl, key, generateBody(text, voice, style, langCode, legacy), code, errBody);
            if (audio == null && !legacy && (code[0] == 400 || code[0] == 404)) {
                // Gemini 3.8+ Interactions API with structured speech_metadata annotation
                audio = request(BASE() + "interactions", key, interactionsBody(model, text, voice, style),
                        code, errBody);
            }
            if (audio == null && code[0] == 400) {
                // Schema fallback: plain verbatim generateContent without style metadata
                audio = request(genUrl, key, generateBody(text, voice, null, langCode, false), code, errBody);
            }
            if (audio != null) {
                p.edit().putString(KEY_TTS_LAST_GOOD, model).apply();
                return audio;
            }
            if (code[0] == 401 || code[0] == 403) {
                throw new IOException("key " + code[0]);
            }
            if (code[0] == 429) {
                int d = retryDelaySeconds(errBody[0]);
                if (d >= 0) {
                    minRetry = minRetry < 0 ? d : Math.min(minRetry, d);
                }
            } else {
                allQuota = false;
            }
            last = new IOException("HTTP " + code[0] + " " + model);
        }
        if (allQuota) {
            throw new QuotaException("quota", minRetry);
        }
        throw last != null ? last : new IOException("tts failed");
    }

    private static String BASE() {
        return VeloGemini.BASE;
    }

    private static byte[] request(String url, String key, String body, int[] codeOut, String[] errOut) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(12_000);
            c.setReadTimeout(90_000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("x-goog-api-key", key);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = c.getOutputStream()) {
                os.write(payload);
            }
            int code = c.getResponseCode();
            codeOut[0] = code;
            if (code != 200) {
                errOut[0] = VeloGemini.readAll(c.getErrorStream(), 64 * 1024);
                VeloLog.i(TAG, "tts HTTP " + code + " " + (errOut[0].length() > 300 ? errOut[0].substring(0, 300) : errOut[0]));
                return null;
            }
            String json = VeloGemini.readAll(c.getInputStream(), 40 * 1024 * 1024);
            return toWav(findAudio(MiniJson.parse(json)));
        } finally {
            c.disconnect();
        }
    }

    /** Decodes the audio parts: PCM parts are joined and wrapped as WAV; a WAV part is returned as is. */
    static byte[] toWav(List<String[]> parts) throws IOException {
        if (parts.isEmpty()) {
            throw new IOException("no audio in answer");
        }
        java.io.ByteArrayOutputStream pcm = new java.io.ByteArrayOutputStream();
        int rate = DEFAULT_RATE;
        for (String[] part : parts) {
            byte[] b;
            try {
                b = android.util.Base64.decode(part[1], android.util.Base64.DEFAULT);
            } catch (IllegalArgumentException e) {
                throw new IOException("bad audio", e);
            }
            if (isWav(b)) {
                if (parts.size() == 1) {
                    return b;
                }
                b = pcmOfWav(b);
            } else {
                rate = sampleRate(part[0]);
            }
            pcm.write(b, 0, b.length);
        }
        if (pcm.size() < 2) {
            throw new IOException("empty audio");
        }
        return wav(pcm.toByteArray(), rate);
    }

    /** The samples of a simple WAV ("data" chunk). */
    static byte[] pcmOfWav(byte[] w) {
        int i = 12;
        while (i + 8 <= w.length) {
            int size = (w[i + 4] & 0xFF) | (w[i + 5] & 0xFF) << 8 | (w[i + 6] & 0xFF) << 16 | (w[i + 7] & 0xFF) << 24;
            if (w[i] == 'd' && w[i + 1] == 'a' && w[i + 2] == 't' && w[i + 3] == 'a') {
                int n = Math.max(0, Math.min(size, w.length - i - 8));
                byte[] out = new byte[n];
                System.arraycopy(w, i + 8, out, 0, n);
                return out;
            }
            if (size < 0) {
                break;
            }
            i += 8 + size + (size & 1);
        }
        return new byte[0];
    }

    private static List<String> models(Context ctx, String key) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String s = p.getString(KEY_TTS_MODELS, "");
        if (!s.isEmpty() && System.currentTimeMillis() - p.getLong(KEY_TTS_MODELS_AT, 0L) < VeloGemini.MODELS_TTL_MS) {
            List<String> out = new ArrayList<String>();
            for (String m : s.split(",")) {
                if (!m.isEmpty()) {
                    out.add(m);
                }
            }
            return out;
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE() + "models?pageSize=200").openConnection();
            c.setConnectTimeout(10_000);
            c.setReadTimeout(20_000);
            c.setRequestProperty("x-goog-api-key", key);
            if (c.getResponseCode() == 200) {
                List<String> list = parseTtsModels(VeloGemini.readAll(c.getInputStream(), 2 * 1024 * 1024));
                if (!list.isEmpty()) {
                    StringBuilder b = new StringBuilder();
                    for (String m : list) {
                        b.append(b.length() > 0 ? "," : "").append(m);
                    }
                    p.edit().putString(KEY_TTS_MODELS, b.toString())
                            .putLong(KEY_TTS_MODELS_AT, System.currentTimeMillis()).apply();
                }
                return list;
            }
        } catch (IOException e) {
            VeloLog.w(TAG, "tts models", e);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return new ArrayList<String>();
    }
}

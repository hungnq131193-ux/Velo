package com.velo.browser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Free, unlimited, key-less Google Translate neural TTS ({@code translate_tts}, MP3 24 kHz mono) supporting
 * 50+ world languages, Vietnamese spoken-prosody normalization, clause-aware sentence packing, and
 * bit-reservoir-safe MP3/WAV silence trimming with human pause sculpting.
 */
final class VeloGoogleTts {

    private static final String TAG = "VeloGoogleTts";
    /** Google's translate_tts accepts up to 200 Unicode codepoints; 195 keeps full sentences intact safely. */
    static final int MAX_CHARS = 195;
    static final int MP3_FRAME_BYTES = 192;
    static final int MP3_FRAME_MS = 24;
    /** Extra zero-silence padding (on top of ~95 ms natural attack/decay guard frames) for each boundary kind. */
    static final int PAUSE_INLINE_MS = 0;
    static final int PAUSE_CLAUSE_MS = 96;
    static final int PAUSE_SENTENCE_MS = 240;
    static final int PAUSE_PARAGRAPH_MS = 432;
    static final int PAUSE_HEADING_MS = 528;
    /**
     * 1.2.0: translate_tts reads Vietnamese at about 4 syllables a second (measured); people read aloud at
     * about 5. Played this much faster (pitch kept), the reader's "1x" sounds like normal fluent speech.
     */
    static final float NATURAL_TEMPO = 1.2f;

    static final String[] ENDPOINTS = {
            "https://translate.googleapis.com/translate_tts?ie=UTF-8&client=gtx&tl=",
            "https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=",
            "https://clients5.google.com/translate_tts?ie=UTF-8&client=dict-chrome-ex&tl=",
    };
    private static volatile int preferredEndpoint = 0;

    private static final Pattern LEADING_BULLETS = Pattern.compile(
            "(?m)^\\s*[\\u2022\\u25AA\\u25AB\\u25B8\\u25BA\\u25C6\\u25C7\\u25CB\\u25CF\\u2192\\u21D2\\u00BB\\u203A]+\\s*");
    private static final Pattern LEADING_DIALOGUE_DASH = Pattern.compile("(?m)^\\s*[-\\u2013\\u2014]+\\s+");
    private static final Pattern MULTI_DOTS = Pattern.compile("\\.{2,}");
    private static final Pattern SPACED_NUM_RANGE = Pattern.compile("(\\d+)\\s+[-\\u2013]\\s+(\\d+)");
    private static final Pattern SPACED_DASH = Pattern.compile("\\s+[-\\u2013\\u2014]+\\s+");
    private static final Pattern DOUBLE_COMMA = Pattern.compile("([,;:])\\s*,\\s*");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("\\s+([,.;:!?\\u2026])");
    private static final Pattern MULTI_SPACE = Pattern.compile("[ \\t\\x0B\\f\\r]+");

    private static final String WB_L = "(?<![\\p{L}\\p{N}])";
    private static final String WB_R = "(?![\\p{L}\\p{N}])";
    private static final Pattern VI_PGS_TS = Pattern.compile("(?i)" + WB_L + "PGS\\.?\\s*TS\\.(?=\\s|$)");
    private static final Pattern VI_GS_TS = Pattern.compile("(?i)" + WB_L + "GS\\.?\\s*TS\\.(?=\\s|$)");
    private static final Pattern VI_PGS = Pattern.compile(WB_L + "PGS\\.(?=\\s|$)");
    private static final Pattern VI_GS = Pattern.compile(WB_L + "GS\\.(?=\\s|$)");
    private static final Pattern VI_THS = Pattern.compile(WB_L + "ThS\\.(?=\\s|$)");
    private static final Pattern VI_TS_NAME = Pattern.compile(WB_L + "TS\\.\\s+(?=\\p{Lu})");
    private static final Pattern VI_BS_NAME = Pattern.compile(WB_L + "BS\\.\\s+(?=\\p{Lu})");
    private static final Pattern VI_TPHCM = Pattern.compile("(?i)" + WB_L + "TP\\.\\s*HCM" + WB_R);
    private static final Pattern VI_TP_NAME = Pattern.compile("(?i)" + WB_L + "TP\\.\\s+(?=\\p{Lu})");
    private static final Pattern VI_DH_NAME = Pattern.compile(WB_L + "\u0110H\\s+(?=\\p{Lu})");
    private static final Pattern VI_UBND = Pattern.compile(WB_L + "UBND" + WB_R);
    private static final Pattern VI_HDND = Pattern.compile(WB_L + "H\u0110ND" + WB_R);
    private static final Pattern VI_DBQH = Pattern.compile(WB_L + "\u0110BQH" + WB_R);
    private static final Pattern VI_TAND = Pattern.compile(WB_L + "TAND" + WB_R);
    private static final Pattern VI_VKSND = Pattern.compile(WB_L + "VKSND" + WB_R);
    private static final Pattern VI_THPT = Pattern.compile(WB_L + "THPT" + WB_R);
    private static final Pattern VI_THCS = Pattern.compile(WB_L + "THCS" + WB_R);
    private static final Pattern VI_VV = Pattern.compile("(?i)" + WB_L + "v\\.v(\\.|\\u2026)+");

    static final class Piece {
        final String tl;
        final String text;
        final int pauseAfterMs;

        Piece(String tl, String text, int pauseAfterMs) {
            this.tl = tl;
            this.text = text;
            this.pauseAfterMs = pauseAfterMs;
        }
    }

    /** 1.2.1 F3: synthesized MP3 bytes together with exact per-clause media-ms timestamps for karaoke sync. */
    static final class TimedMp3 {
        final byte[] audio;
        final int[] charStart;
        final int[] charEnd;
        final int[] startMs;
        final int[] speechEndMs;

        TimedMp3(byte[] audio, int[] charStart, int[] charEnd, int[] startMs, int[] speechEndMs) {
            this.audio = audio;
            this.charStart = charStart;
            this.charEnd = charEnd;
            this.startMs = startMs;
            this.speechEndMs = speechEndMs;
        }
    }

    private VeloGoogleTts() {
    }

    /**
     * Converts raw web-page typography (bullets, abbreviations with false periods, spaced dashes, unpunctuated
     * headings) into clean spoken text so Google TTS produces human prosody and accurate pauses.
     */
    static String normalizeForSpeech(String text, String lang, boolean ensureTerminalPunct) {
        if (text == null) {
            return "";
        }
        String s = LEADING_BULLETS.matcher(text).replaceAll("");
        s = LEADING_DIALOGUE_DASH.matcher(s).replaceAll("");
        s = MULTI_DOTS.matcher(s).replaceAll("\u2026");
        boolean isVi = lang == null || lang.isEmpty() || lang.toLowerCase(Locale.ROOT).startsWith("vi");
        if (isVi) {
            s = VI_PGS_TS.matcher(s).replaceAll("Ph\u00f3 gi\u00e1o s\u01b0, Ti\u1ebfn s\u0129");
            s = VI_GS_TS.matcher(s).replaceAll("Gi\u00e1o s\u01b0, Ti\u1ebfn s\u0129");
            s = VI_PGS.matcher(s).replaceAll("Ph\u00f3 gi\u00e1o s\u01b0");
            s = VI_GS.matcher(s).replaceAll("Gi\u00e1o s\u01b0");
            s = VI_THS.matcher(s).replaceAll("Th\u1ea1c s\u0129");
            s = VI_TS_NAME.matcher(s).replaceAll("Ti\u1ebfn s\u0129 ");
            s = VI_BS_NAME.matcher(s).replaceAll("B\u00e1c s\u0129 ");
            s = VI_TPHCM.matcher(s).replaceAll("Th\u00e0nh ph\u1ed1 H\u1ed3 Ch\u00ed Minh");
            s = VI_TP_NAME.matcher(s).replaceAll("Th\u00e0nh ph\u1ed1 ");
            s = VI_DH_NAME.matcher(s).replaceAll("\u0110\u1ea1i h\u1ecdc ");
            s = VI_UBND.matcher(s).replaceAll("\u1ee6y ban nh\u00e2n d\u00e2n");
            s = VI_HDND.matcher(s).replaceAll("H\u1ed9i \u0111\u1ed3ng nh\u00e2n d\u00e2n");
            s = VI_DBQH.matcher(s).replaceAll("\u0110\u1ea1i bi\u1ec3u Qu\u1ed1c h\u1ed9i");
            s = VI_TAND.matcher(s).replaceAll("T\u00f2a \u00e1n nh\u00e2n d\u00e2n");
            s = VI_VKSND.matcher(s).replaceAll("Vi\u1ec7n ki\u1ec3m s\u00e1t nh\u00e2n d\u00e2n");
            s = VI_THPT.matcher(s).replaceAll("Trung h\u1ecdc ph\u1ed5 th\u00f4ng");
            s = VI_THCS.matcher(s).replaceAll("Trung h\u1ecdc c\u01a1 s\u1edf");
            s = VI_VV.matcher(s).replaceAll("v\u00e2n v\u00e2n.");
            s = SPACED_NUM_RANGE.matcher(s).replaceAll("$1 \u0111\u1ebfn $2");
        }
        s = SPACED_DASH.matcher(s).replaceAll(", ");
        s = DOUBLE_COMMA.matcher(s).replaceAll("$1 ");
        s = SPACE_BEFORE_PUNCT.matcher(s).replaceAll("$1");
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        if (ensureTerminalPunct && !s.isEmpty()) {
            char last = s.charAt(s.length() - 1);
            if (Character.isLetterOrDigit(last) || last == ')' || last == ']' || last == '"' || last == '\u201D') {
                s = s + ".";
            }
        }
        return s;
    }

    /** Plans prosody-normalized pieces ({@code <= MAX_CHARS}) with exact pause durations after each boundary. */
    static List<Piece> planPieces(String text, String lang, boolean paragraphEnd) {
        List<Piece> out = new ArrayList<Piece>();
        String norm = normalizeForSpeech(text, lang, paragraphEnd);
        if (norm.isEmpty()) {
            return out;
        }
        boolean headingLike = paragraphEnd && norm.length() < 90 && !hasInternalSentenceBreak(norm);
        List<String[]> segs = VeloLang.segments(norm, lang, 4);
        for (int sIdx = 0; sIdx < segs.size(); sIdx++) {
            String[] seg = segs.get(sIdx);
            String tl = VeloLang.googleTtsLang(seg[0]);
            List<String> subs = sliceToMaxChars(seg[1]);
            for (int pIdx = 0; pIdx < subs.size(); pIdx++) {
                String piece = subs.get(pIdx);
                boolean isLastOverall = (sIdx == segs.size() - 1) && (pIdx == subs.size() - 1);
                boolean isLangSwitch = (pIdx == subs.size() - 1) && (sIdx < segs.size() - 1);
                int pause;
                if (isLastOverall) {
                    if (paragraphEnd) {
                        pause = headingLike ? PAUSE_HEADING_MS : PAUSE_PARAGRAPH_MS;
                    } else {
                        pause = endsSentence(piece) ? PAUSE_SENTENCE_MS : PAUSE_CLAUSE_MS;
                    }
                } else if (isLangSwitch) {
                    pause = endsSentence(piece) ? PAUSE_SENTENCE_MS
                            : endsClause(piece) ? PAUSE_CLAUSE_MS : PAUSE_INLINE_MS;
                } else {
                    pause = endsSentence(piece) ? PAUSE_SENTENCE_MS : PAUSE_CLAUSE_MS;
                }
                out.add(new Piece(tl, piece, pause));
            }
        }
        return out;
    }

    private static List<String> sliceToMaxChars(String segText) {
        List<String> out = new ArrayList<String>();
        for (String sub : VeloReader.speechChunks(segText, MAX_CHARS)) {
            String trimmed = sub.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int pos = 0;
            while (pos < trimmed.length()) {
                int end = Math.min(trimmed.length(), pos + MAX_CHARS);
                while (end > pos + 1 && trimmed.codePointCount(pos, end) > MAX_CHARS) {
                    end--;
                }
                if (end < trimmed.length()) {
                    int sp = trimmed.lastIndexOf(' ', end);
                    if (sp > pos + 30) {
                        end = sp;
                    }
                }
                String slice = trimmed.substring(pos, end).trim();
                if (!slice.isEmpty()) {
                    out.add(slice);
                }
                pos = end;
            }
        }
        return out;
    }

    static int tailPauseForChunk(String text, boolean paragraphEnd) {
        if (!paragraphEnd) {
            return endsSentence(text == null ? "" : text.trim()) ? PAUSE_SENTENCE_MS : PAUSE_CLAUSE_MS;
        }
        String t = text == null ? "" : text.trim();
        return t.length() < 90 && !hasInternalSentenceBreak(t) ? PAUSE_HEADING_MS : PAUSE_PARAGRAPH_MS;
    }

    private static boolean hasInternalSentenceBreak(String s) {
        for (int i = 0; i + 2 < s.length(); i++) {
            char c = s.charAt(i);
            if ((c == '.' && VeloReader.isTrueSentencePeriod(s, i))
                    || ((c == '!' || c == '?' || c == '\u2026') && Character.isWhitespace(s.charAt(i + 1)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean endsSentence(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == '"' || c == '\'' || c == '\u201D' || c == '\u2019' || c == ')' || c == ']') {
                continue;
            }
            return c == '.' || c == '!' || c == '?' || c == '\u2026' || c == ';';
        }
        return false;
    }

    private static boolean endsClause(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == '"' || c == '\'' || c == '\u201D' || c == '\u2019') {
                continue;
            }
            return c == ',' || c == ':' || c == ')' || c == '\u2014' || c == '\u2013';
        }
        return false;
    }

    /**
     * Splits {@code text} into {@code {tl, piece}} pairs (each {@code <= MAX_CHARS}) ready for
     * {@code translate_tts}.
     */
    static List<String[]> pieces(String text, String lang) {
        List<Piece> planned = planPieces(text, lang, false);
        List<String[]> out = new ArrayList<String[]>(planned.size());
        for (Piece p : planned) {
            out.add(new String[]{p.tl, p.text});
        }
        return out;
    }

    /** Strips an optional ID3v2 header so concatenated CBR MP3 pieces form one continuous stream. */
    static byte[] stripId3(byte[] mp3) {
        if (mp3 == null || mp3.length < 10 || mp3[0] != 'I' || mp3[1] != 'D' || mp3[2] != '3') {
            return mp3;
        }
        int tagSize = ((mp3[6] & 0x7F) << 21) | ((mp3[7] & 0x7F) << 14)
                | ((mp3[8] & 0x7F) << 7) | (mp3[9] & 0x7F);
        int off = 10 + tagSize;
        if (off <= 0 || off >= mp3.length) {
            return mp3;
        }
        byte[] out = new byte[mp3.length - off];
        System.arraycopy(mp3, off, out, 0, out.length);
        return out;
    }

    /**
     * Trims Google's ~850 ms trailing vocoder-dither silence from a 24 kHz 64 kbps mono CBR MP3 piece
     * (keeping 2 bit-reservoir lead frames + 2 tail decay frames) and pads an exact number of 24 ms
     * zero-reservoir silence frames ({@code main_data_begin = 0}) for natural human pause timing.
     */
    static byte[] trimAndPadMp3(byte[] mp3, int extraPauseMs) {
        byte[] clean = stripId3(mp3);
        if (clean == null || clean.length < MP3_FRAME_BYTES * 6 || clean.length % MP3_FRAME_BYTES != 0
                || (clean[0] & 0xFF) != 0xFF || (clean[1] & 0xFE) != 0xF2) {
            return clean;
        }
        int n = clean.length / MP3_FRAME_BYTES;
        int first = 0;
        while (first < n && frameGlobalGain(clean, first * MP3_FRAME_BYTES) <= 130) {
            first++;
        }
        int last = n - 1;
        while (last >= first && frameGlobalGain(clean, last * MP3_FRAME_BYTES) <= 130) {
            last--;
        }
        if (first > last) {
            byte[] one = new byte[MP3_FRAME_BYTES];
            writeSilenceFrame(one, 0);
            return one;
        }
        int start = Math.max(0, first - 2);
        int end = Math.min(n, last + 3);
        int keptFrames = end - start;
        int silFrames = Math.max(0, Math.round(Math.max(0, extraPauseMs) / (float) MP3_FRAME_MS));
        byte[] out = new byte[(keptFrames + silFrames) * MP3_FRAME_BYTES];
        System.arraycopy(clean, start * MP3_FRAME_BYTES, out, 0, keptFrames * MP3_FRAME_BYTES);
        for (int s = 0; s < silFrames; s++) {
            writeSilenceFrame(out, (keptFrames + s) * MP3_FRAME_BYTES);
        }
        return out;
    }

    /** MPEG-2 Layer III mono side-info {@code global_gain} (8 bits at bit offset 30 after 4-byte frame header). */
    private static int frameGlobalGain(byte[] mp3, int frameOff) {
        return ((mp3[frameOff + 7] & 0x03) << 6) | ((mp3[frameOff + 8] & 0xFC) >>> 2);
    }

    private static void writeSilenceFrame(byte[] dst, int off) {
        dst[off] = (byte) 0xFF;
        dst[off + 1] = (byte) 0xF3;
        dst[off + 2] = (byte) 0x84;
        dst[off + 3] = (byte) 0xC4;
    }

    /** Trims leading/trailing dead PCM silence from a 16-bit mono RIFF WAV and pads {@code extraPauseMs} silence. */
    static byte[] trimAndPadWav(byte[] wav, int extraPauseMs) {
        if (!VeloGeminiTts.isWav(wav) || wav.length <= 44) {
            return wav;
        }
        int channels = (wav[22] & 0xFF) | ((wav[23] & 0xFF) << 8);
        int sampleRate = (wav[24] & 0xFF) | ((wav[25] & 0xFF) << 8)
                | ((wav[26] & 0xFF) << 16) | ((wav[27] & 0xFF) << 24);
        int bits = (wav[34] & 0xFF) | ((wav[35] & 0xFF) << 8);
        if (channels != 1 || bits != 16 || sampleRate < 8000 || sampleRate > 96000) {
            return wav;
        }
        byte[] pcm = VeloGeminiTts.pcmOfWav(wav);
        int total = pcm.length / 2;
        int first = 0;
        while (first < total && Math.abs((int) sampleAt(pcm, first)) <= 96) {
            first++;
        }
        int last = total - 1;
        while (last >= first && Math.abs((int) sampleAt(pcm, last)) <= 96) {
            last--;
        }
        if (first > last) {
            return wav;
        }
        int guard = sampleRate * 35 / 1000;
        int start = Math.max(0, first - guard);
        int end = Math.min(total, last + 1 + guard);
        int kept = end - start;
        int pad = Math.max(0, (int) ((long) sampleRate * Math.max(0, extraPauseMs) / 1000L));
        byte[] outPcm = new byte[(kept + pad) * 2];
        System.arraycopy(pcm, start * 2, outPcm, 0, kept * 2);
        return VeloGeminiTts.wav(outPcm, sampleRate);
    }

    private static short sampleAt(byte[] pcm, int idx) {
        int b = idx * 2;
        return (short) ((pcm[b] & 0xFF) | (pcm[b + 1] << 8));
    }

    static byte[] synthesize(String text, String lang, VeloGeminiTts.Cancel cancel) throws IOException {
        return synthesize(text, lang, false, cancel);
    }

    static byte[] synthesize(String text, String lang, boolean paragraphEnd,
                             VeloGeminiTts.Cancel cancel) throws IOException {
        return synthesizeFromEndpoints(text, lang, paragraphEnd, ENDPOINTS, cancel);
    }

    static byte[] synthesizeFromEndpoints(String text, String lang, String[] endpoints,
                                          VeloGeminiTts.Cancel cancel) throws IOException {
        return synthesizeFromEndpoints(text, lang, false, endpoints, cancel);
    }

    /** 1.2.1 R6: silence frames inside translate_tts MP3 are played at NATURAL_TEMPO, so pad proportionally. */
    static int tempoCompensatedPauseMs(int pauseMs, float tempo) {
        if (pauseMs <= 0) {
            return 0;
        }
        float t = tempo <= 0f ? 1f : tempo;
        return Math.round(pauseMs * t);
    }

    static byte[] synthesizeFromEndpoints(String text, String lang, boolean paragraphEnd, String[] endpoints,
                                          VeloGeminiTts.Cancel cancel) throws IOException {
        List<Piece> pcs = planPieces(text, lang, paragraphEnd);
        if (pcs.isEmpty()) {
            return new byte[0];
        }
        ByteArrayOutputStream joined = new ByteArrayOutputStream(49152);
        for (Piece p : pcs) {
            if (cancel != null && cancel.isCancelled()) {
                throw new IOException("cancelled");
            }
            byte[] part = fetchOne(p.tl, p.text, endpoints);
            byte[] sculpted = trimAndPadMp3(part, tempoCompensatedPauseMs(p.pauseAfterMs, NATURAL_TEMPO));
            joined.write(sculpted, 0, sculpted.length);
        }
        if (joined.size() < 32 && endpoints == ENDPOINTS) {
            throw new IOException("empty mp3");
        }
        return joined.toByteArray();
    }

    /**
     * 1.2.1 F3: synthesizes {@code chunkText} (located at {@code baseCharStart} in its paragraph) clause by
     * clause so every clause/sentence records its exact original character span AND exact MP3 frame timestamps.
     */
    static TimedMp3 synthesizeTimed(String chunkText, int baseCharStart, String lang, boolean paragraphEnd,
                                    VeloGeminiTts.Cancel cancel) throws IOException {
        List<int[]> rawSpans = splitRawClauseSpans(chunkText, 150);
        if (rawSpans.isEmpty()) {
            return new TimedMp3(new byte[0], new int[0], new int[0], new int[0], new int[0]);
        }
        ByteArrayOutputStream joined = new ByteArrayOutputStream(49152);
        List<Integer> c0 = new ArrayList<Integer>(rawSpans.size());
        List<Integer> c1 = new ArrayList<Integer>(rawSpans.size());
        List<Integer> t0 = new ArrayList<Integer>(rawSpans.size());
        List<Integer> t1 = new ArrayList<Integer>(rawSpans.size());

        for (int idx = 0; idx < rawSpans.size(); idx++) {
            int[] sp = rawSpans.get(idx);
            boolean lastSpan = idx == rawSpans.size() - 1;
            String subRaw = chunkText.substring(sp[0], sp[1]);
            List<Piece> pcs = planPieces(subRaw, lang, lastSpan && paragraphEnd);
            if (pcs.isEmpty()) {
                continue;
            }
            int spanStartMs = (joined.size() / MP3_FRAME_BYTES) * MP3_FRAME_MS + 36;
            int spanSpeechEndMs = spanStartMs + 60;
            for (int pIdx = 0; pIdx < pcs.size(); pIdx++) {
                if (cancel != null && cancel.isCancelled()) {
                    throw new IOException("cancelled");
                }
                Piece p = pcs.get(pIdx);
                byte[] part = fetchOne(p.tl, p.text, ENDPOINTS);
                int compPause = tempoCompensatedPauseMs(p.pauseAfterMs, NATURAL_TEMPO);
                int silFrames = Math.max(0, Math.round(Math.max(0, compPause) / (float) MP3_FRAME_MS));
                byte[] sculpted = trimAndPadMp3(part, compPause);
                joined.write(sculpted, 0, sculpted.length);
                int afterMs = (joined.size() / MP3_FRAME_BYTES) * MP3_FRAME_MS;
                spanSpeechEndMs = Math.max(spanStartMs + 48, afterMs - silFrames * MP3_FRAME_MS - 24);
            }
            c0.add(baseCharStart + sp[0]);
            c1.add(baseCharStart + sp[1]);
            t0.add(spanStartMs);
            t1.add(spanSpeechEndMs);
        }
        if (joined.size() < 32) {
            throw new IOException("empty mp3");
        }
        int n = c0.size();
        int[] a0 = new int[n], a1 = new int[n], s0 = new int[n], s1 = new int[n];
        for (int i = 0; i < n; i++) {
            a0[i] = c0.get(i);
            a1[i] = c1.get(i);
            s0[i] = t0.get(i);
            s1[i] = t1.get(i);
        }
        return new TimedMp3(joined.toByteArray(), a0, a1, s0, s1);
    }

    /** Splits raw {@code text} into lossless {@code [start, end)} clause/sentence spans without altering text. */
    static List<int[]> splitRawClauseSpans(String text, int maxSpanChars) {
        List<int[]> out = new ArrayList<int[]>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        int len = text.length();
        int start = 0;
        while (start < len && Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        int i = start;
        while (i < len) {
            char c = text.charAt(i);
            boolean sentBreak = false;
            boolean clauseBreak = false;
            if (c == '\n') {
                sentBreak = true;
            } else if ((c == '!' || c == '?' || c == '\u2026') && (i + 1 >= len || Character.isWhitespace(text.charAt(i + 1))
                    || text.charAt(i + 1) == '"' || text.charAt(i + 1) == '\u201D' || text.charAt(i + 1) == ')')) {
                sentBreak = true;
            } else if (c == '.' && VeloReader.isTrueSentencePeriod(text, i)) {
                sentBreak = true;
            } else if ((c == ',' || c == ';' || c == ':') && i - start >= 18
                    && i + 1 < len && Character.isWhitespace(text.charAt(i + 1))) {
                clauseBreak = true;
            } else if ((c == '-' || c == '\u2013' || c == '\u2014') && i - start >= 18 && i > 0
                    && Character.isWhitespace(text.charAt(i - 1))
                    && i + 1 < len && Character.isWhitespace(text.charAt(i + 1))) {
                clauseBreak = true;
            }
            if (sentBreak || clauseBreak || (i - start >= maxSpanChars && Character.isWhitespace(c))) {
                int end = i + 1;
                while (end < len && (text.charAt(end) == '"' || text.charAt(end) == '\u201D'
                        || text.charAt(end) == '\'' || text.charAt(end) == '\u2019' || text.charAt(end) == ')')) {
                    end++;
                }
                int trimEnd = end;
                while (trimEnd > start && Character.isWhitespace(text.charAt(trimEnd - 1))) {
                    trimEnd--;
                }
                if (trimEnd > start) {
                    out.add(new int[]{start, trimEnd});
                }
                start = end;
                while (start < len && Character.isWhitespace(text.charAt(start))) {
                    start++;
                }
                i = start;
                continue;
            }
            i++;
        }
        int trimEnd = len;
        while (trimEnd > start && Character.isWhitespace(text.charAt(trimEnd - 1))) {
            trimEnd--;
        }
        if (trimEnd > start) {
            out.add(new int[]{start, trimEnd});
        }
        return out;
    }

    private static byte[] fetchOne(String tl, String text, String[] endpoints) throws IOException {
        String q = URLEncoder.encode(text, "UTF-8");
        String tlEnc = URLEncoder.encode(tl, "UTF-8");
        IOException last = null;
        int start = Math.max(0, preferredEndpoint) % endpoints.length;
        for (int k = 0; k < endpoints.length; k++) {
            int idx = (start + k) % endpoints.length;
            String url = endpoints[idx] + tlEnc + "&q=" + q;
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            try {
                c.setInstanceFollowRedirects(true);
                c.setConnectTimeout(8_000);
                c.setReadTimeout(15_000);
                c.setRequestProperty("User-Agent", VeloTranslator.DEFAULT_UA);
                int code = c.getResponseCode();
                if (code == 200) {
                    try (InputStream in = c.getInputStream()) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream(24576);
                        byte[] buf = new byte[8192];
                        int r;
                        while ((r = in.read(buf)) != -1) {
                            bos.write(buf, 0, r);
                            if (bos.size() > 4 * 1024 * 1024) {
                                throw new IOException("tts response too large");
                            }
                        }
                        byte[] data = bos.toByteArray();
                        if (data.length > 0) {
                            if (endpoints == ENDPOINTS) {
                                preferredEndpoint = idx;
                            }
                            return data;
                        }
                    }
                }
                last = new IOException("Google TTS HTTP " + code);
            } catch (IOException e) {
                VeloLog.w(TAG, "endpoint " + idx + " failed", e);
                last = e;
            } finally {
                c.disconnect();
            }
        }
        throw last != null ? last : new IOException("Google TTS unavailable");
    }
}

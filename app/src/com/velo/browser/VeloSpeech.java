package com.velo.browser;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads a list of paragraphs aloud. With a Gemini key ({@link VeloGeminiTts}) the text is synthesized one
 * chunk at a time, at most {@link #PREFETCH} chunk ahead of the one playing, on a single background thread and
 * played with MediaPlayer; the next chunk's player is prepared while the current one plays, so chunks follow
 * without a gap. Without a key, when the free quota runs out or offline, the phone reads with the offline
 * Google voice (Speech Services by Google when installed): sentence by sentence, Vietnamese and English
 * phrases each with their own voice ({@link VeloLang#segments}).
 *
 * <p>All public methods and listener callbacks run on the main thread.
 */
public final class VeloSpeech {

    private static final String TAG = "VeloSpeech";
    static final int PREFETCH = 1;
    static final int GOOGLE_PREFETCH = 2;
    /** Gemini chunk sizes: one short sentence first so the voice starts quickly, then large pieces. */
    static final int[] GEMINI_SIZES = {160, 600, 1500, 2500};
    /** Free unlimited Google TTS chunk sizes: fast 1-sentence start, then full paragraphs / sentence groups. */
    static final int[] GOOGLE_SIZES = {195, 560};
    /** Offline voice: sentence-sized chunks (resume point, language switch per sentence). */
    static final int SYSTEM_CHUNK_CHARS = 400;
    static final String GOOGLE_TTS = "com.google.android.tts";
    /** After the Gemini quota ran out, reading goes offline at once until this time (ms). */
    private static volatile long geminiCooldownUntil;
    /** A rate-limit pause shorter than this is waited out (audio already prepared keeps playing). */
    static final int MAX_QUOTA_WAIT_S = 35;

    public interface Listener {
        /** Paragraph {@code index} started playing. */
        void onItemStart(int index);

        /**
         * 1.2.1 F3: sentence range {@code [sentStart, sentEnd)} and estimated spoken word range
         * {@code [wordStart, wordEnd)} inside paragraph {@code index}.
         */
        default void onProgress(int index, int sentStart, int sentEnd, int wordStart, int wordEnd) {
        }

        /** Reading reached the end (or failed for good). */
        void onFinished();

        /** The natural voice was unavailable; {@code message} is shown once. */
        void onNotice(String message);
    }

    /**
     * 1.2.1 F3: acoustic / MP3 frame timeline for clauses inside one {@link Chunk}. Keeps karaoke locked to
     * each clause's real audio timestamps (and WAV cumulative voiced energy) so multi-sentence chunks never drift.
     */
    static final class ChunkTimeline {
        final int[] charStart;
        final int[] charEnd;
        final int[] startMs;
        final int[] speechEndMs;
        final float[] voicedCum; // optional 20 ms cumulative voiced energy curve (WAV)

        ChunkTimeline(int[] charStart, int[] charEnd, int[] startMs, int[] speechEndMs) {
            this(charStart, charEnd, startMs, speechEndMs, null);
        }

        ChunkTimeline(int[] charStart, int[] charEnd, int[] startMs, int[] speechEndMs, float[] voicedCum) {
            this.charStart = charStart;
            this.charEnd = charEnd;
            this.startMs = startMs;
            this.speechEndMs = speechEndMs;
            this.voicedCum = voicedCum;
        }

        int count() {
            return charStart != null ? charStart.length : 0;
        }

        float fractionInWindow(int posMs, int sMs, int eMs) {
            if (eMs <= sMs) {
                return 0f;
            }
            if (posMs <= sMs) {
                return 0f;
            }
            if (posMs >= eMs) {
                return 0.9999f;
            }
            if (voicedCum != null && voicedCum.length > 2) {
                float v0 = sampleVoiced(sMs);
                float v1 = sampleVoiced(eMs);
                if (v1 - v0 > 0.01f) {
                    float vp = sampleVoiced(posMs);
                    return Math.max(0f, Math.min(0.9999f, (vp - v0) / (v1 - v0)));
                }
            }
            return Math.max(0f, Math.min(0.9999f, (posMs - sMs) / (float) (eMs - sMs)));
        }

        private float sampleVoiced(int ms) {
            float f = Math.max(0f, Math.min(voicedCum.length - 1f, ms / 20f));
            int i0 = (int) f;
            int i1 = Math.min(voicedCum.length - 1, i0 + 1);
            float t = f - i0;
            return voicedCum[i0] + (voicedCum[i1] - voicedCum[i0]) * t;
        }
    }

    /** One synthesized piece: which paragraph it belongs to, its text, span in paragraph and language. */
    static final class Chunk {
        final int item;
        final String text;
        final int charStart;
        final int charEnd;
        String lang = "vi";
        boolean paragraphEnd = true;
        /** 1.2.0: playback tempo that makes this chunk's voice sound like natural speech at "1x". */
        volatile float tempo = 1f;
        /** 1.2.1 F3: trailing silence padded onto this chunk (ms), excluded from word-progress timing. */
        volatile int tailPauseMs = 240;
        /** 1.2.1 F3: exact clause-by-clause timestamps measured from MP3 frames or WAV PCM pauses. */
        volatile ChunkTimeline timeline;
        volatile byte[] audio;
        volatile boolean singleFemaleFallback;
        volatile boolean failed;

        Chunk(int item, String text) {
            this(item, text, 0, text != null ? text.length() : 0);
        }

        Chunk(int item, String text, int charStart, int charEnd) {
            this.item = item;
            this.text = text;
            this.charStart = Math.max(0, charStart);
            this.charEnd = Math.max(this.charStart, charEnd);
        }
    }

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile long session;
    private List<String> sourceItems = new ArrayList<String>();
    private List<Chunk> chunks = new ArrayList<Chunk>();
    private volatile int playIndex;
    private MediaPlayer player;
    /** Player for chunk {@code playIndex + 1}, prepared ahead while the current one plays. */
    private MediaPlayer nextPlayer;
    private boolean nextPrepared;
    private boolean useSystem;
    private boolean paused;
    private boolean karaokeEnabled = true;
    private int lastEmitItem = -1, lastEmitS0 = -1, lastEmitS1 = -1, lastEmitW0 = -1, lastEmitW1 = -1;
    // Offline TextToSpeech per-utterance metadata (utteranceId -> {segCharStart, segCharEnd, spokenLen, estDurMs})
    private final java.util.Map<String, int[]> sysSegMeta =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, int[]>());
    private volatile String activeSysId;
    private volatile long activeSysStartMs;
    private volatile boolean activeSysSawRange;

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (released || paused || !karaokeEnabled) {
                return;
            }
            if (useSystem) {
                String uid = activeSysId;
                int[] meta = uid != null ? sysSegMeta.get(uid) : null;
                int[] p = uid != null ? parseId(uid, session) : null;
                if (meta != null && p != null && !activeSysSawRange && p[0] >= 0 && p[0] < chunks.size()) {
                    long elapsed = Math.max(0L, android.os.SystemClock.uptimeMillis() - activeSysStartMs - 45L);
                    float frac = meta[3] > 0 ? Math.max(0f, Math.min(0.999f, elapsed / (float) meta[3])) : 0f;
                    emitSpanProgress(chunks.get(p[0]), meta[0], meta[1], frac);
                }
                main.postDelayed(this, 50L);
                return;
            }
            if (player == null) {
                return;
            }
            int pi = playIndex;
            if (pi < 0 || pi >= chunks.size()) {
                return;
            }
            Chunk c = chunks.get(pi);
            int pos = 0;
            int dur = 0;
            try {
                dur = player.getDuration();
                // Compensate ~65 ms AudioTrack hardware output buffer so visual word never jumps ahead of speaker
                pos = Math.max(0, player.getCurrentPosition() - 65);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "karaoke position", e);
            }
            emitTimedProgress(c, pos, dur);
            main.postDelayed(this, 40L);
        }
    };
    private boolean male;
    private float speed = 1f;
    private float pitch = 1f;
    private String pageLang = "vi";
    private boolean gemini;
    private boolean googleFree;
    private volatile String failNotice;
    private String systemLangSet;

    private TextToSpeech tts;
    private boolean ttsReady;
    private boolean ttsInitStarted;
    private Runnable afterTtsInit;
    private boolean released;
    private boolean langNoticeShown;

    private final Object netTtsLock = new Object();
    private TextToSpeech netTts;
    private volatile boolean netTtsReady;
    private volatile boolean netTtsUnavailable;
    private java.util.concurrent.CountDownLatch netInitLatch;
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CountDownLatch> netLatches =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CountDownLatch>();
    private final java.util.Set<String> netFailedIds =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    private final java.util.concurrent.atomic.AtomicInteger netSeq = new java.util.concurrent.atomic.AtomicInteger();

    public VeloSpeech(Context ctx, Listener listener) {
        this.app = ctx.getApplicationContext();
        this.listener = listener;
    }

    // ------------------------------------------------------------------ pure helpers (tested)

    static List<Chunk> plan(List<String> items, int startIndex, int firstMax, int max) {
        return plan(items, startIndex, new int[]{firstMax, max});
    }

    static List<Chunk> plan(List<String> items, int startIndex, int firstMax, int secondMax, int max) {
        return plan(items, startIndex, new int[]{firstMax, secondMax, max});
    }

    /**
     * Splits paragraphs into speech chunks: chunk k is at most {@code sizes[k]} characters (one sentence where
     * possible), the last size repeating. Chunks never span paragraphs.
     */
    static List<Chunk> plan(List<String> items, int startIndex, int[] sizes) {
        List<Chunk> out = new ArrayList<Chunk>();
        int lastSize = sizes[sizes.length - 1];
        for (int i = Math.max(0, startIndex); items != null && i < items.size(); i++) {
            String raw = items.get(i);
            if (raw == null || raw.trim().isEmpty()) {
                continue;
            }
            int cursor = 0;
            String rest = raw.trim();
            while (!rest.isEmpty()) {
                int limit = out.size() < sizes.length ? sizes[out.size()] : lastSize;
                List<String> head = VeloReader.speechChunks(rest, limit);
                if (head.isEmpty()) {
                    break;
                }
                if (out.size() >= sizes.length - 1) {
                    // from here every piece has the final size: split the remainder at once
                    for (String p : head) {
                        if (!p.trim().isEmpty()) {
                            int[] sp = locateChunkSpan(raw, p, cursor);
                            cursor = sp[1];
                            out.add(new Chunk(i, p, sp[0], sp[1]));
                        }
                    }
                    break;
                }
                String piece = head.get(0);
                if (!piece.trim().isEmpty()) {
                    int[] sp = locateChunkSpan(raw, piece, cursor);
                    cursor = sp[1];
                    out.add(new Chunk(i, piece, sp[0], sp[1]));
                }
                StringBuilder sb = new StringBuilder();
                for (int k = 1; k < head.size(); k++) {
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append(head.get(k));
                }
                rest = sb.toString().trim();
            }
        }
        markParagraphEnds(out);
        return out;
    }

    /** 1.2.1 F3: locates {@code piece} inside {@code paragraph} at or after {@code fromOffset}. */
    static int[] locateChunkSpan(String paragraph, String piece, int fromOffset) {
        if (paragraph == null || paragraph.isEmpty() || piece == null || piece.isEmpty()) {
            return new int[]{0, 0};
        }
        int from = Math.max(0, Math.min(fromOffset, paragraph.length()));
        int direct = paragraph.indexOf(piece, from);
        if (direct >= 0) {
            return new int[]{direct, direct + piece.length()};
        }
        // Fallback when whitespace inside piece was collapsed across newlines/tabs
        int pIdx = from;
        while (pIdx < paragraph.length() && Character.isWhitespace(paragraph.charAt(pIdx))) {
            pIdx++;
        }
        int start = pIdx;
        int k = 0;
        while (k < piece.length() && pIdx < paragraph.length()) {
            char pc = piece.charAt(k);
            if (Character.isWhitespace(pc)) {
                while (k < piece.length() && Character.isWhitespace(piece.charAt(k))) {
                    k++;
                }
                while (pIdx < paragraph.length() && Character.isWhitespace(paragraph.charAt(pIdx))) {
                    pIdx++;
                }
                continue;
            }
            if (paragraph.charAt(pIdx) == pc) {
                if (k == 0) {
                    start = pIdx;
                }
                k++;
                pIdx++;
            } else {
                pIdx++;
            }
        }
        int end = Math.max(start, Math.min(paragraph.length(), pIdx));
        return new int[]{Math.min(start, end), end};
    }

    /**
     * 1.2.1 F3: estimates spoken syllable weight (~10 units per Vietnamese/English syllable) for {@code rawToken},
     * accounting for Vietnamese abbreviations (TP.HCM, UBND, PGS.TS....) and spoken digits (2026, 1.500.000, %).
     */
    static int spokenSyllableWeight(String rawToken, String lang) {
        if (rawToken == null || rawToken.isEmpty()) {
            return 10;
        }
        String norm = VeloGoogleTts.normalizeForSpeech(rawToken, lang, false);
        if (norm.isEmpty()) {
            norm = rawToken;
        }
        boolean isVi = lang == null || lang.isEmpty() || lang.toLowerCase(Locale.ROOT).startsWith("vi");
        int total = 0;
        int i = 0;
        int n = norm.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(norm.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            int t0 = i;
            while (i < n && !Character.isWhitespace(norm.charAt(i))) {
                i++;
            }
            String tok = norm.substring(t0, i);
            int digits = 0;
            int nonZeroDigits = 0;
            int letters = 0;
            int cjk = 0;
            int slashes = 0;
            boolean hasPercent = false;
            for (int k = 0; k < tok.length(); k++) {
                char ch = tok.charAt(k);
                if (Character.isDigit(ch)) {
                    digits++;
                    if (ch != '0') {
                        nonZeroDigits++;
                    }
                } else if (Character.isLetter(ch)) {
                    if (ch >= 0x2E80 && ch <= 0x9FFF) {
                        cjk++;
                    } else {
                        letters++;
                    }
                } else if (ch == '%') {
                    hasPercent = true;
                } else if (ch == '/' && digits > 0) {
                    slashes++;
                }
            }
            if (digits > 0) {
                // Spoken numbers: e.g. "2026" (~6-7 syllables), "1.500.000" ("một triệu năm trăm nghìn" ~5 syllables)
                int numSyl = Math.min(digits * 2, Math.max(1, nonZeroDigits * 2 + (digits >= 4 ? 2 : 0) + (digits >= 7 ? 1 : 0)));
                total += numSyl * 11 + slashes * 12;
            }
            if (hasPercent) {
                total += 22; // "phần trăm" / "percent"
            }
            if (cjk > 0) {
                total += cjk * 11;
            }
            if (letters > 0) {
                if (isVi && letters <= 7) {
                    // Isochronous monosyllabic Vietnamese rhythm (~1 syllable per space-delimited word)
                    total += 10 + Math.min(4, letters / 2);
                } else {
                    total += Math.max(1, countLatinSyllables(tok)) * 10 + 1;
                }
            }
        }
        return Math.max(10, total);
    }

    private static int countLatinSyllables(String word) {
        int syl = 0;
        boolean prevVowel = false;
        for (int i = 0; i < word.length(); i++) {
            char c = Character.toLowerCase(word.charAt(i));
            boolean v = "aeiouy\u00e0\u00e1\u1ea3\u00e3\u1ea1\u0103\u1eb1\u1eaf\u1eb3\u1eb5\u1eb7\u00e2\u1ea7\u1ea5\u1ea9\u1eab\u1ead"
                    .indexOf(c) >= 0
                    || "\u00e8\u00e9\u1ebb\u1ebd\u1eb9\u00ea\u1ec1\u1ebf\u1ec3\u1ec5\u1ec7\u00ec\u00ed\u1ec9\u0129\u1ecb"
                    .indexOf(c) >= 0
                    || "\u00f2\u00f3\u1ecf\u00f5\u1ecd\u00f4\u1ed3\u1ed1\u1ed5\u1ed7\u1ed9\u01a1\u1edd\u1edb\u1edf\u1ee1\u1ee3"
                    .indexOf(c) >= 0
                    || "\u00f9\u00fa\u1ee7\u0169\u1ee5\u01b0\u1eeb\u1ee9\u1eed\u1eef\u1ef1\u1ef3\u00fd\u1ef7\u1ef9\u1ef5"
                    .indexOf(c) >= 0;
            if (v && !prevVowel) {
                syl++;
            }
            prevVowel = v;
        }
        if (syl > 1 && Character.toLowerCase(word.charAt(word.length() - 1)) == 'e') {
            syl--;
        }
        return Math.max(1, syl);
    }

    static int[] wordSpanAt(String text, int sentStart, int sentEnd, float fraction) {
        return wordSpanAt(text, sentStart, sentEnd, fraction, "vi");
    }

    /**
     * 1.2.1 F3: estimates which word {@code [wordStart, wordEnd)} inside {@code [sentStart, sentEnd)} is being
     * spoken at normalized progress {@code fraction} (0..1), weighting spoken syllables, numbers & abbreviations.
     */
    static int[] wordSpanAt(String text, int sentStart, int sentEnd, float fraction, String lang) {
        if (text == null || text.isEmpty()) {
            return new int[]{0, 0};
        }
        int s0 = Math.max(0, Math.min(sentStart, text.length()));
        int s1 = Math.max(s0, Math.min(sentEnd, text.length()));
        if (s0 >= s1) {
            return new int[]{s0, s1};
        }
        float f = Float.isNaN(fraction) ? 0f : Math.max(0f, Math.min(0.9999f, fraction));
        int count = 0;
        int i = s0;
        while (i < s1) {
            while (i < s1 && (Character.isWhitespace(text.charAt(i)) || isLeadPunct(text.charAt(i)))) {
                i++;
            }
            if (i >= s1) {
                break;
            }
            while (i < s1 && !Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            count++;
        }
        if (count == 0) {
            return new int[]{s0, s1};
        }
        int[] ws = new int[count];
        int[] we = new int[count];
        float[] weights = new float[count];
        float total = 0f;
        int idx = 0;
        i = s0;
        while (i < s1 && idx < count) {
            while (i < s1 && (Character.isWhitespace(text.charAt(i)) || isLeadPunct(text.charAt(i)))) {
                i++;
            }
            if (i >= s1) {
                break;
            }
            int w0 = i;
            while (i < s1 && !Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            int rawEnd = i;
            float bonus = 0f;
            int w1 = rawEnd;
            while (w1 > w0 && isTrailPunct(text.charAt(w1 - 1))) {
                char tc = text.charAt(w1 - 1);
                if (tc == ',' || tc == ';' || tc == ':' || tc == '\u2013' || tc == '\u2014') {
                    bonus = Math.max(bonus, 8f);
                } else if (tc == '.' || tc == '!' || tc == '?' || tc == '\u2026') {
                    bonus = Math.max(bonus, 12f);
                }
                w1--;
            }
            if (w1 <= w0) {
                w1 = rawEnd;
            }
            ws[idx] = w0;
            we[idx] = w1;
            float w = spokenSyllableWeight(text.substring(w0, w1), lang) + bonus;
            weights[idx] = w;
            total += w;
            idx++;
        }
        if (idx == 0 || total <= 0f) {
            return new int[]{s0, s1};
        }
        float target = f * total;
        float acc = 0f;
        for (int k = 0; k < idx; k++) {
            acc += weights[k];
            if (target <= acc || k == idx - 1) {
                return new int[]{ws[k], we[k]};
            }
        }
        return new int[]{ws[idx - 1], we[idx - 1]};
    }

    /**
     * 1.2.1 F3: resolves the single active sentence {@code [sentStart, sentEnd)} and active word
     * {@code [wordStart, wordEnd)} inside {@code paragraph} for {@code chunk} at {@code mediaPosMs}.
     */
    static int[] resolveKaraokeSpans(String paragraph, Chunk c, int mediaPosMs, int mediaDurMs) {
        if (paragraph == null || paragraph.isEmpty() || c == null) {
            return new int[]{0, 0, 0, 0};
        }
        int c0 = Math.max(0, Math.min(c.charStart, paragraph.length()));
        int c1 = Math.max(c0, Math.min(c.charEnd, paragraph.length()));
        if (c1 <= c0) {
            c0 = 0;
            c1 = paragraph.length();
        }
        ChunkTimeline tl = c.timeline;
        if (tl != null && tl.count() > 0) {
            int n = tl.count();
            int k = 0;
            while (k + 1 < n && mediaPosMs >= tl.startMs[k + 1]) {
                k++;
            }
            int cl0 = Math.max(c0, Math.min(tl.charStart[k], c1));
            int cl1 = Math.max(cl0, Math.min(tl.charEnd[k], c1));
            float frac = tl.fractionInWindow(mediaPosMs, tl.startMs[k], tl.speechEndMs[k]);
            int[] sent = sentenceBoundsAround(paragraph, c0, c1, cl0, cl1);
            int[] word = wordSpanAt(paragraph, cl0, cl1, frac, c.lang);
            return new int[]{sent[0], sent[1], word[0], word[1]};
        }
        int spoken = Math.max(120, mediaDurMs - Math.min(mediaDurMs / 2, c.tailPauseMs));
        float frac = mediaDurMs > 0 ? Math.max(0f, Math.min(0.9999f, mediaPosMs / (float) spoken)) : 0f;
        int[] word = wordSpanAt(paragraph, c0, c1, frac, c.lang);
        int[] sent = sentenceBoundsAround(paragraph, c0, c1, word[0], word[1]);
        return new int[]{sent[0], sent[1], word[0], word[1]};
    }

    /** Finds the single sentence inside {@code [bound0, bound1)} enclosing {@code [focus0, focus1)}. */
    static int[] sentenceBoundsAround(String text, int bound0, int bound1, int focus0, int focus1) {
        int s0 = bound0;
        for (int i = Math.min(focus0, bound1) - 1; i >= bound0; i--) {
            if (isSentenceTerminatorAt(text, i, bound1)) {
                s0 = i + 1;
                while (s0 < focus0 && (text.charAt(s0) == '"' || text.charAt(s0) == '\u201D'
                        || text.charAt(s0) == '\'' || text.charAt(s0) == '\u2019' || text.charAt(s0) == ')'
                        || Character.isWhitespace(text.charAt(s0)))) {
                    s0++;
                }
                break;
            }
        }
        int s1 = bound1;
        for (int i = Math.max(s0, focus1 - 1); i < bound1; i++) {
            if (isSentenceTerminatorAt(text, i, bound1)) {
                s1 = i + 1;
                while (s1 < bound1 && (text.charAt(s1) == '"' || text.charAt(s1) == '\u201D'
                        || text.charAt(s1) == '\'' || text.charAt(s1) == '\u2019' || text.charAt(s1) == ')')) {
                    s1++;
                }
                break;
            }
        }
        while (s0 < s1 && Character.isWhitespace(text.charAt(s0))) {
            s0++;
        }
        while (s1 > s0 && Character.isWhitespace(text.charAt(s1 - 1))) {
            s1--;
        }
        return s1 > s0 ? new int[]{s0, s1} : new int[]{bound0, bound1};
    }

    private static boolean isSentenceTerminatorAt(String text, int idx, int bound1) {
        char ch = text.charAt(idx);
        if (ch == '\n') {
            return true;
        }
        if (ch == '!' || ch == '?' || ch == '\u2026') {
            return idx + 1 >= bound1 || Character.isWhitespace(text.charAt(idx + 1))
                    || text.charAt(idx + 1) == '"' || text.charAt(idx + 1) == '\u201D' || text.charAt(idx + 1) == ')';
        }
        return ch == '.' && VeloReader.isTrueSentencePeriod(text, idx);
    }

    /**
     * 1.2.1 F3: analyzes a 16-bit mono PCM WAV (Gemini TTS or Google WaveNet), extracts its 20 ms vocal
     * energy envelope, detects real acoustic pause valleys, and aligns every clause in {@code chunk} to them.
     */
    static ChunkTimeline buildWavTimeline(String paragraph, Chunk chunk, byte[] wav, String lang) {
        if (chunk == null || !VeloGeminiTts.isWav(wav) || wav.length <= 44) {
            return null;
        }
        int channels = (wav[22] & 0xFF) | ((wav[23] & 0xFF) << 8);
        int sampleRate = (wav[24] & 0xFF) | ((wav[25] & 0xFF) << 8)
                | ((wav[26] & 0xFF) << 16) | ((wav[27] & 0xFF) << 24);
        int bits = (wav[34] & 0xFF) | ((wav[35] & 0xFF) << 8);
        if (channels != 1 || bits != 16 || sampleRate < 8000 || sampleRate > 96000) {
            return null;
        }
        byte[] pcm = VeloGeminiTts.pcmOfWav(wav);
        int totalSamples = pcm.length / 2;
        int win = Math.max(1, sampleRate * 20 / 1000); // 20 ms frame
        int nFrames = totalSamples / win;
        if (nFrames < 4) {
            return null;
        }
        int[] env = new int[nFrames];
        int maxEnv = 0;
        for (int f = 0; f < nFrames; f++) {
            long sum = 0L;
            int base = f * win;
            for (int s = 0; s < win; s += 2) {
                int b = (base + s) * 2;
                short val = (short) ((pcm[b] & 0xFF) | (pcm[b + 1] << 8));
                sum += Math.abs((int) val);
            }
            int avg = (int) (sum / Math.max(1, win / 2));
            env[f] = avg;
            if (avg > maxEnv) {
                maxEnv = avg;
            }
        }
        int thresh = Math.max(110, maxEnv / 11);
        int firstVoice = 0;
        while (firstVoice < nFrames - 1 && env[firstVoice] <= thresh) {
            firstVoice++;
        }
        int lastVoice = nFrames - 1;
        while (lastVoice > firstVoice && env[lastVoice] <= thresh) {
            lastVoice--;
        }
        float[] voicedCum = new float[nFrames + 1];
        for (int f = 0; f < nFrames; f++) {
            float gain = env[f] > thresh ? Math.min(1.4f, 0.45f + env[f] / (float) Math.max(1, maxEnv)) : 0.03f;
            voicedCum[f + 1] = voicedCum[f] + gain;
        }
        List<int[]> clauses = VeloGoogleTts.splitRawClauseSpans(chunk.text, 220);
        if (clauses.isEmpty()) {
            return null;
        }
        int m = clauses.size();
        int[] c0 = new int[m];
        int[] c1 = new int[m];
        int[] sMs = new int[m];
        int[] eMs = new int[m];
        for (int i = 0; i < m; i++) {
            c0[i] = chunk.charStart + clauses.get(i)[0];
            c1[i] = chunk.charStart + clauses.get(i)[1];
        }
        if (m == 1) {
            sMs[0] = firstVoice * 20;
            eMs[0] = (lastVoice + 1) * 20;
            return new ChunkTimeline(c0, c1, sMs, eMs, voicedCum);
        }
        // Detect contiguous silence valleys (>= 3 frames = 60 ms) between firstVoice and lastVoice
        List<int[]> valleys = new ArrayList<int[]>();
        int f = firstVoice + 2;
        while (f < lastVoice - 1) {
            if (env[f] <= thresh) {
                int v0 = f;
                while (f <= lastVoice - 1 && env[f] <= thresh) {
                    f++;
                }
                int v1 = f;
                if (v1 - v0 >= 3) {
                    valleys.add(new int[]{v0, v1});
                }
            } else {
                f++;
            }
        }
        float[] clauseWeight = new float[m];
        float totalWeight = 0f;
        for (int i = 0; i < m; i++) {
            String sub = chunk.text.substring(clauses.get(i)[0], clauses.get(i)[1]);
            clauseWeight[i] = Math.max(10f, spokenSyllableWeight(sub, lang));
            totalWeight += clauseWeight[i];
        }
        float vStart = voicedCum[firstVoice];
        float vSpan = Math.max(0.1f, voicedCum[lastVoice + 1] - vStart);
        int spanFrames = Math.max(1, lastVoice - firstVoice);
        int searchHalfFrames = Math.max(42, Math.min(95, spanFrames * 3 / 5)); // >= 840 ms window for variable speech tempo
        sMs[0] = firstVoice * 20;
        float cumW = 0f;
        int minNextFrame = firstVoice + 2;
        int usedValleyIdx = -1;
        for (int i = 0; i < m - 1; i++) {
            cumW += clauseWeight[i];
            float targetVoiced = vStart + vSpan * (cumW / totalWeight);
            int expFrame = firstVoice;
            while (expFrame < lastVoice && voicedCum[expFrame + 1] < targetVoiced) {
                expFrame++;
            }
            expFrame = Math.max(minNextFrame, Math.min(lastVoice - 2, expFrame));
            String prevText = chunk.text.substring(clauses.get(i)[0], clauses.get(i)[1]);
            boolean isSentEnd = !prevText.isEmpty() && ".!?\u2026\n".indexOf(prevText.charAt(prevText.length() - 1)) >= 0;
            // Prefer the strongest silence valley near expFrame (sentence pauses produce >= 140 ms valleys)
            int bestVal = -1;
            float bestScore = -1e9f;
            for (int vIdx = usedValleyIdx + 1; vIdx < valleys.size(); vIdx++) {
                int[] val = valleys.get(vIdx);
                int mid = (val[0] + val[1]) / 2;
                if (val[0] < minNextFrame) {
                    continue;
                }
                int dist = Math.abs(mid - expFrame);
                if (dist <= searchHalfFrames) {
                    int durFrames = val[1] - val[0];
                    float durBonus = durFrames * (isSentEnd ? 9.5f : 6.0f);
                    float score = durBonus - dist;
                    if (score > bestScore) {
                        bestScore = score;
                        bestVal = vIdx;
                    }
                }
            }
            if (bestVal >= 0) {
                int[] val = valleys.get(bestVal);
                eMs[i] = val[0] * 20;
                sMs[i + 1] = val[1] * 20;
                minNextFrame = val[1] + 2;
                usedValleyIdx = bestVal;
            } else {
                // Local minimum fallback within +-8 frames when speaker barely paused
                int lowF = expFrame;
                int lowE = env[expFrame];
                int lo = Math.max(minNextFrame, expFrame - 8);
                int hi = Math.min(lastVoice - 2, expFrame + 8);
                for (int q = lo; q <= hi; q++) {
                    if (env[q] < lowE) {
                        lowE = env[q];
                        lowF = q;
                    }
                }
                eMs[i] = lowF * 20;
                sMs[i + 1] = (lowF + 1) * 20;
                minNextFrame = lowF + 2;
            }
        }
        eMs[m - 1] = Math.max(sMs[m - 1] + 40, (lastVoice + 1) * 20);
        return new ChunkTimeline(c0, c1, sMs, eMs, voicedCum);
    }

    private static boolean isLeadPunct(char c) {
        return c == '"' || c == '\'' || c == '\u201C' || c == '\u2018' || c == '(' || c == '[';
    }

    private static boolean isTrailPunct(char c) {
        return c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?'
                || c == '\u2026' || c == '"' || c == '\'' || c == '\u201D' || c == '\u2019'
                || c == ')' || c == ']';
    }

    private static void markParagraphEnds(List<Chunk> list) {
        for (int k = 0; k < list.size(); k++) {
            list.get(k).paragraphEnd = (k + 1 == list.size() || list.get(k + 1).item != list.get(k).item);
        }
    }

    /** Gives every chunk its language (text first, page language for ambiguous Latin text). */
    static void assignLanguages(List<Chunk> list, String pageLang) {
        for (Chunk c : list) {
            c.lang = VeloLang.detectLang(c.text, pageLang);
        }
    }

    /** The chunks from {@code from} on, cut again into offline-voice (sentence) sizes, same paragraphs. */
    static List<Chunk> resplit(List<Chunk> list, int from, int max, String pageLang) {
        List<Chunk> out = new ArrayList<Chunk>();
        for (int i = Math.max(0, from); i < list.size(); i++) {
            Chunk c = list.get(i);
            int subCursor = 0;
            for (String p : VeloReader.speechChunks(c.text, max)) {
                if (!p.trim().isEmpty()) {
                    int[] rel = locateChunkSpan(c.text, p, subCursor);
                    subCursor = rel[1];
                    out.add(new Chunk(c.item, p, c.charStart + rel[0], c.charStart + rel[1]));
                }
            }
        }
        markParagraphEnds(out);
        assignLanguages(out, pageLang);
        return out;
    }

    /** True when the producer may synthesize chunk {@code next} while chunk {@code playing} is playing. */
    static boolean mayPrefetch(int next, int playing, int ahead) {
        return next <= playing + ahead;
    }

    // ------------------------------------------------------------------ API

    public boolean isUsingSystemVoice() {
        return useSystem;
    }

    /** 1.2.1 F3: suspends/resumes word-progress ticks when the reading tab is hidden behind another tab. */
    public void setKaraokeEnabled(boolean enabled) {
        if (karaokeEnabled == enabled) {
            return;
        }
        karaokeEnabled = enabled;
        main.removeCallbacks(progressTick);
        if (enabled && !paused && (player != null || (useSystem && activeSysId != null))) {
            main.post(progressTick);
        }
    }

    private void emitTimedProgress(Chunk c, int posMs, int durMs) {
        if (c == null || !karaokeEnabled) {
            return;
        }
        String para = c.item >= 0 && c.item < sourceItems.size() ? sourceItems.get(c.item) : c.text;
        int[] sp = resolveKaraokeSpans(para, c, posMs, durMs);
        deliverProgress(c.item, sp[0], sp[1], sp[2], sp[3]);
    }

    private void emitSpanProgress(Chunk c, int spanStart, int spanEnd, float frac) {
        if (c == null || !karaokeEnabled) {
            return;
        }
        String para = c.item >= 0 && c.item < sourceItems.size() ? sourceItems.get(c.item) : c.text;
        int c0 = Math.max(0, Math.min(c.charStart, para.length()));
        int c1 = Math.max(c0, Math.min(c.charEnd, para.length()));
        int a0 = Math.max(c0, Math.min(spanStart, c1));
        int a1 = Math.max(a0, Math.min(spanEnd, c1));
        if (a1 <= a0) {
            a0 = c0;
            a1 = c1;
        }
        int[] word = wordSpanAt(para, a0, a1, frac, c.lang);
        int[] sent = sentenceBoundsAround(para, c0, c1, word[0], word[1]);
        deliverProgress(c.item, sent[0], sent[1], word[0], word[1]);
    }

    private void deliverProgress(int item, int s0, int s1, int w0, int w1) {
        if (item == lastEmitItem && s0 == lastEmitS0 && s1 == lastEmitS1 && w0 == lastEmitW0 && w1 == lastEmitW1) {
            return;
        }
        lastEmitItem = item;
        lastEmitS0 = s0;
        lastEmitS1 = s1;
        lastEmitW0 = w0;
        lastEmitW1 = w1;
        listener.onProgress(item, s0, s1, w0, w1);
    }

    public boolean isPaused() {
        return paused;
    }

    /** True while reading with the Gemini voice. */
    public boolean isUsingGemini() {
        return gemini && !useSystem;
    }

    /** True while reading with free unlimited Google TTS. */
    public boolean isUsingGoogleFree() {
        return googleFree && !useSystem;
    }

    /** Pause after a quota refusal: the retry delay the service gave, at least two minutes. */
    static long cooldownMs(int retryAfterSeconds) {
        return Math.max(120L, retryAfterSeconds < 0 ? 600L : retryAfterSeconds) * 1000L;
    }

    public void speak(List<String> items, int startIndex, String language, boolean maleVoice, float rate,
                      boolean neural) {
        speak(items, startIndex, language, maleVoice, rate, 1f, neural, true);
    }

    public void speak(List<String> items, int startIndex, String language, boolean maleVoice, float rate,
                      boolean neural, boolean allowNetwork) {
        speak(items, startIndex, language, maleVoice, rate, 1f, neural, allowNetwork);
    }

    /**
     * Starts reading {@code items} from {@code startIndex}. Stops anything already playing.
     * {@code allowNetwork} is false on incognito / sensitive pages so their text never leaves the phone.
     */
    public void speak(List<String> items, int startIndex, String language, boolean maleVoice, float rate,
                      float voicePitch, boolean neural, boolean allowNetwork) {
        stopInternal();
        session++;
        paused = false;
        lastEmitItem = -1;
        sourceItems = items != null ? new ArrayList<String>(items) : new ArrayList<String>();
        langNoticeShown = false;
        pageLang = language == null || language.trim().isEmpty() ? "" : language.trim();
        male = maleVoice;
        speed = rate <= 0f ? 1f : rate;
        pitch = voicePitch <= 0f ? 1f : Math.max(0.65f, Math.min(1.45f, voicePitch));
        failNotice = null;
        if (!allowNetwork) {
            gemini = false;
            googleFree = false;
            useSystem = true;
            chunks = plan(items, startIndex, new int[]{SYSTEM_CHUNK_CHARS});
        } else {
            boolean connected = neural && VeloGeminiTts.available(app);
            long cooling = geminiCooldownUntil - System.currentTimeMillis();
            gemini = connected && cooling <= 0;
            googleFree = !gemini;
            useSystem = false;
            chunks = gemini ? plan(items, startIndex, GEMINI_SIZES) : plan(items, startIndex, GOOGLE_SIZES);
            if (connected && cooling > 0 && !chunks.isEmpty()) {
                listener.onNotice("Gemini tạm hết lượt (khoảng " + Math.max(1, (cooling + 59_999) / 60_000)
                        + " phút): đọc bằng Google TTS miễn phí");
            }
        }
        assignLanguages(chunks, pageLang);
        playIndex = 0;
        if (chunks.isEmpty()) {
            listener.onFinished();
            return;
        }
        if (useSystem) {
            startSystemFrom(0);
        } else {
            startProducer(session, gemini);
            playWhenReady(session);
        }
    }

    /** Pauses; {@link #resume()} continues from the same place (system voice: from the same chunk). */
    public void pause() {
        if (paused || chunks.isEmpty()) {
            return;
        }
        paused = true;
        main.removeCallbacks(progressTick);
        if (useSystem) {
            if (tts != null && ttsReady) {
                try {
                    tts.stop();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "tts pause", e);
                }
            }
        } else if (player != null) {
            try {
                if (player.isPlaying()) {
                    player.pause();
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "pause", e);
            }
        }
    }

    public void resume() {
        if (!paused) {
            return;
        }
        paused = false;
        if (useSystem) {
            startSystemFrom(Math.min(playIndex, Math.max(0, chunks.size() - 1)));
        } else if (player != null) {
            try {
                int pi = playIndex;
                Chunk c = pi >= 0 && pi < chunks.size() ? chunks.get(pi) : null;
                float sp = playbackSpeed(speed, c != null ? c.tempo : 1f);
                float mpPitch = (c != null && c.singleFemaleFallback)
                        ? (male ? Math.min(0.80f, pitch) : pitch) : 1f;
                if (Math.abs(sp - 1f) > 0.01f || Math.abs(mpPitch - 1f) > 0.01f) {
                    // paused before it began: the tempo/pitch was never applied (setting it also starts it)
                    player.setPlaybackParams(player.getPlaybackParams().setSpeed(sp).setPitch(mpPitch));
                } else {
                    player.start();
                }
                if (karaokeEnabled) {
                    main.removeCallbacks(progressTick);
                    main.post(progressTick);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "resume", e);
                playWhenReady(session);
            }
        } else {
            playWhenReady(session);
        }
    }

    public void stop() {
        session++;
        paused = false;
        stopInternal();
    }

    public void release() {
        stop();
        released = true;
        if (tts != null) {
            try {
                tts.shutdown();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "tts shutdown", e);
            }
            tts = null;
        }
        synchronized (netTtsLock) {
            if (netTts != null) {
                try {
                    netTts.shutdown();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "netTts shutdown", e);
                }
                netTts = null;
            }
            netTtsReady = false;
        }
    }

    private void stopInternal() {
        main.removeCallbacks(progressTick);
        activeSysId = null;
        sysSegMeta.clear();
        releasePlayer(player);
        player = null;
        releasePlayer(nextPlayer);
        nextPlayer = null;
        nextPrepared = false;
        if (tts != null && ttsReady) {
            try {
                tts.stop();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "tts stop", e);
            }
        }
    }

    private static void releasePlayer(MediaPlayer m) {
        if (m == null) {
            return;
        }
        try {
            m.reset();
            m.release();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "player release", e);
        }
    }

    // ------------------------------------------------------------------ Gemini & free Google TTS voices

    private void startProducer(final long s, final boolean useGeminiApi) {
        final List<Chunk> list = chunks;
        final boolean maleVoice = male;
        final int ahead = useGeminiApi ? PREFETCH : GOOGLE_PREFETCH;
        Thread t = VeloExecutors.newThread("VeloSpeechNet", new Runnable() {
            @Override
            public void run() {
                VeloGeminiTts.Cancel cancel = new VeloGeminiTts.Cancel() {
                    @Override
                    public boolean isCancelled() {
                        return s != session;
                    }
                };
                for (int i = 0; i < list.size(); i++) {
                    while (s == session && !mayPrefetch(i, playIndex, ahead)) {
                        try {
                            Thread.sleep(100L);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (s != session) {
                        return;
                    }
                    Chunk c = list.get(i);
                    try {
                        if (useGeminiApi) {
                            byte[] wav = geminiChunk(c.text, c.lang, maleVoice, cancel);
                            String para = c.item >= 0 && c.item < sourceItems.size() ? sourceItems.get(c.item) : c.text;
                            c.timeline = buildWavTimeline(para, c, wav, c.lang);
                            c.audio = wav;
                        } else {
                            c.audio = googleFreeChunk(c, maleVoice, cancel);
                        }
                    } catch (IOException e) {
                        if (s != session) {
                            return;
                        }
                        VeloLog.w(TAG, (useGeminiApi ? "gemini" : "google") + " chunk failed", e);
                        if (useGeminiApi) {
                            if (e instanceof VeloGeminiTts.QuotaException) {
                                int ra = ((VeloGeminiTts.QuotaException) e).retryAfterSeconds;
                                geminiCooldownUntil = System.currentTimeMillis() + cooldownMs(ra);
                                failNotice = "Hết lượt đọc Gemini miễn phí lúc này: chuyển sang Google TTS miễn phí";
                            } else if (e.getMessage() != null && e.getMessage().startsWith("key ")) {
                                failNotice = "Key Gemini không dùng được: chuyển sang Google TTS miễn phí";
                            } else {
                                failNotice = "Gemini tạm gián đoạn: chuyển sang Google TTS miễn phí";
                            }
                        } else {
                            failNotice = "Không có mạng: chuyển sang giọng Google ngoại tuyến";
                        }
                        c.failed = true;
                        post(s);
                        return;
                    }
                    post(s);
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** One Gemini chunk; a short quota pause (requests per minute) is waited out once. */
    private byte[] geminiChunk(String text, String lang, boolean maleVoice, VeloGeminiTts.Cancel cancel)
            throws IOException {
        try {
            return VeloGeminiTts.synthesize(app, text, lang, maleVoice, cancel);
        } catch (VeloGeminiTts.QuotaException q) {
            int wait = q.retryAfterSeconds < 0 ? 20 : q.retryAfterSeconds + 1;
            if (wait > MAX_QUOTA_WAIT_S) {
                throw q;
            }
            long end = System.currentTimeMillis() + wait * 1000L;
            while (System.currentTimeMillis() < end) {
                if (cancel.isCancelled()) {
                    throw new IOException("cancelled");
                }
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException e) {
                    throw new IOException("interrupted");
                }
            }
            return VeloGeminiTts.synthesize(app, text, lang, maleVoice, cancel);
        }
    }

    /**
     * Free unlimited Google TTS: prefers Speech Services by Google ({@code com.google.android.tts}) cloud-backed
     * WaveNet/Neural2 {@code -network} voices when installed and reachable, with seamless per-chunk fallback to
     * {@link VeloGoogleTts} prosody-sculpted neural {@code translate_tts}.
     */
    private byte[] googleFreeChunk(Chunk c, boolean maleVoice, VeloGeminiTts.Cancel cancel) throws IOException {
        c.tailPauseMs = VeloGoogleTts.tailPauseForChunk(c.text, c.paragraphEnd);
        byte[] wavenet = googleWaveNetChunk(c, maleVoice, cancel);
        if (wavenet != null && wavenet.length > 0) {
            c.tempo = 1f; // the engine already speaks at NET_SPEECH_RATE
            String para = c.item >= 0 && c.item < sourceItems.size() ? sourceItems.get(c.item) : c.text;
            c.timeline = buildWavTimeline(para, c, wavenet, c.lang);
            return wavenet;
        }
        c.tempo = VeloGoogleTts.NATURAL_TEMPO;
        c.singleFemaleFallback = true;
        VeloGoogleTts.TimedMp3 timed = VeloGoogleTts.synthesizeTimed(
                c.text, c.charStart, c.lang, c.paragraphEnd, cancel);
        if (timed.charStart.length > 0) {
            c.timeline = new ChunkTimeline(timed.charStart, timed.charEnd, timed.startMs, timed.speechEndMs);
        }
        return timed.audio;
    }

    /**
     * 1.2.0: Google's cloud voices read slower than people talk; this engine rate (1.0 = engine default)
     * gives a natural, fluent pace at the reader's "1x".
     */
    static final float NET_SPEECH_RATE = 1.1f;

    /** What the media player plays a chunk at: the reader's speed times the voice's natural tempo. */
    static float playbackSpeed(float userSpeed, float chunkTempo) {
        float u = userSpeed <= 0f ? 1f : userSpeed;
        float t = chunkTempo <= 0f ? 1f : chunkTempo;
        return Math.max(0.5f, Math.min(3f, u * t));
    }

    private byte[] googleWaveNetChunk(Chunk c, boolean maleVoice, VeloGeminiTts.Cancel cancel) {
        if (netTtsUnavailable || released || !googleTtsInstalled(app)) {
            return null;
        }
        String norm = VeloGoogleTts.normalizeForSpeech(c.text, c.lang, c.paragraphEnd);
        if (norm.isEmpty()) {
            return new byte[0];
        }
        List<String[]> segs = VeloLang.segments(norm, c.lang, 4);
        boolean viMixedLatin = "vi".equals(c.lang) && allLatinOrVi(segs);
        if (segs.size() != 1 && !viMixedLatin) {
            return null; // multi-script paragraphs use VeloGoogleTts per-phrase voices
        }
        TextToSpeech engine = ensureNetTts(cancel);
        if (engine == null) {
            return null;
        }
        String synthLang = viMixedLatin ? "vi" : segs.get(0)[0];
        String synthText = viMixedLatin ? norm : segs.get(0)[1];
        Locale targetLoc = VeloLang.localeFor(synthLang);
        String id = "gwn_" + netSeq.incrementAndGet();
        java.io.File out = new java.io.File(app.getCacheDir(), "velo_" + id + ".wav");
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        netLatches.put(id, latch);
        try {
            synchronized (netTtsLock) {
                if (released || netTts != engine) {
                    return null;
                }
                boolean useNetFeature = true;
                Voice v = pickNetworkVoice(engine, targetLoc, maleVoice);
                if (v == null) {
                    v = pickLocalGoogleVoice(engine, targetLoc, maleVoice);
                    useNetFeature = false;
                }
                if (v == null) {
                    return null;
                }
                if (engine.setVoice(v) != TextToSpeech.SUCCESS) {
                    return null;
                }
                android.os.Bundle params = new android.os.Bundle();
                if (useNetFeature) {
                    params.putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "true");
                }
                engine.setPitch(pitch);
                engine.setSpeechRate(NET_SPEECH_RATE);
                if (engine.synthesizeToFile(synthText, params, out, id) != TextToSpeech.SUCCESS) {
                    netTtsUnavailable = true;
                    return null;
                }
            }
            long deadline = System.currentTimeMillis() + 5_000L;
            boolean done = false;
            while (System.currentTimeMillis() < deadline) {
                if (cancel != null && cancel.isCancelled()) {
                    return null;
                }
                try {
                    if (latch.await(120L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        done = true;
                        break;
                    }
                } catch (InterruptedException e) {
                    VeloLog.w(TAG, "netTts interrupted", e);
                    return null;
                }
            }
            if (!done || netFailedIds.remove(id) || !out.isFile() || out.length() <= 200) {
                if (!done) {
                    netTtsUnavailable = true;
                }
                return null;
            }
            byte[] raw = readAllBytes(out);
            if (!VeloGeminiTts.isWav(raw)) {
                return null;
            }
            return VeloGoogleTts.trimAndPadWav(raw, VeloGoogleTts.tailPauseForChunk(norm, c.paragraphEnd));
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "netTts synth fallback", e);
            netTtsUnavailable = true;
            return null;
        } finally {
            netLatches.remove(id);
            netFailedIds.remove(id);
            if (out.exists() && !out.delete()) {
                out.deleteOnExit();
            }
        }
    }

    private static byte[] readAllBytes(java.io.File f) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream((int) Math.min(f.length(), 262144L));
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) != -1) {
                bos.write(buf, 0, r);
            }
        }
        return bos.toByteArray();
    }

    private TextToSpeech ensureNetTts(VeloGeminiTts.Cancel cancel) {
        if (netTtsReady && netTts != null) {
            return netTts;
        }
        final java.util.concurrent.CountDownLatch latch;
        synchronized (netTtsLock) {
            if (released || netTtsUnavailable) {
                return null;
            }
            if (netTtsReady && netTts != null) {
                return netTts;
            }
            if (netInitLatch == null) {
                final java.util.concurrent.CountDownLatch created = new java.util.concurrent.CountDownLatch(1);
                netInitLatch = created;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (released) {
                            created.countDown();
                            return;
                        }
                        try {
                            netTts = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                                @Override
                                public void onInit(int status) {
                                    synchronized (netTtsLock) {
                                        if (status == TextToSpeech.SUCCESS && netTts != null && !released) {
                                            configureNetTts(netTts);
                                            netTtsReady = true;
                                        } else {
                                            netTtsUnavailable = true;
                                        }
                                    }
                                    created.countDown();
                                }
                            }, GOOGLE_TTS);
                        } catch (RuntimeException e) {
                            VeloLog.w(TAG, "netTts bind", e);
                            netTtsUnavailable = true;
                            created.countDown();
                        }
                    }
                });
            }
            latch = netInitLatch;
        }
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            if (cancel != null && cancel.isCancelled()) {
                return null;
            }
            try {
                if (latch.await(100L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    break;
                }
            } catch (InterruptedException e) {
                VeloLog.w(TAG, "netTts init wait", e);
                return null;
            }
        }
        if (!netTtsReady) {
            netTtsUnavailable = true;
            return null;
        }
        return netTts;
    }

    private void configureNetTts(TextToSpeech engine) {
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
            }

            @Override
            public void onDone(String utteranceId) {
                java.util.concurrent.CountDownLatch l = utteranceId == null ? null : netLatches.get(utteranceId);
                if (l != null) {
                    l.countDown();
                }
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onError(String utteranceId) {
                markNetError(utteranceId);
            }

            @Override
            public void onError(String utteranceId, int errorCode) {
                markNetError(utteranceId);
            }

            private void markNetError(String utteranceId) {
                if (utteranceId != null) {
                    netFailedIds.add(utteranceId);
                    java.util.concurrent.CountDownLatch l = netLatches.get(utteranceId);
                    if (l != null) {
                        l.countDown();
                    }
                }
            }
        });
    }

    private static boolean allLatinOrVi(List<String[]> segs) {
        if (segs == null || segs.isEmpty()) {
            return false;
        }
        for (int i = 0; i < segs.size(); i++) {
            String l = segs.get(i)[0];
            if (!"vi".equals(l) && !"en".equals(l)) {
                return false;
            }
        }
        return true;
    }

    private static Voice pickLocalGoogleVoice(TextToSpeech engine, Locale loc, boolean wantMale) {
        java.util.Set<Voice> all;
        try {
            all = engine.getVoices();
        } catch (RuntimeException e) {
            return null;
        }
        if (all == null) {
            return null;
        }
        Voice best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Voice v : all) {
            Locale vl = v.getLocale();
            if (vl == null || !vl.getLanguage().equals(loc.getLanguage()) || v.isNetworkConnectionRequired()) {
                continue;
            }
            java.util.Set<String> f = v.getFeatures();
            if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
                continue;
            }
            int score = voiceScore(vl.getCountry(), loc.getCountry(), v.getQuality(), v.getLatency(),
                    v.getName(), wantMale);
            if (score > bestScore) {
                bestScore = score;
                best = v;
            }
        }
        return best;
    }

    private static Voice pickNetworkVoice(TextToSpeech engine, Locale loc, boolean wantMale) {
        java.util.Set<Voice> all;
        try {
            all = engine.getVoices();
        } catch (RuntimeException e) {
            return null;
        }
        if (all == null) {
            return null;
        }
        Voice best = null;
        int bestScore = -1;
        for (Voice v : all) {
            Locale vl = v.getLocale();
            if (vl == null || !vl.getLanguage().equals(loc.getLanguage())) {
                continue;
            }
            String nm = v.getName();
            boolean isNet = v.isNetworkConnectionRequired()
                    || (nm != null && nm.toLowerCase(Locale.ROOT).endsWith("-network"));
            java.util.Set<String> f = v.getFeatures();
            boolean notInst = f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
            int score = networkVoiceScore(vl.getCountry(), loc.getCountry(), v.getQuality(), v.getLatency(),
                    nm, isNet, notInst, wantMale);
            if (score > bestScore) {
                bestScore = score;
                best = v;
            }
        }
        return best;
    }

    /**
     * Ranks cloud-backed WaveNet/Neural2 {@code -network} voices in Speech Services by Google: rejects local
     * embedded voices ({@code < 0}), prefers modern Neural2/WaveNet profiles ({@code vic/vid/vie/vif}) over
     * legacy {@code gft}, and honors female/male voice preference.
     */
    static int networkVoiceScore(String country, String wantCountry, int quality, int latency, String name,
                                 boolean isNetwork, boolean notInstalled, boolean wantMale) {
        if (!isNetwork) {
            return -1;
        }
        int score = 1_000;
        if (wantCountry != null && !wantCountry.isEmpty() && wantCountry.equalsIgnoreCase(country)) {
            score += 10_000;
        }
        if (!notInstalled) {
            score += 500;
        }
        score += quality;
        score -= latency / 10;
        String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (low.contains("-x-gft") || low.contains("language")) {
            score -= 400; // legacy Google Translate voice / default alias
        }
        if (low.contains("-x-vic") || low.contains("-x-vie") || low.contains("-x-sfg")
                || low.contains("-x-tpf") || low.contains("female")) {
            score += (!wantMale ? 900 : -350) + (low.contains("-x-vic") && !wantMale ? 40 : 0);
        } else if (low.contains("-x-vid") || low.contains("-x-vif") || low.contains("-x-iom")
                || low.contains("male")) {
            score += (wantMale ? 900 : -350) + (low.contains("-x-vid") && wantMale ? 40 : 0);
        }
        return score;
    }

    private void post(final long s) {
        main.post(new Runnable() {
            @Override
            public void run() {
                playWhenReady(s);
            }
        });
    }

    /** Plays chunk {@code playIndex} if it is ready and nothing is playing; cascades Gemini -> Google Free -> Offline. */
    private void playWhenReady(long s) {
        if (s != session || released || useSystem) {
            return;
        }
        if (player != null) {
            prepareNext(s);
            return;
        }
        if (paused) {
            return;
        }
        if (playIndex >= chunks.size()) {
            listener.onFinished();
            return;
        }
        Chunk c = chunks.get(playIndex);
        if (c.failed) {
            if (gemini) {
                gemini = false;
                googleFree = true;
                listener.onNotice(failNotice != null ? failNotice
                        : "Gemini tạm gián đoạn: chuyển sang Google TTS miễn phí");
                chunks = resplit(chunks, playIndex, GOOGLE_SIZES[1], pageLang);
                playIndex = 0;
                startProducer(s, false);
                return;
            }
            googleFree = false;
            useSystem = true;
            listener.onNotice(failNotice != null ? failNotice
                    : "Không có mạng: chuyển sang giọng Google ngoại tuyến");
            chunks = resplit(chunks, playIndex, SYSTEM_CHUNK_CHARS, pageLang);
            playIndex = 0;
            startSystemFrom(0);
            return;
        }
        if (c.audio == null) {
            return; // the producer posts again when it is ready
        }
        if (c.audio.length == 0) {
            playIndex++;
            playWhenReady(s);
            return;
        }
        player = newPlayer(s, c, true);
    }

    /** Prepares the following chunk's player so it starts the moment the current one completes. */
    private void prepareNext(long s) {
        if (nextPlayer != null || player == null) {
            return;
        }
        int ni = playIndex + 1;
        if (ni >= chunks.size()) {
            return;
        }
        Chunk n = chunks.get(ni);
        if (n.failed || n.audio == null || n.audio.length == 0) {
            return;
        }
        nextPrepared = false;
        nextPlayer = newPlayer(s, n, false);
    }

    private MediaPlayer newPlayer(final long s, final Chunk c, final boolean current) {
        final MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mp.setDataSource(new BytesSource(c.audio));
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer m) {
                    if (s != session) {
                        return;
                    }
                    if (player == m) {
                        startCurrent(m, c);
                    } else if (nextPlayer == m) {
                        nextPrepared = true;
                    }
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    onChunkDone(s, m);
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer m, int what, int extra) {
                    VeloLog.i(TAG, "player error " + what + "/" + extra);
                    if (nextPlayer == m) {
                        releasePlayer(m);
                        nextPlayer = null;
                        nextPrepared = false;
                    } else {
                        onChunkDone(s, m);
                    }
                    return true;
                }
            });
            mp.prepareAsync();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "play chunk", e);
            if (current) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        onChunkDone(s, mp);
                    }
                });
            } else {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (nextPlayer == mp) {
                            releasePlayer(mp);
                            nextPlayer = null;
                        }
                    }
                });
            }
        }
        return mp;
    }

    private void startCurrent(MediaPlayer m, Chunk c) {
        listener.onItemStart(c.item);
        emitTimedProgress(c, 0, 0);
        if (!paused) {
            try {
                float sp = playbackSpeed(speed, c.tempo);
                float mpPitch = c.singleFemaleFallback ? (male ? Math.min(0.80f, pitch) : pitch) : 1f;
                if (Math.abs(sp - 1f) > 0.01f || Math.abs(mpPitch - 1f) > 0.01f) {
                    // recorded audio comes at its own pace; single-female fallback also shifts pitch for persona
                    m.setPlaybackParams(m.getPlaybackParams().setSpeed(sp).setPitch(mpPitch));
                }
                m.start();
                if (karaokeEnabled) {
                    main.removeCallbacks(progressTick);
                    main.postDelayed(progressTick, 40L);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "start", e);
            }
        }
        prepareNext(session);
    }

    private void onChunkDone(long s, MediaPlayer m) {
        if (s != session || player != m) {
            return;
        }
        main.removeCallbacks(progressTick);
        releasePlayer(m);
        player = null;
        if (playIndex < chunks.size()) {
            chunks.get(playIndex).audio = null; // free memory of played audio
        }
        playIndex++;
        MediaPlayer n = nextPlayer;
        nextPlayer = null;
        if (n != null && playIndex < chunks.size()) {
            player = n;
            if (nextPrepared) {
                nextPrepared = false;
                startCurrent(n, chunks.get(playIndex));
            }
            // else: onPrepared starts it (player == n now)
            return;
        }
        releasePlayer(n);
        nextPrepared = false;
        playWhenReady(s);
    }

    private static final class BytesSource extends MediaDataSource {
        private final byte[] data;

        BytesSource(byte[] data) {
            this.data = data;
        }

        @Override
        public int readAt(long position, byte[] buffer, int offset, int size) {
            if (position >= data.length) {
                return -1;
            }
            int n = (int) Math.min(size, data.length - position);
            System.arraycopy(data, (int) position, buffer, offset, n);
            return n;
        }

        @Override
        public long getSize() {
            return data.length;
        }

        @Override
        public void close() {
        }
    }

    // ------------------------------------------------------------------ offline Google voice

    private void startSystemFrom(final int from) {
        final long s = session;
        ensureTts(new Runnable() {
            @Override
            public void run() {
                if (s != session || tts == null || paused) {
                    return;
                }
                try {
                    tts.setPitch(pitch);
                    tts.setSpeechRate(speed);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "rate", e);
                }
                systemLangSet = null;
                sysSegMeta.clear();
                activeSysId = null;
                boolean first = true;
                for (int i = from; i < chunks.size(); i++) {
                    Chunk c = chunks.get(i);
                    List<String[]> segs = VeloLang.segments(c.text, c.lang);
                    int segCursor = 0;
                    for (int k = 0; k < segs.size(); k++) {
                        setSystemLanguage(segs.get(k)[0]);
                        boolean lastSeg = k == segs.size() - 1;
                        boolean last = i == chunks.size() - 1 && lastSeg;
                        String id = s + ":" + i + ":" + c.item + ":" + k + (last ? ":end" : "");
                        int[] rel = locateChunkSpan(c.text, segs.get(k)[1], segCursor);
                        segCursor = rel[1];
                        String spoken = VeloGoogleTts.normalizeForSpeech(
                                segs.get(k)[1], segs.get(k)[0], c.paragraphEnd && lastSeg);
                        int estMs = Math.max(220, Math.round(
                                (spokenSyllableWeight(segs.get(k)[1], segs.get(k)[0]) / 10f) * 185f / Math.max(0.5f, speed)));
                        sysSegMeta.put(id, new int[]{c.charStart + rel[0], c.charStart + rel[1],
                                Math.max(1, spoken.length()), estMs});
                        tts.speak(spoken, first ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null, id);
                        first = false;
                        if (lastSeg && c.paragraphEnd && !last) {
                            tts.playSilentUtterance(260L, TextToSpeech.QUEUE_ADD, s + ":p:" + i);
                        }
                    }
                }
            }
        });
    }

    /**
     * The language travels with each queued utterance, so Vietnamese and English switch voice per sentence
     * or phrase. An installed (offline) voice of the language is preferred over a network one.
     */
    private void setSystemLanguage(String lang) {
        String l = lang == null ? "vi" : lang;
        if (l.equals(systemLangSet)) {
            return;
        }
        systemLangSet = l;
        Locale loc = VeloLang.localeFor(l);
        int r;
        try {
            Voice v = offlineVoice(loc);
            if (v != null && tts.setVoice(v) == TextToSpeech.SUCCESS) {
                r = TextToSpeech.LANG_COUNTRY_AVAILABLE;
            } else {
                r = tts.setLanguage(loc);
            }
        } catch (RuntimeException e) {
            r = TextToSpeech.LANG_NOT_SUPPORTED;
        }
        if ((r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) && !langNoticeShown) {
            langNoticeShown = true;
            final String name = loc.getDisplayLanguage(new Locale("vi"));
            final String hint = googleTtsInstalled(app)
                    ? "Máy chưa tải giọng " + name + " ngoại tuyến: Cài đặt điện thoại › Chuyển văn bản thành giọng nói › "
                    + "Google › Cài đặt dữ liệu giọng nói › " + name
                    : "Máy chưa có giọng " + name + ": cài \"Dịch vụ lời nói của Google\" (Speech Services by Google) "
                    + "từ CH Play để đọc chuẩn tiếng Việt và tiếng Anh";
            main.post(new Runnable() {
                @Override
                public void run() {
                    listener.onNotice(hint);
                }
            });
        }
    }

    /** Best installed voice for {@code loc} (same country first), null when none is installed. */
    private Voice offlineVoice(Locale loc) {
        java.util.Set<Voice> all;
        try {
            all = tts.getVoices();
        } catch (RuntimeException e) {
            return null;
        }
        if (all == null) {
            return null;
        }
        Voice best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Voice v : all) {
            Locale vl = v.getLocale();
            if (vl == null || !vl.getLanguage().equals(loc.getLanguage()) || v.isNetworkConnectionRequired()) {
                continue;
            }
            java.util.Set<String> f = v.getFeatures();
            if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
                continue;
            }
            int score = voiceScore(vl.getCountry(), loc.getCountry(), v.getQuality(), v.getLatency(),
                    v.getName(), male);
            if (score > bestScore) {
                bestScore = score;
                best = v;
            }
        }
        return best;
    }

    /** Ranking of installed voices: matching country, then quality, then low latency; legacy names last. */
    static int voiceScore(String country, String wantCountry, int quality, int latency, String name) {
        int score = 0;
        if (wantCountry != null && !wantCountry.isEmpty() && wantCountry.equalsIgnoreCase(country)) {
            score += 10_000;
        }
        score += quality; // Voice.QUALITY_* 100..500
        score -= latency / 10; // Voice.LATENCY_* 100..500
        if (name != null) {
            String low = name.toLowerCase(Locale.ROOT);
            if (low.contains("language")) {
                score -= 50; // "vi-VN-language" style alias of the default voice
            } else if (low.contains("-x-gft")) {
                score -= 40; // prefer newer vic/vid/vie/vif voices over legacy gft when installed
            }
        }
        return score;
    }

    /** Ranking of installed voices honoring Female / Male voice selection across Google & OEM neural packs. */
    static int voiceScore(String country, String wantCountry, int quality, int latency, String name, boolean wantMale) {
        int score = voiceScore(country, wantCountry, quality, latency, name);
        if (name != null) {
            String low = name.toLowerCase(Locale.ROOT);
            if (low.contains("-x-vic") || low.contains("-x-vie") || low.contains("-x-sfg")
                    || low.contains("-x-tpf") || low.contains("female")) {
                score += (!wantMale ? 900 : -350) + (low.contains("-x-vic") && !wantMale ? 40 : 0);
            } else if (low.contains("-x-vid") || low.contains("-x-vif") || low.contains("-x-iom")
                    || low.contains("male")) {
                score += (wantMale ? 900 : -350) + (low.contains("-x-vid") && wantMale ? 40 : 0);
            }
        }
        return score;
    }

    static boolean googleTtsInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(GOOGLE_TTS, 0);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    private void ensureTts(final Runnable then) {
        if (ttsReady && tts != null) {
            then.run();
            return;
        }
        afterTtsInit = then;
        if (ttsInitStarted) {
            return;
        }
        ttsInitStarted = true;
        TextToSpeech.OnInitListener init = new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(final int status) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (released) {
                            return;
                        }
                        if (status != TextToSpeech.SUCCESS || tts == null) {
                            ttsInitStarted = false;
                            if (tts != null) {
                                tts.shutdown();
                                tts = null;
                            }
                            listener.onNotice("Máy chưa có công cụ đọc văn bản: cài \"Dịch vụ lời nói của Google\" từ CH Play");
                            listener.onFinished();
                            return;
                        }
                        configureTts();
                        ttsReady = true;
                        Runnable r = afterTtsInit;
                        afterTtsInit = null;
                        if (r != null) {
                            r.run();
                        }
                    }
                });
            }
        };
        // Google's engine reads Vietnamese and English well offline; phone makers' engines often lack Vietnamese
        tts = googleTtsInstalled(app) ? new TextToSpeech(app, init, GOOGLE_TTS) : new TextToSpeech(app, init);
    }

    private void configureTts() {
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(final String id) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        int[] p = parseId(id, session);
                        if (p != null) {
                            playIndex = p[0];
                            activeSysId = id;
                            activeSysStartMs = android.os.SystemClock.uptimeMillis();
                            activeSysSawRange = false;
                            listener.onItemStart(p[1]);
                            int[] meta = sysSegMeta.get(id);
                            if (p[0] >= 0 && p[0] < chunks.size()) {
                                Chunk c = chunks.get(p[0]);
                                if (meta != null) {
                                    emitSpanProgress(c, meta[0], meta[1], 0f);
                                } else {
                                    emitSpanProgress(c, c.charStart, c.charEnd, 0f);
                                }
                            }
                            if (karaokeEnabled && !paused) {
                                main.removeCallbacks(progressTick);
                                main.postDelayed(progressTick, 50L);
                            }
                        }
                    }
                });
            }

            @Override
            public void onRangeStart(final String id, final int start, final int end, int frame) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!karaokeEnabled || paused) {
                            return;
                        }
                        int[] p = parseId(id, session);
                        if (p != null && p[0] >= 0 && p[0] < chunks.size()) {
                            activeSysSawRange = true;
                            Chunk c = chunks.get(p[0]);
                            int[] meta = sysSegMeta.get(id);
                            if (meta != null) {
                                float frac = Math.max(0f, Math.min(0.9999f, start / (float) Math.max(1, meta[2])));
                                emitSpanProgress(c, meta[0], meta[1], frac);
                            } else {
                                float frac = c.text.isEmpty() ? 0f : Math.max(0f, Math.min(0.9999f, start / (float) c.text.length()));
                                emitSpanProgress(c, c.charStart, c.charEnd, frac);
                            }
                        }
                    }
                });
            }

            @Override
            public void onDone(final String id) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        sysSegMeta.remove(id);
                        if (id != null && id.equals(activeSysId)) {
                            activeSysId = null;
                        }
                        if (id != null && id.endsWith(":end") && parseId(id, session) != null && !paused) {
                            main.removeCallbacks(progressTick);
                            listener.onFinished();
                        }
                    }
                });
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onError(String id) {
                onDone(id);
            }
        });
    }

    /** Utterance ids are "session:chunk:item[:end]"; returns {chunk, item} for the current session. */
    static int[] parseId(String id, long currentSession) {
        if (id == null || !id.startsWith(currentSession + ":")) {
            return null;
        }
        String[] p = id.split(":");
        if (p.length < 3) {
            return null;
        }
        try {
            return new int[]{Integer.parseInt(p[1]), Integer.parseInt(p[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

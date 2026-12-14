package com.netease.cloudmusic;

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

        /** Reading reached the end (or failed for good). */
        void onFinished();

        /** The natural voice was unavailable; {@code message} is shown once. */
        void onNotice(String message);
    }

    /** One synthesized piece: which paragraph it belongs to, its text and language. */
    static final class Chunk {
        final int item;
        final String text;
        String lang = "vi";
        boolean paragraphEnd = true;
        /** 1.2.0: playback tempo that makes this chunk's voice sound like natural speech at "1x". */
        volatile float tempo = 1f;
        volatile byte[] audio;
        volatile boolean failed;

        Chunk(int item, String text) {
            this.item = item;
            this.text = text;
        }
    }

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile long session;
    private List<Chunk> chunks = new ArrayList<Chunk>();
    private volatile int playIndex;
    private MediaPlayer player;
    /** Player for chunk {@code playIndex + 1}, prepared ahead while the current one plays. */
    private MediaPlayer nextPlayer;
    private boolean nextPrepared;
    private boolean useSystem;
    private boolean paused;
    private boolean male;
    private float speed = 1f;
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
            String t = items.get(i);
            if (t == null || t.trim().isEmpty()) {
                continue;
            }
            String rest = t.trim();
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
                            out.add(new Chunk(i, p));
                        }
                    }
                    break;
                }
                String piece = head.get(0);
                if (!piece.trim().isEmpty()) {
                    out.add(new Chunk(i, piece));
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
            for (String p : VeloReader.speechChunks(c.text, max)) {
                if (!p.trim().isEmpty()) {
                    out.add(new Chunk(c.item, p));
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
        speak(items, startIndex, language, maleVoice, rate, neural, true);
    }

    /**
     * Starts reading {@code items} from {@code startIndex}. Stops anything already playing.
     * {@code allowNetwork} is false on incognito / sensitive pages so their text never leaves the phone.
     */
    public void speak(List<String> items, int startIndex, String language, boolean maleVoice, float rate,
                      boolean neural, boolean allowNetwork) {
        stopInternal();
        session++;
        paused = false;
        langNoticeShown = false;
        pageLang = language == null || language.trim().isEmpty() ? "" : language.trim();
        male = maleVoice;
        speed = rate <= 0f ? 1f : rate;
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
                if (Math.abs(sp - 1f) > 0.01f) {
                    // paused before it began: the tempo was never applied (setting it also starts it)
                    player.setPlaybackParams(player.getPlaybackParams().setSpeed(sp).setPitch(1f));
                } else {
                    player.start();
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
                        c.audio = useGeminiApi
                                ? geminiChunk(c.text, c.lang, maleVoice, cancel)
                                : googleFreeChunk(c, maleVoice, cancel);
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
        byte[] wavenet = googleWaveNetChunk(c, maleVoice, cancel);
        if (wavenet != null && wavenet.length > 0) {
            c.tempo = 1f; // the engine already speaks at NET_SPEECH_RATE
            return wavenet;
        }
        c.tempo = VeloGoogleTts.NATURAL_TEMPO;
        return VeloGoogleTts.synthesize(c.text, c.lang, c.paragraphEnd, cancel);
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
        if (segs.size() != 1) {
            return null; // multi-language code-switched paragraphs use VeloGoogleTts per-phrase voices
        }
        TextToSpeech engine = ensureNetTts(cancel);
        if (engine == null) {
            return null;
        }
        String id = "gwn_" + netSeq.incrementAndGet();
        java.io.File out = new java.io.File(app.getCacheDir(), "velo_" + id + ".wav");
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        netLatches.put(id, latch);
        try {
            synchronized (netTtsLock) {
                if (released || netTts != engine) {
                    return null;
                }
                Voice v = pickNetworkVoice(engine, VeloLang.localeFor(segs.get(0)[0]), maleVoice);
                if (v == null) {
                    return null;
                }
                if (engine.setVoice(v) != TextToSpeech.SUCCESS) {
                    return null;
                }
                android.os.Bundle params = new android.os.Bundle();
                params.putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "true");
                engine.setSpeechRate(NET_SPEECH_RATE);
                if (engine.synthesizeToFile(segs.get(0)[1], params, out, id) != TextToSpeech.SUCCESS) {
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
            score += 250 + (!wantMale ? 120 : 0) + (low.contains("-x-vic") && !wantMale ? 40 : 0);
        } else if (low.contains("-x-vid") || low.contains("-x-vif") || low.contains("-x-iom")
                || low.contains("male")) {
            score += 250 + (wantMale ? 120 : 0) + (low.contains("-x-vid") && wantMale ? 40 : 0);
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
        if (!paused) {
            try {
                float sp = playbackSpeed(speed, c.tempo);
                if (Math.abs(sp - 1f) > 0.01f) {
                    // recorded audio comes at its own pace: the player sets the tempo, pitch unchanged
                    // (setting it also starts it)
                    m.setPlaybackParams(m.getPlaybackParams().setSpeed(sp).setPitch(1f));
                }
                m.start();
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
                    tts.setSpeechRate(speed);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "rate", e);
                }
                systemLangSet = null;
                boolean first = true;
                for (int i = from; i < chunks.size(); i++) {
                    Chunk c = chunks.get(i);
                    List<String[]> segs = VeloLang.segments(c.text, c.lang);
                    for (int k = 0; k < segs.size(); k++) {
                        setSystemLanguage(segs.get(k)[0]);
                        boolean lastSeg = k == segs.size() - 1;
                        boolean last = i == chunks.size() - 1 && lastSeg;
                        String id = s + ":" + i + ":" + c.item + ":" + k + (last ? ":end" : "");
                        String spoken = VeloGoogleTts.normalizeForSpeech(
                                segs.get(k)[1], segs.get(k)[0], c.paragraphEnd && lastSeg);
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
            int score = voiceScore(vl.getCountry(), loc.getCountry(), v.getQuality(), v.getLatency(), v.getName());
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
                            listener.onItemStart(p[1]);
                        }
                    }
                });
            }

            @Override
            public void onDone(final String id) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (id != null && id.endsWith(":end") && parseId(id, session) != null && !paused) {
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

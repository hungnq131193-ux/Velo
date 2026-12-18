package com.velo.browser;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.audiofx.BassBoost;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Equalizer;
import android.media.audiofx.Virtualizer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in Velo 10-band DSP Audio Engine (modeled on XDPER Bass Engine v6.0 architecture):
 * <ul>
 *   <li>10-band Pre-EQ ({@code 20, 125, 250, 500, 650, 1k, 2k, 4k, 8k, 16k Hz})</li>
 *   <li>3-band Multiband Compressor ({@code < 120 Hz} Virtual Bass envelope + transparent mids/highs)</li>
 *   <li>Brickwall Limiter ({@code -2.0 dB}, {@code 10:1}, {@code 1 ms} attack) so stacked bass never clips</li>
 *   <li>9 presets tuned for dual-membrane (K90PM) and triple-membrane (K100PM) speaker profiles</li>
 *   <li>5 Bass Engine switches, 3D Surround (Wide / Cinema / Close), 4 Spatial Detail switches, and Fletcher-Munson volume-adaptive bass trim</li>
 *   <li>Smart Velo-scoped lifecycle: engages automatically when Velo is in foreground or playing media in background/PiP, and releases cleanly when Velo is idle in background.</li>
 * </ul>
 */
public final class VeloAudioDsp {

    private static final String TAG = "VeloAudioDsp";
    private static final String PREFS_NAME = "velo_audio_dsp_prefs";
    private static final String KEY_STATE_JSON = "dsp_state_v1";

    public static final float[] FREQS = {
            20f, 125f, 250f, 500f, 650f, 1000f, 2000f, 4000f, 8000f, 16000f
    };
    public static final String[] FREQ_LABELS = {
            "20", "125", "250", "500", "650", "1k", "2k", "4k", "8k", "16k"
    };

    public static final String PROFILE_AUTO = "auto";
    public static final String PROFILE_K90PM = "k90pm";
    public static final String PROFILE_K100PM = "k100pm";

    public static final String[] PRESET_IDS = {
            "bass", "bw", "hifi", "vocal", "surround", "game", "movie", "sleep", "custom"
    };
    public static final String[] PRESET_NAMES = {
            "Bass mạnh", "B&W", "Hi-Res", "Giọng hát", "3D Vòm", "Game", "Phim", "Ngủ ngon", "Tùy chỉnh"
    };
    public static final String[] PRESET_TAGS = {
            "BASS", "B&W", "HIFI", "VOCAL", "3D", "GAME", "CINEMA", "SLEEP", "CUSTOM"
    };

    public static final String[] SURROUND_MODES = {"wide", "cinema", "close"};

    // K90 Pro Max (dual symmetrical 1010 speaker / balanced tight bass)
    private static final float[][] K90_PRESETS = {
            {13.5f, 12f, 8f, 3f, -0.5f, 0f, 0.5f, 0.5f, 2.5f, 2f},       // bass
            {11.5f, 9.5f, 5.5f, 1f, -0.5f, -2f, -1f, 1f, 5f, 4f},        // bw
            {6f, 5f, 3f, 0f, -1f, -1f, 0.5f, 2f, 4.5f, 6f},              // hifi
            {3f, 2f, 0f, 2f, 3.5f, 4f, 2.5f, 1f, 1.5f, 1f},              // vocal
            {-1f, 0f, 1f, -2f, -3f, -1f, 2f, 4f, 6f, 5f},                // surround
            {4f, 3f, 1.5f, 2f, 2.5f, 3.5f, 4.5f, 4f, 3.5f, 2.5f},        // game
            {11f, 9.5f, 6f, 1.5f, -1f, -0.5f, 0f, 1.5f, 4f, 3.5f},       // movie
            {5f, 4f, 2f, -1f, -2.5f, -2f, -0.5f, -1.5f, -3f, -4f},       // sleep
            {13.5f, 12f, 8f, 3f, -0.5f, 0f, 0.5f, 0.5f, 2.5f, 2f}        // custom seed
    };

    // K100 Pro Max (triple 1115 speaker / deep high-excursion bass)
    private static final float[][] K100_PRESETS = {
            {15.5f, 13.5f, 9.5f, 3.5f, -1f, 0f, 0.5f, 0.5f, 2.5f, 2f},   // bass
            {13.5f, 11.5f, 7f, 1.5f, -1f, -2.5f, -1f, 1f, 5f, 4f},       // bw
            {8f, 6.5f, 4f, 0f, -1.5f, -1f, 0.5f, 2f, 4.5f, 6f},          // hifi
            {4f, 2.5f, 0.5f, 1.5f, 3f, 4f, 2.5f, 1f, 1.5f, 1f},          // vocal
            {-0.5f, 0.5f, 1.5f, -2f, -3.5f, -1f, 2f, 4f, 6f, 5f},        // surround
            {5.5f, 4f, 2f, 2f, 2f, 3.5f, 4.5f, 4f, 3.5f, 2.5f},          // game
            {13f, 11f, 7f, 2f, -1.5f, -0.5f, 0f, 1.5f, 4f, 3.5f},        // movie
            {6.5f, 5f, 2.5f, -1f, -3f, -2f, -0.5f, -1.5f, -3f, -4f},     // sleep
            {15.5f, 13.5f, 9.5f, 3.5f, -1f, 0f, 0.5f, 0.5f, 2.5f, 2f}    // custom seed
    };

    private static final float[] SUR_WIDE = {-1f, -0.5f, 0f, -2f, -3f, -1f, 2f, 4f, 5f, 4f};
    private static final float[] SUR_CINEMA = {2f, 3f, 2f, -1f, -2f, 0f, 1f, 3f, 4f, 5f};
    private static final float[] SUR_CLOSE = {-1f, -1f, -1f, 0f, 2f, 3f, 2f, 1f, 0f, -1f};

    public static final class State {
        public boolean enabled = false;
        public String profile = PROFILE_AUTO;
        public String preset = "bass";
        public float[] customGains = Arrays.copyOf(K90_PRESETS[0], 10);

        // Bass Engine (5 switches)
        public boolean bassEnh = true;
        public boolean dynBass = false;
        public boolean adaptBass = false;
        public boolean subImpact = false;
        public boolean woofer = false;

        // 3D Surround & Spatial Detail
        public boolean surroundOn = false;
        public int surroundAmt = 50;
        public String surroundMode = "wide";
        public boolean air = true;
        public boolean vocalClarity = false;
        public boolean wideStage = false;
        public boolean loudnessComp = false;

        // Engine fine-tuning
        public float preamp = 0f;
        public int punch = 60;

        public static State defaults(String detectedProfile) {
            State s = new State();
            boolean k100 = PROFILE_K100PM.equals(detectedProfile);
            s.customGains = presetCurve(k100 ? PROFILE_K100PM : PROFILE_K90PM, "bass");
            s.subImpact = k100;
            return s;
        }

        public State copy() {
            State c = new State();
            c.enabled = enabled;
            c.profile = profile;
            c.preset = preset;
            c.customGains = Arrays.copyOf(customGains, 10);
            c.bassEnh = bassEnh;
            c.dynBass = dynBass;
            c.adaptBass = adaptBass;
            c.subImpact = subImpact;
            c.woofer = woofer;
            c.surroundOn = surroundOn;
            c.surroundAmt = surroundAmt;
            c.surroundMode = surroundMode;
            c.air = air;
            c.vocalClarity = vocalClarity;
            c.wideStage = wideStage;
            c.loudnessComp = loudnessComp;
            c.preamp = preamp;
            c.punch = punch;
            return c;
        }

        /** Woofer mode linkage: turning Woofer ON automatically arms Virtual Bass + Sub-bass Impact. */
        public void setWoofer(boolean on) {
            this.woofer = on;
            if (on) {
                this.dynBass = true;
                this.subImpact = true;
            }
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder(384);
            sb.append('{');
            sb.append("\"enabled\":").append(enabled).append(',');
            sb.append("\"profile\":").append(MiniJson.quote(profile)).append(',');
            sb.append("\"preset\":").append(MiniJson.quote(preset)).append(',');
            sb.append("\"gains\":[");
            for (int i = 0; i < 10; i++) {
                if (i > 0) sb.append(',');
                sb.append(i < customGains.length ? customGains[i] : 0f);
            }
            sb.append("],");
            sb.append("\"bassEnh\":").append(bassEnh).append(',');
            sb.append("\"dynBass\":").append(dynBass).append(',');
            sb.append("\"adaptBass\":").append(adaptBass).append(',');
            sb.append("\"subImpact\":").append(subImpact).append(',');
            sb.append("\"woofer\":").append(woofer).append(',');
            sb.append("\"surroundOn\":").append(surroundOn).append(',');
            sb.append("\"surroundAmt\":").append(surroundAmt).append(',');
            sb.append("\"surroundMode\":").append(MiniJson.quote(surroundMode)).append(',');
            sb.append("\"air\":").append(air).append(',');
            sb.append("\"vocalClarity\":").append(vocalClarity).append(',');
            sb.append("\"wideStage\":").append(wideStage).append(',');
            sb.append("\"loudnessComp\":").append(loudnessComp).append(',');
            sb.append("\"preamp\":").append(preamp).append(',');
            sb.append("\"punch\":").append(punch);
            sb.append('}');
            return sb.toString();
        }

        public static State fromJson(String json, String detectedProfile) {
            State s = defaults(detectedProfile);
            Map<String, Object> m = MiniJson.obj(MiniJson.parse(json));
            if (m == null) {
                return s;
            }
            s.enabled = boolVal(m.get("enabled"), s.enabled);
            String prof = MiniJson.str(m.get("profile"));
            if (PROFILE_AUTO.equals(prof) || PROFILE_K90PM.equals(prof) || PROFILE_K100PM.equals(prof)) {
                s.profile = prof;
            }
            String pr = MiniJson.str(m.get("preset"));
            if (presetIndex(pr) >= 0) {
                s.preset = pr;
            }
            List<Object> arr = MiniJson.arr(m.get("gains"));
            if (arr != null && arr.size() == 10) {
                for (int i = 0; i < 10; i++) {
                    s.customGains[i] = clampGain(numVal(arr.get(i), 0f));
                }
            }
            s.bassEnh = boolVal(m.get("bassEnh"), s.bassEnh);
            s.dynBass = boolVal(m.get("dynBass"), s.dynBass);
            s.adaptBass = boolVal(m.get("adaptBass"), s.adaptBass);
            s.subImpact = boolVal(m.get("subImpact"), s.subImpact);
            s.woofer = boolVal(m.get("woofer"), s.woofer);
            s.surroundOn = boolVal(m.get("surroundOn"), s.surroundOn);
            s.surroundAmt = Math.max(0, Math.min(100, Math.round(numVal(m.get("surroundAmt"), s.surroundAmt))));
            String sm = MiniJson.str(m.get("surroundMode"));
            if ("wide".equals(sm) || "cinema".equals(sm) || "close".equals(sm)) {
                s.surroundMode = sm;
            }
            s.air = boolVal(m.get("air"), s.air);
            s.vocalClarity = boolVal(m.get("vocalClarity"), s.vocalClarity);
            s.wideStage = boolVal(m.get("wideStage"), s.wideStage);
            s.loudnessComp = boolVal(m.get("loudnessComp"), s.loudnessComp);
            s.preamp = Math.max(-6f, Math.min(6f, numVal(m.get("preamp"), s.preamp)));
            s.punch = Math.max(0, Math.min(100, Math.round(numVal(m.get("punch"), s.punch))));
            return s;
        }
    }

    private static boolean boolVal(Object o, boolean def) {
        return o instanceof Boolean ? ((Boolean) o).booleanValue() : def;
    }

    private static float numVal(Object o, float def) {
        return o instanceof Number ? ((Number) o).floatValue() : def;
    }

    private VeloAudioDsp() {
    }

    // ------------------------------------------------------------------ pure DSP math (unit-tested)

    public static float clampGain(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return 0f;
        }
        float stepped = Math.round(v * 2f) / 2f;
        return Math.max(-15f, Math.min(15f, stepped));
    }

    public static String detectDeviceProfile(String model, String deviceOrBoard) {
        String s = ((model == null ? "" : model) + " " + (deviceOrBoard == null ? "" : deviceOrBoard))
                .toLowerCase(Locale.ROOT);
        if (s.contains("k100")) {
            return PROFILE_K100PM;
        }
        if (s.contains("k90") || s.contains("canoe")) {
            return PROFILE_K90PM;
        }
        return PROFILE_K90PM;
    }

    public static String detectRuntimeDeviceProfile() {
        String dev = (Build.DEVICE == null ? "" : Build.DEVICE) + " "
                + (Build.PRODUCT == null ? "" : Build.PRODUCT) + " "
                + (Build.BOARD == null ? "" : Build.BOARD);
        return detectDeviceProfile(Build.MODEL, dev);
    }

    public static String resolveProfile(State st, String detectedProfile) {
        if (st != null) {
            if (PROFILE_K100PM.equals(st.profile)) return PROFILE_K100PM;
            if (PROFILE_K90PM.equals(st.profile)) return PROFILE_K90PM;
        }
        return PROFILE_K100PM.equals(detectedProfile) ? PROFILE_K100PM : PROFILE_K90PM;
    }

    public static int presetIndex(String id) {
        if (id == null) return -1;
        for (int i = 0; i < PRESET_IDS.length; i++) {
            if (PRESET_IDS[i].equals(id)) {
                return i;
            }
        }
        return -1;
    }

    public static String presetName(String id) {
        int idx = presetIndex(id);
        return idx >= 0 ? PRESET_NAMES[idx] : PRESET_NAMES[PRESET_NAMES.length - 1];
    }

    public static String presetTag(String id) {
        int idx = presetIndex(id);
        return idx >= 0 ? PRESET_TAGS[idx] : "CUSTOM";
    }

    public static float[] presetCurve(String resolvedProfile, String presetId) {
        int idx = presetIndex(presetId);
        if (idx < 0) {
            idx = 0;
        }
        float[][] table = PROFILE_K100PM.equals(resolvedProfile) ? K100_PRESETS : K90_PRESETS;
        return Arrays.copyOf(table[idx], 10);
    }

    /** Volume-adaptive bass trim (Fletcher-Munson low-volume boost & max-volume anti-boom). */
    public static float adaptiveBassTrimDb(int streamVol, int maxVol) {
        if (maxVol <= 0) {
            return 0f;
        }
        // Map arbitrary Android maxVol (15, 16, 25, 150) onto 0..16 scale matching XDPER curve
        float v16 = (streamVol * 16f) / maxVol;
        if (v16 <= 3.1f) return 5.0f;
        if (v16 <= 6.1f) return 3.0f;
        if (v16 <= 10.1f) return 1.0f;
        if (v16 <= 13.1f) return 0.0f;
        return -2.0f;
    }

    /** Dynamic MBC sub-bass attack time (2.0 ms tight punch at 100% .. 10.0 ms warm bloom at 0%). */
    public static float mbcAttackMs(int punchPct) {
        int p = Math.max(0, Math.min(100, punchPct));
        return 10.0f - (p * 0.08f);
    }

    /** Dynamic MBC sub-bass release time (95 ms fast snap at 100% .. 215 ms deep sustain at 0%). */
    public static float mbcReleaseMs(int punchPct) {
        int p = Math.max(0, Math.min(100, punchPct));
        return 215.0f - (p * 1.2f);
    }

    /** Only hold system/session DSP when enabled AND Velo is visible or actively playing background media. */
    public static boolean shouldEngageDsp(boolean userEnabled, boolean appForeground, boolean bgMediaActive) {
        return userEnabled && (appForeground || bgMediaActive);
    }

    /**
     * 1.2.1: the address-bar (Capsule) DSP icon shows only while a page is really playing sound:
     * video or music on the active tab, or on a tab playing in the background. A page that merely
     * contains a paused player, an idle NTP, or DSP left switched on no longer keep it on the bar.
     */
    public static boolean shouldShowToolbarDsp(boolean isNtp, boolean tabMediaPlaying, boolean bgMediaPlaying) {
        return bgMediaPlaying || (!isNtp && tabMediaPlaying);
    }

    /**
     * 1.2.1: Floating quick-access "Chỉnh âm" pill surfaces automatically out in the open whenever audible
     * sound is actively playing on the current tab (unless dismissed for this host or covered by fullscreen/PiP/IME/overlays).
     */
    public static boolean shouldShowFloatingDspPill(boolean tabAudiblePlaying, boolean dismissedForHost,
                                                    boolean fullscreenVideo, boolean inPip,
                                                    boolean keyboardVisible, boolean overlayOpen) {
        return tabAudiblePlaying && !dismissedForHost && !fullscreenVideo
                && !inPip && !keyboardVisible && !overlayOpen;
    }

    public static float[] baseCurve(State st, String detectedProfile) {
        if (st == null) {
            return Arrays.copyOf(K90_PRESETS[0], 10);
        }
        if ("custom".equals(st.preset) && st.customGains != null && st.customGains.length == 10) {
            return Arrays.copyOf(st.customGains, 10);
        }
        return presetCurve(resolveProfile(st, detectedProfile), st.preset);
    }

    /** Computes the full 10-band composite frequency response curve in [-15.0, +15.0] dB. */
    public static float[] calcFinalGains(State st, float adaptiveTrimDb) {
        return calcFinalGains(st, detectRuntimeDeviceProfile(), adaptiveTrimDb);
    }

    public static float[] calcFinalGains(State st, String detectedProfile, float adaptiveTrimDb) {
        float[] g = baseCurve(st, detectedProfile);
        if (st == null) {
            return g;
        }
        if (st.bassEnh) {
            g[0] += 4f;
            g[1] += 4f;
            g[2] += 2f;
        }
        if (st.dynBass) {
            g[0] += 10f;
            g[1] += 8f;
            g[2] += 5f;
            g[3] += 2f;
        }
        if (st.subImpact) {
            g[0] += 5f;
            g[1] += 3f;
        }
        if (st.woofer) {
            g[0] += 4.5f;
            g[1] += 3.5f;
            g[2] -= 1.5f;
            g[3] -= 2.0f;
            g[4] -= 2.5f;
            g[8] += 1.5f;
            g[9] += 2.0f;
        }
        if (st.wideStage) {
            g[0] += 1.5f;
            g[1] += 1.0f;
            g[4] -= 1.0f;
            g[5] -= 1.0f;
            g[8] += 2.5f;
            g[9] += 3.0f;
        }
        if (st.vocalClarity) {
            g[3] += 2.5f;
            g[4] += 3.5f;
            g[5] += 3.0f;
            g[6] += 1.5f;
        }
        if (st.air) {
            g[8] += 2.0f;
            g[9] += 3.0f;
        }
        if (st.loudnessComp) {
            g[0] += 1.5f;
            g[1] += 1.0f;
            g[8] += 1.0f;
            g[9] += 1.5f;
        }
        if (st.adaptBass && Math.abs(adaptiveTrimDb) > 0.01f) {
            g[0] += adaptiveTrimDb;
            g[1] += adaptiveTrimDb * 0.75f;
            g[2] += adaptiveTrimDb * 0.35f;
        }
        for (int i = 0; i < 10; i++) {
            g[i] = clampGain(g[i]);
        }
        if (st.surroundOn && st.surroundAmt > 0) {
            float amt = Math.max(0f, Math.min(1f, st.surroundAmt / 100f));
            float[] mode = SUR_WIDE;
            if ("cinema".equals(st.surroundMode)) mode = SUR_CINEMA;
            else if ("close".equals(st.surroundMode)) mode = SUR_CLOSE;
            for (int i = 0; i < 10; i++) {
                g[i] = clampGain(g[i] + clampGain(mode[i] * amt));
            }
        }
        if (Math.abs(st.preamp) > 0.01f) {
            // Apply pre-gain with -0.5 dB headroom guard before brickwall limiter
            float shift = st.preamp - (st.preamp > 0f ? 0.5f : 0f);
            for (int i = 0; i < 10; i++) {
                g[i] = clampGain(g[i] + shift);
            }
        }
        return g;
    }

    public static float averageBassDb(float[] finalGains) {
        if (finalGains == null || finalGains.length < 3) {
            return 0f;
        }
        return finalGains[0] * 0.40f + finalGains[1] * 0.35f + finalGains[2] * 0.25f;
    }

    // ------------------------------------------------------------------ runtime singleton & audio hardware

    private static final Object LOCK = new Object();
    private static State cachedState;
    private static String detectedModelProfile;
    private static boolean appInForeground = false;
    private static boolean bgMediaPlaying = false;
    private static int extraPlayerSessionId = 0;

    private static Api28Backend globalBackend28;
    private static Api28Backend extraBackend28;
    private static LegacyBackend globalLegacy;
    private static boolean routeWatchRegistered = false;
    private static AudioDeviceCallback routeCallback;
    private static boolean volumeWatchRegistered = false;
    private static android.content.BroadcastReceiver volumeReceiver;
    private static int lastStreamVolume = -1;

    private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";

    private static void syncVolumeWatchLocked(final Context ctx, boolean want) {
        if (ctx == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        if (want) {
            if (volumeWatchRegistered) {
                return;
            }
            if (volumeReceiver == null) {
                volumeReceiver = new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, android.content.Intent intent) {
                        Context ref = appContextRef != null ? appContextRef : c;
                        if (ref == null) {
                            return;
                        }
                        synchronized (LOCK) {
                            State st = ensureStateLocked(ref);
                            boolean engaged = shouldEngageDsp(
                                    st.enabled, appInForeground, bgMediaPlaying || extraPlayerSessionId > 0);
                            if (!engaged || !st.adaptBass) {
                                return;
                            }
                            AudioManager am = (AudioManager) ref.getSystemService(Context.AUDIO_SERVICE);
                            if (am != null) {
                                int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                                if (vol != lastStreamVolume) {
                                    lastStreamVolume = vol;
                                    syncHardwareLocked(ref, false);
                                }
                            }
                        }
                    }
                };
            }
            try {
                android.content.IntentFilter filter = new android.content.IntentFilter(VOLUME_CHANGED_ACTION);
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(volumeReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    app.registerReceiver(volumeReceiver, filter);
                }
                volumeWatchRegistered = true;
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Volume receiver register skipped", e);
            }
        } else if (volumeWatchRegistered && volumeReceiver != null) {
            try {
                app.unregisterReceiver(volumeReceiver);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Volume receiver unregister skipped", e);
            }
            volumeWatchRegistered = false;
        }
    }

    private static Context appContextRef;

    public static State getState(Context ctx) {
        synchronized (LOCK) {
            return ensureStateLocked(ctx).copy();
        }
    }

    public static String summaryLine(Context ctx) {
        State st = getState(ctx);
        if (!st.enabled) {
            return "Đang tắt \u2022 10 dải EQ + Âm trầm ảo + Vòm 3D";
        }
        String prof = resolveProfile(st, getDetectedProfile()).toUpperCase(Locale.ROOT);
        String tag = presetName(st.preset);
        String sur = st.surroundOn ? (" \u2022 Vòm " + st.surroundAmt + "%") : "";
        return "Đang bật \u2022 " + tag + sur + " \u2022 " + prof;
    }

    public static String shortBadgeLabel(Context ctx) {
        State st = getState(ctx);
        return st.enabled ? presetTag(st.preset) : "DSP";
    }

    public static boolean isEnabled(Context ctx) {
        return getState(ctx).enabled;
    }

    public static String getDetectedProfile() {
        synchronized (LOCK) {
            if (detectedModelProfile == null) {
                detectedModelProfile = detectRuntimeDeviceProfile();
            }
            return detectedModelProfile;
        }
    }

    public static void updateState(Context ctx, State next) {
        if (ctx == null || next == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            appContextRef = app;
            cachedState = next.copy();
            SharedPreferences sp = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_STATE_JSON, cachedState.toJson()).apply();
            syncHardwareLocked(app, false);
        }
    }

    public static void onForegroundChanged(Context ctx, boolean foreground) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            appContextRef = app;
            if (appInForeground == foreground) {
                return;
            }
            appInForeground = foreground;
            if (cachedState != null && !cachedState.enabled
                    && globalBackend28 == null && extraBackend28 == null && globalLegacy == null) {
                return;
            }
        }
        // Offload SharedPreferences load + AudioEffect binder IPC off the UI thread during cold start.
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                synchronized (LOCK) {
                    if (appContextRef != null) {
                        syncHardwareLocked(appContextRef, false);
                    }
                }
            }
        });
    }

    public static void onBackgroundMediaChanged(Context ctx, boolean active) {
        if (ctx == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            appContextRef = app;
            if (bgMediaPlaying == active) {
                return;
            }
            bgMediaPlaying = active;
            syncHardwareLocked(app, false);
        }
    }

    /** Optional direct attachment for native MediaPlayer / VideoView audio session ID. */
    public static void attachPlayerSession(Context ctx, int audioSessionId) {
        if (ctx == null || audioSessionId <= 0) {
            return;
        }
        Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            appContextRef = app;
            if (extraPlayerSessionId == audioSessionId) {
                return;
            }
            releaseExtraSessionLocked();
            extraPlayerSessionId = audioSessionId;
            syncHardwareLocked(app, true);
        }
    }

    public static void detachPlayerSession(int audioSessionId) {
        synchronized (LOCK) {
            if (audioSessionId > 0 && extraPlayerSessionId == audioSessionId) {
                releaseExtraSessionLocked();
                extraPlayerSessionId = 0;
                if (appContextRef != null) {
                    syncHardwareLocked(appContextRef, false);
                }
            }
        }
    }

    private static State ensureStateLocked(Context ctx) {
        if (detectedModelProfile == null) {
            detectedModelProfile = detectRuntimeDeviceProfile();
        }
        if (cachedState == null) {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_STATE_JSON, null);
            cachedState = raw != null ? State.fromJson(raw, detectedModelProfile)
                    : State.defaults(detectedModelProfile);
        }
        return cachedState;
    }

    private static float currentAdaptiveTrimLocked(Context ctx, State st) {
        if (!st.adaptBass) {
            return 0f;
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return 0f;
        }
        int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        lastStreamVolume = vol;
        return adaptiveBassTrimDb(vol, max);
    }

    private static void syncHardwareLocked(Context ctx, boolean forceRebuild) {
        State st = ensureStateLocked(ctx);
        boolean engage = shouldEngageDsp(st.enabled, appInForeground, bgMediaPlaying || extraPlayerSessionId > 0);
        if (!engage) {
            releaseAllHardwareLocked(ctx);
            return;
        }
        ensureRouteWatchLocked(ctx);
        float trim = currentAdaptiveTrimLocked(ctx, st);
        float[] finalGains = calcFinalGains(st, detectedModelProfile, trim);

        boolean globalOk = false;
        if (Build.VERSION.SDK_INT >= 28) {
            if (forceRebuild && globalBackend28 != null) {
                globalBackend28.release();
                globalBackend28 = null;
            }
            if (globalBackend28 == null) {
                globalBackend28 = Api28Backend.create(0, finalGains, st.dynBass, st.punch);
            } else {
                globalOk = globalBackend28.update(finalGains, st.dynBass, st.punch);
                if (!globalOk) {
                    globalBackend28.release();
                    globalBackend28 = Api28Backend.create(0, finalGains, st.dynBass, st.punch);
                }
            }
            globalOk = globalBackend28 != null;

            // If a native VideoView/MediaPlayer session is active AND global session 0 was blocked by OEM, bind direct session
            if (!globalOk && extraPlayerSessionId > 0) {
                if (forceRebuild && extraBackend28 != null) {
                    extraBackend28.release();
                    extraBackend28 = null;
                }
                if (extraBackend28 == null) {
                    extraBackend28 = Api28Backend.create(extraPlayerSessionId, finalGains, st.dynBass, st.punch);
                } else if (!extraBackend28.update(finalGains, st.dynBass, st.punch)) {
                    extraBackend28.release();
                    extraBackend28 = Api28Backend.create(extraPlayerSessionId, finalGains, st.dynBass, st.punch);
                }
            } else if (globalOk && extraBackend28 != null) {
                // Avoid double-EQ when session 0 output mix is already active
                releaseExtraSessionLocked();
            }
        }

        if (!globalOk && extraBackend28 == null) {
            int targetSession = extraPlayerSessionId > 0 ? extraPlayerSessionId : 0;
            if (forceRebuild && globalLegacy != null) {
                globalLegacy.release();
                globalLegacy = null;
            }
            if (globalLegacy == null || globalLegacy.sessionId != targetSession) {
                if (globalLegacy != null) globalLegacy.release();
                globalLegacy = LegacyBackend.create(targetSession);
            }
            if (globalLegacy != null) {
                globalLegacy.update(finalGains, st.dynBass || st.bassEnh, st.surroundOn, st.surroundAmt);
            }
        } else if (globalLegacy != null) {
            globalLegacy.release();
            globalLegacy = null;
        }

        syncVolumeWatchLocked(ctx, st.adaptBass);
    }

    private static void ensureRouteWatchLocked(final Context ctx) {
        if (routeWatchRegistered) {
            return;
        }
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            routeCallback = new AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                    synchronized (LOCK) {
                        if (appContextRef != null) {
                            syncHardwareLocked(appContextRef, true);
                        }
                    }
                }

                @Override
                public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                    synchronized (LOCK) {
                        if (appContextRef != null) {
                            syncHardwareLocked(appContextRef, true);
                        }
                    }
                }
            };
            am.registerAudioDeviceCallback(routeCallback, new Handler(Looper.getMainLooper()));
            routeWatchRegistered = true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Audio route watcher registration skipped", e);
        }
    }

    private static void releaseExtraSessionLocked() {
        if (extraBackend28 != null) {
            extraBackend28.release();
            extraBackend28 = null;
        }
    }

    private static void releaseAllHardwareLocked(Context ctx) {
        syncVolumeWatchLocked(ctx, false);
        if (globalBackend28 != null) {
            globalBackend28.release();
            globalBackend28 = null;
        }
        releaseExtraSessionLocked();
        if (globalLegacy != null) {
            globalLegacy.release();
            globalLegacy = null;
        }
        if (routeWatchRegistered && ctx != null && routeCallback != null) {
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    am.unregisterAudioDeviceCallback(routeCallback);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Audio route watcher unregister skipped", e);
            }
            routeWatchRegistered = false;
            routeCallback = null;
        }
    }

    // ------------------------------------------------------------------ API 28+ DynamicsProcessing backend

    @TargetApi(28)
    private static final class Api28Backend {
        private DynamicsProcessing dp;
        private boolean lastDynBass;
        private int lastPunch;

        static Api28Backend create(int sessionId, float[] gains, boolean dynBass, int punch) {
            try {
                DynamicsProcessing.Config.Builder b = new DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        2,
                        true, 10,
                        true, 3,
                        false, 0,
                        true);
                b.setPreferredFrameDuration(10.0f);

                DynamicsProcessing.Eq eq = new DynamicsProcessing.Eq(true, true, 10);
                for (int i = 0; i < 10; i++) {
                    eq.setBand(i, new DynamicsProcessing.EqBand(true, FREQS[i], clampGain(gains[i])));
                }
                b.setPreEqAllChannelsTo(eq);
                b.setMbcAllChannelsTo(buildMbc(dynBass, punch));
                // Brickwall Limiter: attack=1ms, release=60ms, ratio=10:1, threshold=-2dB, postGain=0dB
                b.setLimiterAllChannelsTo(new DynamicsProcessing.Limiter(
                        true, true, 0, 1.0f, 60.0f, 10.0f, -2.0f, 0.0f));

                DynamicsProcessing effect = new DynamicsProcessing(0, sessionId, b.build());
                int rc = effect.setEnabled(true);
                if (rc != DynamicsProcessing.SUCCESS) {
                    effect.release();
                    return null;
                }
                Api28Backend out = new Api28Backend();
                out.dp = effect;
                out.lastDynBass = dynBass;
                out.lastPunch = punch;
                return out;
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "DynamicsProcessing session=" + sessionId + " unavailable", e);
                return null;
            }
        }

        private static DynamicsProcessing.Mbc buildMbc(boolean dynBass, int punch) {
            DynamicsProcessing.Mbc mbc = new DynamicsProcessing.Mbc(true, true, 3);
            float att = mbcAttackMs(punch);
            float rel = mbcReleaseMs(punch);
            float post = dynBass ? 2.5f : 0.0f;
            mbc.setBand(0, new DynamicsProcessing.MbcBand(
                    true, 120.0f, att, rel, 6.0f, -18.0f, 6.0f, -90.0f, 1.0f, 0.0f, post));
            mbc.setBand(1, new DynamicsProcessing.MbcBand(
                    true, 500.0f, 5.0f, 150.0f, 1.0f, 0.0f, 0.0f, -90.0f, 1.0f, 0.0f, 0.0f));
            mbc.setBand(2, new DynamicsProcessing.MbcBand(
                    true, 2000.0f, 5.0f, 150.0f, 1.0f, 0.0f, 0.0f, -90.0f, 1.0f, 0.0f, 0.0f));
            return mbc;
        }

        boolean update(float[] gains, boolean dynBass, int punch) {
            if (dp == null) {
                return false;
            }
            try {
                for (int i = 0; i < 10; i++) {
                    dp.setPreEqBandAllChannelsTo(i,
                            new DynamicsProcessing.EqBand(true, FREQS[i], clampGain(gains[i])));
                }
                if (dynBass != lastDynBass || punch != lastPunch) {
                    dp.setMbcAllChannelsTo(buildMbc(dynBass, punch));
                    lastDynBass = dynBass;
                    lastPunch = punch;
                }
                return true;
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "DynamicsProcessing live update failed", e);
                return false;
            }
        }

        void release() {
            if (dp != null) {
                try {
                    dp.setEnabled(false);
                    dp.release();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "DynamicsProcessing release skipped", e);
                }
                dp = null;
            }
        }
    }

    // ------------------------------------------------------------------ API 24-27 Fallback (Equalizer + BassBoost)

    private static final class LegacyBackend {
        final int sessionId;
        private Equalizer eq;
        private BassBoost bb;
        private Virtualizer virt;

        private LegacyBackend(int sessionId) {
            this.sessionId = sessionId;
        }

        static LegacyBackend create(int sessionId) {
            LegacyBackend b = new LegacyBackend(sessionId);
            try {
                b.eq = new Equalizer(0, sessionId);
                b.eq.setEnabled(true);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Fallback Equalizer unavailable", e);
                return null;
            }
            try {
                b.bb = new BassBoost(0, sessionId);
                b.bb.setEnabled(true);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Fallback BassBoost skipped", e);
            }
            try {
                b.virt = new Virtualizer(0, sessionId);
                b.virt.setEnabled(true);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Fallback Virtualizer skipped", e);
            }
            return b;
        }

        void update(float[] gains10, boolean bassActive, boolean surroundOn, int surroundAmt) {
            if (eq != null) {
                try {
                    short bands = eq.getNumberOfBands();
                    short[] range = eq.getBandLevelRange();
                    short minMb = range != null && range.length >= 2 ? range[0] : -1500;
                    short maxMb = range != null && range.length >= 2 ? range[1] : 1500;
                    for (short b = 0; b < bands; b++) {
                        float centerHz = eq.getCenterFreq(b) / 1000f;
                        float db = sampleGainAtHz(gains10, centerHz);
                        int mb = Math.max(minMb, Math.min(maxMb, Math.round(db * 100f)));
                        eq.setBandLevel(b, (short) mb);
                    }
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Fallback Equalizer update skipped", e);
                }
            }
            if (bb != null) {
                try {
                    float bassDb = Math.max(0f, averageBassDb(gains10));
                    short str = (short) (bassActive ? Math.min(1000, Math.round((bassDb / 15f) * 1000f)) : 0);
                    bb.setStrength(str);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Fallback BassBoost update skipped", e);
                }
            }
            if (virt != null) {
                try {
                    short str = (short) (surroundOn ? Math.min(1000, surroundAmt * 10) : 0);
                    virt.setStrength(str);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Fallback Virtualizer update skipped", e);
                }
            }
        }

        private static float sampleGainAtHz(float[] gains10, float hz) {
            if (hz <= FREQS[0]) return gains10[0];
            if (hz >= FREQS[9]) return gains10[9];
            for (int i = 0; i < 9; i++) {
                if (hz >= FREQS[i] && hz <= FREQS[i + 1]) {
                    float t = (hz - FREQS[i]) / Math.max(1f, FREQS[i + 1] - FREQS[i]);
                    return gains10[i] + (gains10[i + 1] - gains10[i]) * t;
                }
            }
            return 0f;
        }

        void release() {
            if (eq != null) {
                try { eq.release(); } catch (RuntimeException e) { VeloLog.w(TAG, "eq release", e); }
                eq = null;
            }
            if (bb != null) {
                try { bb.release(); } catch (RuntimeException e) { VeloLog.w(TAG, "bb release", e); }
                bb = null;
            }
            if (virt != null) {
                try { virt.release(); } catch (RuntimeException e) { VeloLog.w(TAG, "virt release", e); }
                virt = null;
            }
        }
    }
}

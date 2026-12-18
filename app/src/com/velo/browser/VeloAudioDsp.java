package com.velo.browser;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.BassBoost;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.Virtualizer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Velo 1.3.3 Built-in XEQ Audio Engine ("Âm thanh Velo"):
 * <ul>
 *   <li>Dual-stage {@link DynamicsProcessing} pipeline modes: {@code standard} (2x Pre+Post EQ),
 *       {@code pre_only} (Control), and {@code post_only} (Transparent).</li>
 *   <li>Multi-resolution Graphic EQ ({@code 5 / 10 / 13 / 21} bands) with logarithmic band resampling,
 *       plus 4-section RBJ Biquad Parametric EQ ({@code LF Low-Shelf, LMF Bell, HMF Bell, HF High-Shelf})
 *       synthesized onto a 35-band {@code 31.25 Hz .. 20 kHz} grid.</li>
 *   <li>All 26 official XEQ presets + Flat + Custom, plus direct import of {@code .xeq.json} and
 *       encrypted {@code .xeq.cjson} presets.</li>
 *   <li>3-Band Multiband Compressor ({@code Low / Mid / High} with editable crossovers, threshold,
 *       ratio, attack, release, in/out gain &amp; quick XEQ profiles) and Master Limiter.</li>
 *   <li>Input Gain, Dry Mix ({@code 0..100%}), L/R Stereo Balance, and configurable frame buffer.</li>
 *   <li>Smart Velo-scoped lifecycle: engages automatically when Velo is in foreground or playing media
 *       in background/PiP/Cinema, neutralizes conflicting legacy effects while active, and releases cleanly
 *       when Velo is idle in background.</li>
 * </ul>
 */
public final class VeloAudioDsp {

    private static final String TAG = "VeloAudioDsp";
    private static final String PREFS_NAME = "velo_audio_dsp_prefs";
    private static final String KEY_STATE_JSON = "xeq_state_v1";

    public static final String EQ_TYPE_GEQ = "GEQ";
    public static final String EQ_TYPE_PEQ = "PEQ";

    public static final String PIPELINE_STANDARD = "standard";
    public static final String PIPELINE_PRE_ONLY = "pre_only";
    public static final String PIPELINE_POST_ONLY = "post_only";

    public static final float[] BANDS_5 = {
            63.0f, 250.0f, 1000.0f, 4000.0f, 16000.0f
    };
    public static final String[] LABELS_5 = {
            "63", "250", "1K", "4K", "16K"
    };

    public static final float[] BANDS_10 = {
            31.25f, 62.5f, 141.0f, 250.0f, 500.0f, 1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f
    };
    public static final String[] LABELS_10 = {
            "31", "63", "125", "250", "500", "1K", "2K", "4K", "8K", "16K"
    };

    public static final float[] BANDS_13 = {
            31.25f, 62.5f, 141.0f, 250.0f, 400.0f, 630.0f, 1000.0f, 1600.0f, 2500.0f, 4000.0f, 6300.0f, 10000.0f, 16000.0f
    };
    public static final String[] LABELS_13 = {
            "31", "63", "125", "250", "400", "630", "1K", "1.6K", "2.5K", "4K", "6.3K", "10K", "16K"
    };

    public static final float[] BANDS_21 = {
            31.25f, 62.5f, 141.0f, 250.0f, 400.0f, 500.0f, 630.0f, 800.0f, 1000.0f, 1250.0f,
            1600.0f, 2000.0f, 2500.0f, 3150.0f, 4000.0f, 5000.0f, 6300.0f, 8000.0f, 10000.0f, 12500.0f, 16000.0f
    };
    public static final String[] LABELS_21 = {
            "31", "63", "125", "250", "400", "500", "630", "800", "1K", "1.25K",
            "1.6K", "2K", "2.5K", "3.15K", "4K", "5K", "6.3K", "8K", "10K", "12.5K", "16K"
    };

    public static final float[] PEQ_35 = {
            31.25f, 62.5f, 141.0f, 250.0f, 400.0f, 500.0f, 630.0f, 800.0f, 1000.0f, 1122.0f,
            1260.0f, 1414.0f, 1587.0f, 1782.0f, 2000.0f, 2245.0f, 2520.0f, 2828.0f, 3175.0f, 3564.0f,
            4000.0f, 4490.0f, 5040.0f, 5657.0f, 6350.0f, 7127.0f, 8000.0f, 8980.0f, 10079.0f, 11314.0f,
            12699.0f, 14254.0f, 16000.0f, 17959.0f, 20000.0f
    };

    public static final float[][] PEQ_FREQ_BOUNDS = {
            {31.25f, 141.0f},
            {141.0f, 1000.0f},
            {630.0f, 9000.0f},
            {7000.0f, 20000.0f}
    };

    // 26 official XEQ presets (in XEQ repository display order) + flat + custom = 28
    public static final String[] PRESET_IDS = {
            "vpower", "v1000", "dre", "master", "metal", "v500", "kick", "metal_xbass",
            "turbo_clarity", "turbo_xbass", "grunge", "pop_60", "pop_70", "pop_rock",
            "classic", "reggae", "dance", "fusion_pop", "prog_pop", "rnb",
            "samba", "soul", "v2000", "v250", "vol_x2", "vol_x3",
            "flat", "custom"
    };

    public static final String[] PRESET_NAMES = {
            "Vpower", "V1000", "Dre", "Master", "Metal", "V500", "Kick", "Metal xBass",
            "Turbo Clarity", "Turbo xBass", "Grunge", "Pop 60", "Pop 70", "Pop Rock",
            "Classic", "Reggae", "Dance", "Fusion Pop", "Prog Pop", "RnB",
            "Samba", "Soul", "V2000", "V250", "Volume x2", "Volume x3",
            "Phẳng 0 dB", "Tùy chỉnh"
    };

    public static final String[] PRESET_TAGS = {
            "VPWR", "V1K", "DRE", "MSTR", "METL", "V500", "KICK", "MXBS",
            "CLRT", "XBSS", "GRNG", "P60", "P70", "PRCK",
            "CLAS", "REGG", "DANC", "FPOP", "PROG", "RNB",
            "SAMB", "SOUL", "V2K", "V250", "VOL2", "VOL3",
            "FLAT", "XEQ"
    };

    private static final float[][] XEQ_PRESETS_10 = {
            {5.8f, 4.2f, 1.3f, -0.3f, -0.3f, -0.6f, 0.0f, 2.1f, 2.8f, 5.8f},     // Vpower
            {4.6f, 2.6f, 1.0f, -1.3f, -3.1f, -6.2f, -2.8f, -0.3f, 3.0f, 5.3f},   // V1000
            {5.2f, 1.0f, -1.3f, -5.6f, -2.8f, 2.3f, 0.3f, -0.1f, 3.3f, 6.6f},    // Dre
            {1.8f, 2.0f, 2.3f, 3.0f, 1.6f, 1.0f, 1.6f, 3.1f, 4.3f, 6.2f},        // Master
            {2.6f, 0.0f, -0.3f, -2.1f, -2.4f, -1.3f, -0.1f, 0.6f, 2.0f, 3.0f},   // Metal
            {4.6f, 2.6f, 1.8f, -1.3f, -4.3f, -1.0f, -0.3f, 1.3f, 3.0f, 5.3f},    // V500
            {6.3f, 2.5f, -4.2f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.3f, 4.3f},       // Kick
            {7.7f, 3.0f, -0.3f, -2.1f, -1.8f, 0.0f, -0.1f, 0.6f, 3.1f, 4.0f},    // Metal xBass
            {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.5f, 3.0f, 6.5f},        // Turbo Clarity
            {7.6f, 3.8f, -1.6f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f},       // Turbo xBass
            {1.1f, 2.6f, 1.1f, -0.1f, -0.6f, -1.6f, -1.1f, -0.3f, 0.8f, 2.3f},   // Grunge
            {1.0f, 1.0f, 1.8f, 1.1f, 0.0f, 1.0f, 4.0f, 1.6f, 1.0f, 5.0f},        // Pop 60
            {0.0f, 1.6f, 0.0f, -0.8f, 0.0f, 1.3f, 2.8f, 3.3f, 4.0f, 4.6f},       // Pop 70
            {1.1f, 0.6f, -0.8f, -2.4f, -1.3f, 0.0f, 0.0f, 1.3f, 1.1f, 0.6f},     // Pop Rock
            {-1.3f, -2.6f, -2.4f, -1.3f, -1.1f, 0.0f, 0.8f, 2.3f, 2.6f, 2.1f},   // Classic
            {1.9f, 1.4f, 0.0f, -1.9f, 0.0f, 1.8f, 2.4f, 1.3f, 1.3f, 2.4f},       // Reggae
            {5.3f, 3.0f, 0.1f, -0.8f, -1.0f, 0.0f, 3.1f, 1.8f, 0.0f, 2.8f},      // Dance
            {3.8f, 3.0f, 1.6f, 1.0f, 0.0f, -0.3f, -0.8f, 0.3f, 2.3f, 4.2f},      // Fusion Pop
            {3.1f, 2.8f, 1.1f, -0.3f, -1.6f, -2.4f, -3.4f, -3.1f, -1.1f, 2.0f},  // Prog Pop
            {3.6f, 1.0f, -1.3f, -3.0f, 0.8f, 1.1f, 2.6f, 2.8f, 4.0f, 5.3f},      // RnB
            {0.0f, 0.0f, -1.0f, -2.1f, -1.0f, 0.0f, 0.0f, 1.1f, 2.0f, 3.3f},     // Samba
            {1.6f, 3.1f, 3.8f, 2.6f, 0.0f, -1.8f, -0.6f, 1.6f, 4.3f, 5.6f},      // Soul
            {4.6f, 3.0f, 1.8f, -0.1f, -1.6f, -3.1f, -4.0f, -1.6f, 2.0f, 5.2f},   // V2000
            {4.6f, 2.0f, -2.8f, -6.4f, -3.1f, -0.3f, 1.0f, 2.0f, 3.0f, 5.3f},    // V250
            {3.0f, 3.0f, 3.0f, 3.0f, 3.0f, 3.0f, 3.0f, 3.0f, 3.0f, 3.0f},        // Volume x2
            {4.8f, 4.8f, 4.8f, 4.8f, 4.8f, 4.8f, 4.8f, 4.8f, 4.8f, 4.8f},        // Volume x3
            {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f},        // Flat
            {5.8f, 4.2f, 1.3f, -0.3f, -0.3f, -0.6f, 0.0f, 2.1f, 2.8f, 5.8f}      // Custom seed
    };

    public static final class PeqParams {
        public float lfFreqHz;
        public float lfGainDb;
        public float lmfFreqHz;
        public float lmfQ;
        public float lmfGainDb;
        public float hmfFreqHz;
        public float hmfQ;
        public float hmfGainDb;
        public float hfFreqHz;
        public float hfGainDb;

        public PeqParams(float lfFreq, float lfGain,
                         float lmfFreq, float lmfQ, float lmfGain,
                         float hmfFreq, float hmfQ, float hmfGain,
                         float hfFreq, float hfGain) {
            this.lfFreqHz = clampRange(lfFreq, PEQ_FREQ_BOUNDS[0][0], PEQ_FREQ_BOUNDS[0][1], 62.5f);
            this.lfGainDb = clampGain(lfGain, 15f);
            this.lmfFreqHz = clampRange(lmfFreq, PEQ_FREQ_BOUNDS[1][0], PEQ_FREQ_BOUNDS[1][1], 400.0f);
            this.lmfQ = clampRange(lmfQ, 0.4f, 2.0f, 1.0f);
            this.lmfGainDb = clampGain(lmfGain, 15f);
            this.hmfFreqHz = clampRange(hmfFreq, PEQ_FREQ_BOUNDS[2][0], PEQ_FREQ_BOUNDS[2][1], 2520.0f);
            this.hmfQ = clampRange(hmfQ, 0.4f, 4.0f, 1.0f);
            this.hmfGainDb = clampGain(hmfGain, 15f);
            this.hfFreqHz = clampRange(hfFreq, PEQ_FREQ_BOUNDS[3][0], PEQ_FREQ_BOUNDS[3][1], 12699.0f);
            this.hfGainDb = clampGain(hfGain, 15f);
        }

        public static PeqParams defaults() {
            return new PeqParams(62.5f, 0.0f, 400.0f, 1.0f, 0.0f, 2520.0f, 1.0f, 0.0f, 12699.0f, 0.0f);
        }

        public PeqParams copy() {
            return new PeqParams(lfFreqHz, lfGainDb, lmfFreqHz, lmfQ, lmfGainDb,
                    hmfFreqHz, hmfQ, hmfGainDb, hfFreqHz, hfGainDb);
        }

        public float bandFreq(int idx) {
            if (idx == 0) return lfFreqHz;
            if (idx == 1) return lmfFreqHz;
            if (idx == 2) return hmfFreqHz;
            return hfFreqHz;
        }

        public float bandGain(int idx) {
            if (idx == 0) return lfGainDb;
            if (idx == 1) return lmfGainDb;
            if (idx == 2) return hmfGainDb;
            return hfGainDb;
        }

        public void setBandFreqGain(int idx, float freq, float gain, float maxDb) {
            int b = Math.max(0, Math.min(3, idx));
            float cf = clampRange(freq, PEQ_FREQ_BOUNDS[b][0], PEQ_FREQ_BOUNDS[b][1], bandFreq(b));
            float cg = clampGain(gain, maxDb);
            if (b == 0) {
                lfFreqHz = cf;
                lfGainDb = cg;
            } else if (b == 1) {
                lmfFreqHz = cf;
                lmfGainDb = cg;
            } else if (b == 2) {
                hmfFreqHz = cf;
                hmfGainDb = cg;
            } else {
                hfFreqHz = cf;
                hfGainDb = cg;
            }
        }
    }

    public static final class MbcBand {
        public boolean active = true;
        public float cutoffHz;
        public float attackMs = 1.0f;
        public float releaseMs = 150.0f;
        public float ratio = 8.0f;
        public float thresholdDb = -14.0f;
        public float kneeWidthDb = 1.0f;
        public float noiseGateDb = -120.0f;
        public float preGainDb = 2.0f;
        public float postGainDb = 5.0f;

        public MbcBand(float cutoffHz) {
            this.cutoffHz = cutoffHz;
        }

        public MbcBand copy() {
            MbcBand c = new MbcBand(cutoffHz);
            c.active = active;
            c.attackMs = attackMs;
            c.releaseMs = releaseMs;
            c.ratio = ratio;
            c.thresholdDb = thresholdDb;
            c.kneeWidthDb = kneeWidthDb;
            c.noiseGateDb = noiseGateDb;
            c.preGainDb = preGainDb;
            c.postGainDb = postGainDb;
            return c;
        }
    }

    public static final class State {
        public boolean enabled = false;
        public boolean eqActive = true;
        public String eqType = EQ_TYPE_GEQ;
        public int bandMode = 10;
        public String preset = "vpower";
        public String importedName = "";
        public float[] gains = presetCurve10("vpower");
        public PeqParams peq = PeqParams.defaults();

        // XEQ pipeline & dynamic range
        public String pipelineMode = PIPELINE_STANDARD;
        public boolean extendedDynamic = true; // +/-10 dB default (unclips all 26 XEQ presets); false = +/-5 dB
        public float inputGainDb = 0.0f;
        public float dryMixPct = 0.0f;
        public float balancePct = 0.0f;
        public int bufferFrames = 0; // 0 (auto), 2048, 4096, 8192

        // XEQ 3-Band MBC (Low / Mid / High)
        public boolean mbcEnabled = true;
        public MbcBand[] mbcBands = defaultMbcBands();

        // XEQ Master Limiter
        public boolean limiterEnabled = true;
        public float limAttackMs = 30.0f;
        public float limReleaseMs = 300.0f;
        public float limRatio = 3.0f;
        public float limThresholdDb = -4.0f;
        public float limPostGainDb = 0.0f;

        public static State defaults() {
            return new State();
        }

        public float gainRangeDb() {
            return extendedDynamic ? 10.0f : 5.0f;
        }

        public void setBandMode(int nextMode) {
            int valid = normalizeBandMode(nextMode);
            float[] srcFreqs = freqsForBandMode(this.bandMode);
            float[] dstFreqs = freqsForBandMode(valid);
            if (this.gains == null || this.gains.length != srcFreqs.length) {
                this.gains = resampleBands(presetCurve10(this.preset), BANDS_10, dstFreqs);
            } else if (valid != this.bandMode) {
                this.gains = resampleBands(this.gains, srcFreqs, dstFreqs);
            }
            this.bandMode = valid;
        }

        public State copy() {
            State c = new State();
            c.enabled = enabled;
            c.eqActive = eqActive;
            c.eqType = eqType;
            c.bandMode = normalizeBandMode(bandMode);
            c.preset = preset;
            c.importedName = importedName == null ? "" : importedName;
            float[] expected = freqsForBandMode(c.bandMode);
            c.gains = (gains != null && gains.length == expected.length)
                    ? Arrays.copyOf(gains, gains.length)
                    : resampleBands(presetCurve10(preset), BANDS_10, expected);
            c.peq = peq != null ? peq.copy() : PeqParams.defaults();
            c.pipelineMode = normalizePipeline(pipelineMode);
            c.extendedDynamic = extendedDynamic;
            c.inputGainDb = inputGainDb;
            c.dryMixPct = dryMixPct;
            c.balancePct = balancePct;
            c.bufferFrames = normalizeBufferFrames(bufferFrames);
            c.mbcEnabled = mbcEnabled;
            c.mbcBands = new MbcBand[3];
            MbcBand[] defMbc = defaultMbcBands();
            for (int i = 0; i < 3; i++) {
                c.mbcBands[i] = (mbcBands != null && i < mbcBands.length && mbcBands[i] != null)
                        ? mbcBands[i].copy() : defMbc[i];
            }
            c.limiterEnabled = limiterEnabled;
            c.limAttackMs = limAttackMs;
            c.limReleaseMs = limReleaseMs;
            c.limRatio = limRatio;
            c.limThresholdDb = limThresholdDb;
            c.limPostGainDb = limPostGainDb;
            return c;
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder(640);
            sb.append('{');
            sb.append("\"enabled\":").append(enabled).append(',');
            sb.append("\"eqActive\":").append(eqActive).append(',');
            sb.append("\"eqType\":").append(MiniJson.quote(eqType)).append(',');
            sb.append("\"bandMode\":").append(bandMode).append(',');
            sb.append("\"preset\":").append(MiniJson.quote(preset)).append(',');
            sb.append("\"importedName\":").append(MiniJson.quote(importedName == null ? "" : importedName)).append(',');
            sb.append("\"gains\":[");
            float[] g = gains != null ? gains : presetCurve10("vpower");
            for (int i = 0; i < g.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(g[i]);
            }
            sb.append("],");
            PeqParams p = peq != null ? peq : PeqParams.defaults();
            sb.append("\"peq\":[")
                    .append(p.lfFreqHz).append(',').append(p.lfGainDb).append(',')
                    .append(p.lmfFreqHz).append(',').append(p.lmfQ).append(',').append(p.lmfGainDb).append(',')
                    .append(p.hmfFreqHz).append(',').append(p.hmfQ).append(',').append(p.hmfGainDb).append(',')
                    .append(p.hfFreqHz).append(',').append(p.hfGainDb)
                    .append("],");
            sb.append("\"pipelineMode\":").append(MiniJson.quote(pipelineMode)).append(',');
            sb.append("\"extendedDynamic\":").append(extendedDynamic).append(',');
            sb.append("\"inputGainDb\":").append(inputGainDb).append(',');
            sb.append("\"dryMixPct\":").append(dryMixPct).append(',');
            sb.append("\"balancePct\":").append(balancePct).append(',');
            sb.append("\"bufferFrames\":").append(bufferFrames).append(',');
            sb.append("\"mbcEnabled\":").append(mbcEnabled).append(',');
            sb.append("\"mbc\":[");
            for (int i = 0; i < 3; i++) {
                if (i > 0) sb.append(',');
                MbcBand b = mbcBands[i];
                sb.append('{')
                        .append("\"a\":").append(b.active).append(',')
                        .append("\"c\":").append(b.cutoffHz).append(',')
                        .append("\"at\":").append(b.attackMs).append(',')
                        .append("\"rl\":").append(b.releaseMs).append(',')
                        .append("\"ra\":").append(b.ratio).append(',')
                        .append("\"th\":").append(b.thresholdDb).append(',')
                        .append("\"kn\":").append(b.kneeWidthDb).append(',')
                        .append("\"ng\":").append(b.noiseGateDb).append(',')
                        .append("\"ig\":").append(b.preGainDb).append(',')
                        .append("\"og\":").append(b.postGainDb)
                        .append('}');
            }
            sb.append("],");
            sb.append("\"limiterEnabled\":").append(limiterEnabled).append(',');
            sb.append("\"limAttackMs\":").append(limAttackMs).append(',');
            sb.append("\"limReleaseMs\":").append(limReleaseMs).append(',');
            sb.append("\"limRatio\":").append(limRatio).append(',');
            sb.append("\"limThresholdDb\":").append(limThresholdDb).append(',');
            sb.append("\"limPostGainDb\":").append(limPostGainDb);
            sb.append('}');
            return sb.toString();
        }

        public static State fromJson(String json) {
            State s = defaults();
            Map<String, Object> m = MiniJson.obj(MiniJson.parse(json));
            if (m == null) {
                return s;
            }
            s.enabled = boolVal(m.get("enabled"), s.enabled);
            s.eqActive = boolVal(m.get("eqActive"), s.eqActive);
            String et = MiniJson.str(m.get("eqType"));
            s.eqType = EQ_TYPE_PEQ.equals(et) ? EQ_TYPE_PEQ : EQ_TYPE_GEQ;
            s.bandMode = normalizeBandMode(Math.round(numVal(m.get("bandMode"), 10f)));
            String pr = MiniJson.str(m.get("preset"));
            if (presetIndex(pr) >= 0) {
                s.preset = pr;
            }
            String imp = MiniJson.str(m.get("importedName"));
            s.importedName = imp != null ? imp : "";
            int expectedLen = freqsForBandMode(s.bandMode).length;
            List<Object> arr = MiniJson.arr(m.get("gains"));
            if (arr != null && arr.size() == expectedLen) {
                s.gains = new float[expectedLen];
                for (int i = 0; i < expectedLen; i++) {
                    s.gains[i] = clampGain(numVal(arr.get(i), 0f), 15f);
                }
            } else if (arr != null && arr.size() == 10) {
                float[] g10 = new float[10];
                for (int i = 0; i < 10; i++) {
                    g10[i] = clampGain(numVal(arr.get(i), 0f), 15f);
                }
                s.gains = resampleBands(g10, BANDS_10, freqsForBandMode(s.bandMode));
            } else {
                s.gains = resampleBands(presetCurve10(s.preset), BANDS_10, freqsForBandMode(s.bandMode));
            }
            List<Object> peqArr = MiniJson.arr(m.get("peq"));
            if (peqArr != null && peqArr.size() == 10) {
                s.peq = new PeqParams(
                        numVal(peqArr.get(0), 62.5f), numVal(peqArr.get(1), 0f),
                        numVal(peqArr.get(2), 400f), numVal(peqArr.get(3), 1f), numVal(peqArr.get(4), 0f),
                        numVal(peqArr.get(5), 2520f), numVal(peqArr.get(6), 1f), numVal(peqArr.get(7), 0f),
                        numVal(peqArr.get(8), 12699f), numVal(peqArr.get(9), 0f)
                );
            }
            s.pipelineMode = normalizePipeline(MiniJson.str(m.get("pipelineMode")));
            s.extendedDynamic = boolVal(m.get("extendedDynamic"), true);
            s.inputGainDb = clampRange(numVal(m.get("inputGainDb"), 0f), -15f, 15f, 0f);
            s.dryMixPct = clampRange(numVal(m.get("dryMixPct"), 0f), 0f, 100f, 0f);
            s.balancePct = clampRange(numVal(m.get("balancePct"), 0f), -100f, 100f, 0f);
            s.bufferFrames = normalizeBufferFrames(Math.round(numVal(m.get("bufferFrames"), 0f)));
            s.mbcEnabled = boolVal(m.get("mbcEnabled"), true);
            List<Object> mbcArr = MiniJson.arr(m.get("mbc"));
            if (mbcArr != null && mbcArr.size() == 3) {
                for (int i = 0; i < 3; i++) {
                    Map<String, Object> bm = MiniJson.obj(mbcArr.get(i));
                    if (bm != null) {
                        MbcBand b = s.mbcBands[i];
                        b.active = boolVal(bm.get("a"), true);
                        b.cutoffHz = clampRange(numVal(bm.get("c"), b.cutoffHz), 20f, 20000f, b.cutoffHz);
                        b.attackMs = clampRange(numVal(bm.get("at"), b.attackMs), 0.1f, 200f, b.attackMs);
                        b.releaseMs = clampRange(numVal(bm.get("rl"), b.releaseMs), 10f, 1000f, b.releaseMs);
                        b.ratio = clampRange(numVal(bm.get("ra"), b.ratio), 1f, 50f, b.ratio);
                        b.thresholdDb = clampRange(numVal(bm.get("th"), b.thresholdDb), -100f, 0f, b.thresholdDb);
                        b.kneeWidthDb = clampRange(numVal(bm.get("kn"), b.kneeWidthDb), 0f, 24f, b.kneeWidthDb);
                        b.noiseGateDb = clampRange(numVal(bm.get("ng"), b.noiseGateDb), -120f, 0f, b.noiseGateDb);
                        b.preGainDb = clampRange(numVal(bm.get("ig"), b.preGainDb), -20f, 20f, b.preGainDb);
                        b.postGainDb = clampRange(numVal(bm.get("og"), b.postGainDb), -20f, 20f, b.postGainDb);
                    }
                }
            }
            s.limiterEnabled = boolVal(m.get("limiterEnabled"), true);
            s.limAttackMs = clampRange(numVal(m.get("limAttackMs"), 30f), 0.1f, 200f, 30f);
            s.limReleaseMs = clampRange(numVal(m.get("limReleaseMs"), 300f), 10f, 1000f, 300f);
            s.limRatio = clampRange(numVal(m.get("limRatio"), 3f), 1f, 50f, 3f);
            s.limThresholdDb = clampRange(numVal(m.get("limThresholdDb"), -4f), -60f, 0f, -4f);
            s.limPostGainDb = clampRange(numVal(m.get("limPostGainDb"), 0f), -20f, 20f, 0f);
            return s;
        }
    }

    private VeloAudioDsp() {
    }

    // ------------------------------------------------------------------ pure XEQ DSP math (unit-tested)

    public static MbcBand[] defaultMbcBands() {
        return new MbcBand[]{
                new MbcBand(120.0f),
                new MbcBand(1200.0f),
                new MbcBand(20000.0f)
        };
    }

    public static void applyMbcProfile(State st, String profileId) {
        if (st == null || st.mbcBands == null || st.mbcBands.length < 3) {
            return;
        }
        st.mbcEnabled = true;
        MbcBand[] def = defaultMbcBands();
        float x0 = st.mbcBands[0].cutoffHz;
        float x1 = st.mbcBands[1].cutoffHz;
        for (int i = 0; i < 3; i++) {
            st.mbcBands[i] = def[i];
        }
        st.mbcBands[0].cutoffHz = clampRange(x0, 60f, 1200f, 120f);
        st.mbcBands[1].cutoffHz = clampRange(x1, Math.max(1200f, st.mbcBands[0].cutoffHz + 1f), 6000f, 1200f);
        st.mbcBands[2].cutoffHz = 20000f;

        if ("fast_loud".equals(profileId)) {
            for (int i = 0; i < 3; i++) {
                MbcBand b = st.mbcBands[i];
                b.attackMs = 1f;
                b.releaseMs = 150f;
                b.ratio = 10f;
                b.thresholdDb = -20f;
                b.preGainDb = -7f;
                b.postGainDb = 5f;
            }
        } else if ("bass".equals(profileId)) {
            for (int i = 0; i < 3; i++) {
                MbcBand b = st.mbcBands[i];
                b.attackMs = 15f;
                b.releaseMs = 150f;
                b.ratio = 10f;
                b.thresholdDb = -20f;
                b.kneeWidthDb = 2f;
                b.preGainDb = i < 2 ? -7f : -5f;
                b.postGainDb = i < 2 ? 7f : 5f;
            }
        } else if ("vocal".equals(profileId)) {
            for (int i = 0; i < 2; i++) {
                MbcBand b = st.mbcBands[i];
                b.attackMs = 20f;
                b.releaseMs = 100f;
                b.ratio = 10f;
                b.thresholdDb = -20f;
                b.kneeWidthDb = 0.5f;
                b.preGainDb = -4f;
                b.postGainDb = 3f;
            }
            MbcBand hi = st.mbcBands[2];
            hi.attackMs = 2f;
            hi.releaseMs = 50f;
            hi.ratio = 10f;
            hi.thresholdDb = -8f;
            hi.kneeWidthDb = 0.5f;
            hi.preGainDb = -3f;
            hi.postGainDb = 2f;
        }
    }

    public static int normalizeBandMode(int mode) {
        if (mode == 5 || mode == 10 || mode == 13 || mode == 21) {
            return mode;
        }
        return 10;
    }

    public static String normalizePipeline(String mode) {
        if (PIPELINE_PRE_ONLY.equals(mode) || PIPELINE_POST_ONLY.equals(mode)) {
            return mode;
        }
        return PIPELINE_STANDARD;
    }

    public static int normalizeBufferFrames(int frames) {
        if (frames == 2048 || frames == 4096 || frames == 8192) {
            return frames;
        }
        return 0;
    }

    public static boolean usesPreEq(String pipelineMode) {
        return !PIPELINE_POST_ONLY.equals(pipelineMode);
    }

    public static boolean usesPostEq(String pipelineMode) {
        return !PIPELINE_PRE_ONLY.equals(pipelineMode);
    }

    public static float[] freqsForBandMode(int bandMode) {
        if (bandMode == 5) return BANDS_5;
        if (bandMode == 13) return BANDS_13;
        if (bandMode == 21) return BANDS_21;
        return BANDS_10;
    }

    public static String[] labelsForBandMode(int bandMode) {
        if (bandMode == 5) return LABELS_5;
        if (bandMode == 13) return LABELS_13;
        if (bandMode == 21) return LABELS_21;
        return LABELS_10;
    }

    public static float clampRange(float v, float lo, float hi, float fallback) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return fallback;
        }
        return Math.max(lo, Math.min(hi, v));
    }

    public static float clampGain(float v) {
        return clampGain(v, 15f);
    }

    public static float clampGain(float v, float limitDb) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return 0f;
        }
        float lim = Math.max(1f, Math.abs(limitDb));
        float stepped = Math.round(v * 10f) / 10f;
        return Math.max(-lim, Math.min(lim, stepped));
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
        return idx >= 0 ? PRESET_TAGS[idx] : "XEQ";
    }

    public static float[] presetCurve10(String presetId) {
        int idx = presetIndex(presetId);
        if (idx < 0) {
            idx = 0;
        }
        return Arrays.copyOf(XEQ_PRESETS_10[idx], 10);
    }

    /**
     * Exact XEQ logarithmic band resampling (matching {@code t9.g} in XEQ Equalizer):
     * exact match within 0.1 Hz, endpoint clamp outside source span, log10(f) interpolation rounded to 0.1 dB.
     */
    public static float[] resampleBands(float[] srcGains, float[] srcFreqs, float[] dstFreqs) {
        if (dstFreqs == null || dstFreqs.length == 0) {
            return new float[0];
        }
        int dstLen = dstFreqs.length;
        if (srcGains == null || srcFreqs == null || srcGains.length != srcFreqs.length || srcGains.length == 0) {
            return new float[dstLen];
        }
        int srcLen = srcFreqs.length;
        if (srcFreqs == dstFreqs) {
            return Arrays.copyOf(srcGains, srcLen);
        }
        float[] out = new float[dstLen];
        for (int i = 0; i < dstLen; i++) {
            float f = dstFreqs[i];
            int exact = -1;
            for (int j = 0; j < srcLen; j++) {
                if (Math.abs(srcFreqs[j] - f) < 0.1f) {
                    exact = j;
                    break;
                }
            }
            if (exact >= 0) {
                out[i] = srcGains[exact];
            } else if (f <= srcFreqs[0]) {
                out[i] = srcGains[0];
            } else if (f >= srcFreqs[srcLen - 1]) {
                out[i] = srcGains[srcLen - 1];
            } else {
                int seg = -1;
                for (int j = 0; j < srcLen - 1; j++) {
                    if (srcFreqs[j] < f && srcFreqs[j + 1] > f) {
                        seg = j;
                        break;
                    }
                }
                if (seg >= 0) {
                    double logF = Math.log10(f);
                    double log0 = Math.log10(srcFreqs[seg]);
                    double log1 = Math.log10(srcFreqs[seg + 1]);
                    float t = (float) ((logF - log0) / (log1 - log0));
                    float v = srcGains[seg] + (srcGains[seg + 1] - srcGains[seg]) * t;
                    out[i] = Math.round(v * 10.0f) / 10.0f;
                }
            }
        }
        return out;
    }

    /** RBJ Audio EQ Cookbook digital biquad section (matching {@code qq1.a} in XEQ Equalizer). */
    public static final class Biquad {
        private final double b0;
        private final double b1;
        private final double b2;
        private final double a1;
        private final double a2;
        private final double sampleRate;

        private Biquad(double b0, double b1, double b2, double a0, double a1, double a2, double sr) {
            this.b0 = b0 / a0;
            this.b1 = b1 / a0;
            this.b2 = b2 / a0;
            this.a1 = a1 / a0;
            this.a2 = a2 / a0;
            this.sampleRate = sr;
        }

        public static Biquad bell(float freqHz, float gainDb, float q, float sampleRate) {
            double sr = sampleRate;
            double f = Math.min(freqHz, 0.475d * sr);
            double a = Math.pow(10.0d, gainDb / 40.0d);
            double w0 = (f * 6.283185307179586d) / sr;
            double cos = Math.cos(w0);
            double alpha = Math.sin(w0) / (Math.max(0.2f, q) * 2.0d);
            double alphaMul = alpha * a;
            double neg2Cos = cos * (-2.0d);
            double alphaDiv = alpha / a;
            return new Biquad(1.0d + alphaMul, neg2Cos, 1.0d - alphaMul,
                    1.0d + alphaDiv, neg2Cos, 1.0d - alphaDiv, sr);
        }

        public static Biquad shelf(float freqHz, float gainDb, float sampleRate, boolean highShelf) {
            double sr = sampleRate;
            double f = Math.min(freqHz, 0.475d * sr);
            double a = Math.pow(10.0d, gainDb / 40.0d);
            double w0 = (f * 6.283185307179586d) / sr;
            double cos = Math.cos(w0);
            double beta = Math.sqrt(a) * 2.0d * (Math.sin(w0) / 2.0d) * 1.4142135623730951d;
            double ap1 = a + 1.0d;
            double am1 = a - 1.0d;
            double am1Cos = am1 * cos;
            double ap1Cos = cos * ap1;
            if (highShelf) {
                double p = ap1 + am1Cos;
                double m = ap1 - am1Cos;
                return new Biquad((p + beta) * a, (am1 + ap1Cos) * (-2.0d) * a, (p - beta) * a,
                        m + beta, (am1 - ap1Cos) * 2.0d, m - beta, sr);
            }
            double m = ap1 - am1Cos;
            double p = ap1 + am1Cos;
            return new Biquad((m + beta) * a, (am1 - ap1Cos) * a * 2.0d, (m - beta) * a,
                    p + beta, (am1 + ap1Cos) * (-2.0d), p - beta, sr);
        }

        public float responseDb(float freqHz) {
            double w = (Math.min(freqHz, 0.499d * sampleRate) * 6.283185307179586d) / sampleRate;
            double cos1 = Math.cos(w);
            double sin1 = Math.sin(w);
            double w2 = w * 2.0d;
            double cos2 = Math.cos(w2);
            double sin2 = Math.sin(w2);
            double nr = b0 + b1 * cos1 + b2 * cos2;
            double ni = -(b1 * sin1) - (b2 * sin2);
            double dr = 1.0d + a1 * cos1 + a2 * cos2;
            double di = -(a1 * sin1) - (a2 * sin2);
            double mag2 = ((nr * nr) + (ni * ni)) / Math.max(1.0E-20d, (dr * dr) + (di * di));
            return (float) (Math.log10(Math.max(1.0E-20d, mag2)) * 10.0d);
        }
    }

    public static Biquad[] buildPeqBiquads(PeqParams p, float sampleRate, float limitDb) {
        PeqParams peq = p != null ? p : PeqParams.defaults();
        float sr = (!Float.isNaN(sampleRate) && !Float.isInfinite(sampleRate) && sampleRate >= 32000f)
                ? sampleRate : 48000f;
        float lim = Math.max(1f, Math.abs(limitDb));
        return new Biquad[]{
                Biquad.shelf(peq.lfFreqHz, clampRange(peq.lfGainDb, -lim, lim, 0f), sr, false),
                Biquad.bell(peq.lmfFreqHz, clampRange(peq.lmfGainDb, -lim, lim, 0f), peq.lmfQ, sr),
                Biquad.bell(peq.hmfFreqHz, clampRange(peq.hmfGainDb, -lim, lim, 0f), peq.hmfQ, sr),
                Biquad.shelf(peq.hfFreqHz, clampRange(peq.hfGainDb, -lim, lim, 0f), sr, true)
        };
    }

    public static float evalPeqDbAt(Biquad[] biquads, float freqHz, float limitDb) {
        if (biquads == null || freqHz <= 0f || Float.isNaN(freqHz) || Float.isInfinite(freqHz)) {
            return 0f;
        }
        double sum = 0.0d;
        for (int i = 0; i < biquads.length; i++) {
            sum += biquads[i].responseDb(freqHz);
        }
        float lim = Math.max(1f, Math.abs(limitDb));
        return (float) Math.max(-lim, Math.min(lim, sum));
    }

    /** Synthesizes the 4-band Parametric EQ onto XEQ's 35-band grid using 16-point geometric integration. */
    public static float[] synthesizePeq35(PeqParams peq, float sampleRate, float limitDb) {
        Biquad[] bq = buildPeqBiquads(peq, sampleRate, limitDb);
        float[] out = new float[PEQ_35.length];
        float prevF = 20.0f;
        for (int i = 0; i < PEQ_35.length; i++) {
            float endF = PEQ_35[i];
            double ratio = endF / prevF;
            double acc = 0.0d;
            for (int k = 0; k < 16; k++) {
                float sampleF = (float) (Math.pow(ratio, (k + 0.5d) / 16.0d) * prevF);
                acc += evalPeqDbAt(bq, sampleF, limitDb);
            }
            out[i] = (float) (acc / 16.0d);
            prevF = endF;
        }
        return out;
    }

    /** XEQ Dry Mix &amp; dynamic range band gain ({@code ub0.c} parity). */
    public static float effectiveBandGain(float rawGainDb, float dryMixPct, boolean eqActive, float limitDb) {
        if (!eqActive) {
            return 0.0f;
        }
        float dry = clampRange(dryMixPct, 0f, 100f, 0f);
        float scaled = (1.0f - (dry / 100.0f)) * rawGainDb;
        float lim = Math.max(1f, Math.abs(limitDb));
        return Math.max(-lim, Math.min(lim, scaled));
    }

    /** XEQ Stereo Input Gain + L/R Balance attenuation ({@code ub0.v} parity). */
    public static float[] calcChannelInputGains(float inputGainDb, float balancePct) {
        float in = clampRange(inputGainDb, -20f, 20f, 0f);
        float bal = clampRange(balancePct, -100f, 100f, 0f);
        float left = bal >= 0.0f ? (in - bal) : in;
        float right = bal <= 0.0f ? (in + bal) : in;
        return new float[]{left, right};
    }

    /** Monotonically increasing 3-band MBC cutoffs ({@code ub0.B} parity). */
    public static float[] sanitizedMbcCutoffs(State st) {
        float[] out = {120.0f, 1200.0f, 20000.0f};
        if (st != null && st.mbcBands != null && st.mbcBands.length >= 3) {
            for (int i = 0; i < 3; i++) {
                if (st.mbcBands[i] != null) {
                    out[i] = clampRange(st.mbcBands[i].cutoffHz, 20f, 20000f, out[i]);
                }
            }
        }
        for (int i = 1; i < 3; i++) {
            if (out[i] <= out[i - 1]) {
                out[i] = Math.min(20000.0f, out[i - 1] + 1.0f);
            }
        }
        return out;
    }

    public static float nativeOutputSampleRate() {
        try {
            int sr = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
            if (sr >= 32000) {
                return sr;
            }
        } catch (RuntimeException e) {
            // Desktop unit-test JVM stub or restricted HAL: default 48 kHz
            if (e.getMessage() == null || !e.getMessage().contains("Stub")) {
                VeloLog.w(TAG, "Native sample rate fallback to 48 kHz", e);
            }
        }
        return 48000.0f;
    }

    public static float[] activeEngineFreqs(State st) {
        if (st != null && EQ_TYPE_PEQ.equals(st.eqType)) {
            return PEQ_35;
        }
        return freqsForBandMode(st != null ? st.bandMode : 10);
    }

    public static float[] activeEffectiveGains(State st, float sampleRate) {
        if (st == null) {
            return new float[10];
        }
        float lim = st.gainRangeDb();
        float[] raw;
        if (EQ_TYPE_PEQ.equals(st.eqType)) {
            raw = synthesizePeq35(st.peq, sampleRate, lim);
        } else {
            float[] freqs = freqsForBandMode(st.bandMode);
            raw = (st.gains != null && st.gains.length == freqs.length)
                    ? st.gains
                    : resampleBands(presetCurve10(st.preset), BANDS_10, freqs);
        }
        float[] eff = new float[raw.length];
        for (int i = 0; i < raw.length; i++) {
            eff[i] = effectiveBandGain(raw[i], st.dryMixPct, st.eqActive, lim);
        }
        return eff;
    }

    /** Only hold system/session DSP when enabled AND Velo is visible or actively playing background media. */
    public static boolean shouldEngageDsp(boolean userEnabled, boolean appForeground, boolean bgMediaActive) {
        return userEnabled && (appForeground || bgMediaActive);
    }

    public static boolean shouldShowToolbarDsp(boolean isNtp, boolean tabMediaPlaying, boolean bgMediaPlaying) {
        return bgMediaPlaying || (!isNtp && tabMediaPlaying);
    }

    public static boolean shouldShowFloatingDspPill(boolean tabAudiblePlaying, boolean dismissedForHost,
                                                    boolean fullscreenVideo, boolean inPip,
                                                    boolean keyboardVisible, boolean overlayOpen) {
        return tabAudiblePlaying && !dismissedForHost && !fullscreenVideo
                && !inPip && !keyboardVisible && !overlayOpen;
    }

    // ------------------------------------------------------------------ XEQ .xeq.json & .xeq.cjson preset import

    private static byte[] deriveXeqPresetKey() {
        byte[] a = decodeBase64Lenient("ca-app-pub-3940256099942544|3347511713");
        byte[] b = decodeBase64Lenient("GTM-5X8K2Z|UA-12345678-9");
        byte[] joined = new byte[a.length + b.length];
        System.arraycopy(a, 0, joined, 0, a.length);
        System.arraycopy(b, 0, joined, a.length, b.length);
        try {
            return MessageDigest.getInstance("SHA-256").digest(joined);
        } catch (NoSuchAlgorithmException e) {
            VeloLog.w(TAG, "SHA-256 unavailable for XEQ preset key", e);
            byte[] out = new byte[32];
            for (int i = 0; i < joined.length; i++) {
                out[i % 32] ^= joined[i];
            }
            return out;
        }
    }

    private static final String B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

    private static byte[] decodeBase64Lenient(String s) {
        if (s == null || s.isEmpty()) {
            return new byte[0];
        }
        int[] buf = new int[s.length()];
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=') {
                break;
            }
            int v = B64_ALPHABET.indexOf(c);
            if (v >= 0) {
                buf[count++] = v;
            }
        }
        int rem = count % 4;
        if (rem == 1) {
            count--;
            rem = 0;
        }
        int outLen = (count / 4) * 3 + (rem == 2 ? 1 : (rem == 3 ? 2 : 0));
        byte[] out = new byte[outLen];
        int oi = 0;
        int i = 0;
        while (i + 3 < count) {
            int n = (buf[i] << 18) | (buf[i + 1] << 12) | (buf[i + 2] << 6) | buf[i + 3];
            out[oi++] = (byte) ((n >> 16) & 0xFF);
            out[oi++] = (byte) ((n >> 8) & 0xFF);
            out[oi++] = (byte) (n & 0xFF);
            i += 4;
        }
        if (rem == 2) {
            int n = (buf[i] << 18) | (buf[i + 1] << 12);
            out[oi] = (byte) ((n >> 16) & 0xFF);
        } else if (rem == 3) {
            int n = (buf[i] << 18) | (buf[i + 1] << 12) | (buf[i + 2] << 6);
            out[oi++] = (byte) ((n >> 16) & 0xFF);
            out[oi] = (byte) ((n >> 8) & 0xFF);
        }
        return out;
    }

    private static String encodeBase64NoWrap(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            int b1 = i < data.length ? (data[i++] & 0xFF) : -1;
            int b2 = i < data.length ? (data[i++] & 0xFF) : -1;
            sb.append(B64_ALPHABET.charAt(b0 >> 2));
            if (b1 < 0) {
                sb.append(B64_ALPHABET.charAt((b0 & 0x03) << 4));
                sb.append("==");
            } else if (b2 < 0) {
                sb.append(B64_ALPHABET.charAt(((b0 & 0x03) << 4) | (b1 >> 4)));
                sb.append(B64_ALPHABET.charAt((b1 & 0x0F) << 2));
                sb.append('=');
            } else {
                sb.append(B64_ALPHABET.charAt(((b0 & 0x03) << 4) | (b1 >> 4)));
                sb.append(B64_ALPHABET.charAt(((b1 & 0x0F) << 2) | (b2 >> 6)));
                sb.append(B64_ALPHABET.charAt(b2 & 0x3F));
            }
        }
        return sb.toString();
    }

    static String encryptXeqCjsonForTest(String plainJson) throws GeneralSecurityException {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(deriveXeqPresetKey(), "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = cipher.doFinal(plainJson.getBytes(StandardCharsets.UTF_8));
        return "{\"v\":1,\"iv\":" + MiniJson.quote(encodeBase64NoWrap(iv))
                + ",\"ct\":" + MiniJson.quote(encodeBase64NoWrap(ct)) + "}";
    }

    /** Imports an XEQ Equalizer preset from either plain {@code .xeq.json} or AES-GCM {@code .xeq.cjson}. */
    public static State importXeqPresetPayload(String rawPayload, State current) {
        if (rawPayload == null) {
            return null;
        }
        String trimmed = rawPayload.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        Map<String, Object> top = MiniJson.obj(MiniJson.parse(trimmed));
        if (top == null) {
            return null;
        }
        if (top.containsKey("iv") && top.containsKey("ct")) {
            String ivB64 = MiniJson.str(top.get("iv"));
            String ctB64 = MiniJson.str(top.get("ct"));
            if (ivB64 == null || ctB64 == null) {
                return null;
            }
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(deriveXeqPresetKey(), "AES"),
                        new GCMParameterSpec(128, decodeBase64Lenient(ivB64)));
                byte[] pt = cipher.doFinal(decodeBase64Lenient(ctB64));
                top = MiniJson.obj(MiniJson.parse(new String(pt, StandardCharsets.UTF_8)));
            } catch (GeneralSecurityException | RuntimeException e) {
                VeloLog.w(TAG, "XEQ encrypted preset decrypt failed", e);
                return null;
            }
            if (top == null) {
                return null;
            }
        }
        Map<String, Object> entity = top.containsKey("data") ? MiniJson.obj(top.get("data")) : top;
        if (entity == null) {
            return null;
        }
        Map<String, Object> params = MiniJson.obj(entity.get("params"));
        if (params == null) {
            return null;
        }
        State next = current != null ? current.copy() : State.defaults();
        next.enabled = true;
        next.preset = "custom";
        String name = MiniJson.str(entity.get("presetName"));
        if (name == null || name.isEmpty()) {
            name = MiniJson.str(top.get("name"));
        }
        if (name != null && name.length() > 40) {
            name = name.substring(0, 40);
        }
        next.importedName = name != null ? sanitizeNoEmoji(name) : "XEQ Import";

        String eqType = MiniJson.str(params.get("eqType"));
        Map<String, Object> eqEff = MiniJson.obj(params.get("eqEffect"));
        if (eqEff != null) {
            next.eqActive = boolVal(eqEff.get("active"), true);
            if (EQ_TYPE_PEQ.equals(eqType)) {
                next.eqType = EQ_TYPE_PEQ;
                List<Object> peqList = MiniJson.arr(eqEff.get("peqBands"));
                if (peqList != null) {
                    PeqParams p = PeqParams.defaults();
                    for (int i = 0; i < peqList.size(); i++) {
                        Map<String, Object> pb = MiniJson.obj(peqList.get(i));
                        if (pb == null) continue;
                        String bid = MiniJson.str(pb.get("bandId"));
                        float f = numVal(pb.get("frequencyHz"), 1000f);
                        float g = numVal(pb.get("gainDb"), 0f);
                        float q = numVal(pb.get("q"), 1f);
                        if ("lf".equals(bid)) {
                            p.lfFreqHz = clampRange(f, PEQ_FREQ_BOUNDS[0][0], PEQ_FREQ_BOUNDS[0][1], 62.5f);
                            p.lfGainDb = clampGain(g, 15f);
                        } else if ("lmf".equals(bid)) {
                            p.lmfFreqHz = clampRange(f, PEQ_FREQ_BOUNDS[1][0], PEQ_FREQ_BOUNDS[1][1], 400f);
                            p.lmfQ = clampRange(q, 0.4f, 2.0f, 1.0f);
                            p.lmfGainDb = clampGain(g, 15f);
                        } else if ("hmf".equals(bid)) {
                            p.hmfFreqHz = clampRange(f, PEQ_FREQ_BOUNDS[2][0], PEQ_FREQ_BOUNDS[2][1], 2520f);
                            p.hmfQ = clampRange(q, 0.4f, 4.0f, 1.0f);
                            p.hmfGainDb = clampGain(g, 15f);
                        } else if ("hf".equals(bid)) {
                            p.hfFreqHz = clampRange(f, PEQ_FREQ_BOUNDS[3][0], PEQ_FREQ_BOUNDS[3][1], 12699f);
                            p.hfGainDb = clampGain(g, 15f);
                        }
                    }
                    next.peq = p;
                }
            } else {
                next.eqType = EQ_TYPE_GEQ;
                List<Object> bands = MiniJson.arr(eqEff.get("bands"));
                if (bands != null && !bands.isEmpty()) {
                    int n = bands.size();
                    float[] raw = new float[n];
                    float maxAbs = 0f;
                    for (int i = 0; i < n; i++) {
                        Map<String, Object> b = MiniJson.obj(bands.get(i));
                        raw[i] = clampGain(b != null ? numVal(b.get("value"), 0f) : 0f, 15f);
                        maxAbs = Math.max(maxAbs, Math.abs(raw[i]));
                    }
                    if (maxAbs > 5.0f) {
                        next.extendedDynamic = true;
                    }
                    if (n == 5 || n == 10 || n == 13 || n == 21) {
                        next.bandMode = n;
                        next.gains = raw;
                    } else {
                        next.bandMode = 10;
                        next.gains = Arrays.copyOf(raw, 10);
                    }
                }
            }
        }
        Map<String, Object> mbcEff = MiniJson.obj(params.get("mbcEffect"));
        if (mbcEff != null) {
            next.mbcEnabled = boolVal(mbcEff.get("active"), next.mbcEnabled);
            List<Object> mb = MiniJson.arr(mbcEff.get("mbcBandParams"));
            if (mb != null && mb.size() >= 3) {
                for (int i = 0; i < 3; i++) {
                    Map<String, Object> m = MiniJson.obj(mb.get(i));
                    if (m != null) {
                        MbcBand dst = next.mbcBands[i];
                        dst.active = boolVal(m.get("bandActive"), true);
                        dst.cutoffHz = clampRange(numVal(m.get("bandCutOff"), dst.cutoffHz), 20f, 20000f, dst.cutoffHz);
                        dst.attackMs = clampRange(numVal(m.get("attackTime"), dst.attackMs), 0.1f, 200f, dst.attackMs);
                        dst.releaseMs = clampRange(numVal(m.get("releaseTime"), dst.releaseMs), 10f, 1000f, dst.releaseMs);
                        dst.ratio = clampRange(numVal(m.get("ratio"), dst.ratio), 1f, 50f, dst.ratio);
                        dst.thresholdDb = clampRange(numVal(m.get("threshold"), dst.thresholdDb), -100f, 0f, dst.thresholdDb);
                        dst.kneeWidthDb = clampRange(numVal(m.get("kneeWidth"), dst.kneeWidthDb), 0f, 24f, dst.kneeWidthDb);
                        dst.noiseGateDb = clampRange(numVal(m.get("noiseGate"), dst.noiseGateDb), -120f, 0f, dst.noiseGateDb);
                        dst.preGainDb = clampRange(numVal(m.get("preGain"), dst.preGainDb), -20f, 20f, dst.preGainDb);
                        dst.postGainDb = clampRange(numVal(m.get("postGain"), dst.postGainDb), -20f, 20f, dst.postGainDb);
                    }
                }
            }
        }
        Map<String, Object> limEff = MiniJson.obj(params.get("limiterEffect"));
        if (limEff != null) {
            next.limiterEnabled = boolVal(limEff.get("active"), next.limiterEnabled);
            next.limAttackMs = clampRange(numVal(limEff.get("attackTime"), next.limAttackMs), 0.1f, 200f, 30f);
            next.limReleaseMs = clampRange(numVal(limEff.get("releaseTime"), next.limReleaseMs), 10f, 1000f, 300f);
            next.limRatio = clampRange(numVal(limEff.get("ratio"), next.limRatio), 1f, 50f, 3f);
            next.limThresholdDb = clampRange(numVal(limEff.get("threshold"), next.limThresholdDb), -60f, 0f, -4f);
            next.limPostGainDb = clampRange(numVal(limEff.get("postGain"), next.limPostGainDb), -20f, 20f, 0f);
        }
        Map<String, Object> gainEff = MiniJson.obj(params.get("gainEffect"));
        if (gainEff != null) {
            next.inputGainDb = boolVal(gainEff.get("active"), true)
                    ? clampRange(numVal(gainEff.get("value"), 0f), -15f, 15f, 0f) : 0f;
        }
        Map<String, Object> dryEff = MiniJson.obj(params.get("dryEffect"));
        if (dryEff != null) {
            next.dryMixPct = boolVal(dryEff.get("active"), true)
                    ? clampRange(numVal(dryEff.get("value"), 0f), 0f, 100f, 0f) : 0f;
        }
        Map<String, Object> balEff = MiniJson.obj(params.get("balanceEffect"));
        if (balEff != null) {
            next.balancePct = boolVal(balEff.get("active"), true)
                    ? clampRange(numVal(balEff.get("value"), 0f), -100f, 100f, 0f) : 0f;
        }
        return next;
    }

    private static String sanitizeNoEmoji(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 0x2600 || ch == '\u2022') {
                sb.append(ch);
            }
        }
        return sb.toString().trim();
    }

    private static boolean boolVal(Object o, boolean def) {
        if (o instanceof Boolean) return ((Boolean) o).booleanValue();
        if (o instanceof String) {
            if ("true".equalsIgnoreCase((String) o)) return true;
            if ("false".equalsIgnoreCase((String) o)) return false;
        }
        return def;
    }

    private static float numVal(Object o, float def) {
        if (o instanceof Number) return ((Number) o).floatValue();
        if (o instanceof String) {
            try {
                return Float.parseFloat((String) o);
            } catch (NumberFormatException e) {
                return def;
            }
        }
        return def;
    }

    // ------------------------------------------------------------------ runtime singleton & audio hardware

    private static final Object LOCK = new Object();
    private static Context appContextRef;
    private static State cachedState;
    private static boolean appInForeground = false;
    private static boolean bgMediaPlaying = false;
    private static int extraPlayerSessionId = 0;

    private static Api28XeqBackend globalBackend28;
    private static Api28XeqBackend extraBackend28;
    private static LegacyFallbackBackend globalLegacy;
    private static boolean routeWatchRegistered = false;
    private static AudioDeviceCallback routeCallback;

    public static State getState(Context ctx) {
        synchronized (LOCK) {
            return ensureStateLocked(ctx).copy();
        }
    }

    public static boolean isEnabled(Context ctx) {
        return getState(ctx).enabled;
    }

    public static String pipelineLabel(String mode) {
        if (PIPELINE_PRE_ONLY.equals(mode)) return "Kiểm soát";
        if (PIPELINE_POST_ONLY.equals(mode)) return "Trong trẻo";
        return "Tối đa 2x";
    }

    public static String summaryLine(Context ctx) {
        State st = getState(ctx);
        if (!st.enabled) {
            return "Đang tắt \u2022 XEQ GEQ/PEQ + MBC 3 tầng + Limiter";
        }
        String mode = EQ_TYPE_PEQ.equals(st.eqType) ? "PEQ 4 tầng" : ("GEQ " + st.bandMode + " dải");
        String pName = ("custom".equals(st.preset) && st.importedName != null && !st.importedName.isEmpty())
                ? st.importedName : presetName(st.preset);
        return "Đang bật \u2022 " + pName + " \u2022 " + mode + " \u2022 " + pipelineLabel(st.pipelineMode);
    }

    public static String shortBadgeLabel(Context ctx) {
        State st = getState(ctx);
        if (!st.enabled) {
            return "XEQ";
        }
        if (EQ_TYPE_PEQ.equals(st.eqType)) {
            return "PEQ";
        }
        return presetTag(st.preset);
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
        if (cachedState == null) {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_STATE_JSON, null);
            cachedState = raw != null ? State.fromJson(raw) : State.defaults();
        }
        return cachedState;
    }

    private static void syncHardwareLocked(Context ctx, boolean forceRebuild) {
        State st = ensureStateLocked(ctx);
        boolean engage = shouldEngageDsp(st.enabled, appInForeground, bgMediaPlaying || extraPlayerSessionId > 0);
        if (!engage) {
            releaseAllHardwareLocked(ctx);
            return;
        }
        ensureRouteWatchLocked(ctx);
        float sr = nativeOutputSampleRate();
        float[] freqs = activeEngineFreqs(st);
        float[] effGains = activeEffectiveGains(st, sr);

        boolean globalOk = false;
        if (Build.VERSION.SDK_INT >= 28) {
            if (forceRebuild && globalBackend28 != null) {
                globalBackend28.release();
                globalBackend28 = null;
            }
            if (globalBackend28 == null) {
                globalBackend28 = Api28XeqBackend.create(0, st, freqs, effGains, sr);
            } else if (!globalBackend28.update(st, freqs, effGains)) {
                globalBackend28.release();
                globalBackend28 = Api28XeqBackend.create(0, st, freqs, effGains, sr);
            }
            globalOk = globalBackend28 != null;

            if (!globalOk && extraPlayerSessionId > 0) {
                if (forceRebuild && extraBackend28 != null) {
                    extraBackend28.release();
                    extraBackend28 = null;
                }
                if (extraBackend28 == null) {
                    extraBackend28 = Api28XeqBackend.create(extraPlayerSessionId, st, freqs, effGains, sr);
                } else if (!extraBackend28.update(st, freqs, effGains)) {
                    extraBackend28.release();
                    extraBackend28 = Api28XeqBackend.create(extraPlayerSessionId, st, freqs, effGains, sr);
                }
            } else if (globalOk && extraBackend28 != null) {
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
                globalLegacy = LegacyFallbackBackend.create(targetSession);
            }
            if (globalLegacy != null) {
                globalLegacy.update(st, freqs, effGains);
            }
        } else if (globalLegacy != null) {
            globalLegacy.release();
            globalLegacy = null;
        }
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

    // ------------------------------------------------------------------ API 28+ XEQ DynamicsProcessing Backend

    @TargetApi(28)
    private static final class Api28XeqBackend {
        private DynamicsProcessing dp;
        private DynamicsProcessing.Eq preEq;
        private DynamicsProcessing.Eq postEq;
        private DynamicsProcessing.Mbc mbc;
        private DynamicsProcessing.Limiter limiter;
        private AudioEffect[] neutralizedLegacy;

        private int sessionId;
        private boolean usePre;
        private boolean usePost;
        private int bufferFrames;
        private float[] gridFreqs;

        static Api28XeqBackend create(int sessionId, State st, float[] freqs, float[] effGains, float sampleRate) {
            boolean pre = usesPreEq(st.pipelineMode);
            boolean post = usesPostEq(st.pipelineMode);
            int bandCount = freqs.length;
            try {
                DynamicsProcessing.Config.Builder b = new DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        2,
                        pre, bandCount,
                        true, 3,
                        post, bandCount,
                        true
                );
                if (st.bufferFrames > 0) {
                    b.setPreferredFrameDuration((st.bufferFrames * 1000.0f) / Math.max(32000f, sampleRate));
                }
                DynamicsProcessing effect = new DynamicsProcessing(Integer.MAX_VALUE, sessionId, b.build());
                effect.setEnabled(false);
                if (!effect.hasControl()) {
                    safeRelease(effect);
                    return null;
                }
                Api28XeqBackend out = new Api28XeqBackend();
                out.dp = effect;
                out.sessionId = sessionId;
                out.usePre = pre;
                out.usePost = post;
                out.bufferFrames = st.bufferFrames;
                out.gridFreqs = Arrays.copyOf(freqs, bandCount);
                out.preEq = pre ? new DynamicsProcessing.Eq(true, true, bandCount) : null;
                out.postEq = post ? new DynamicsProcessing.Eq(true, true, bandCount) : null;
                out.mbc = new DynamicsProcessing.Mbc(true, true, 3);
                out.limiter = new DynamicsProcessing.Limiter(
                        true, st.limiterEnabled, 0,
                        clampRange(st.limAttackMs, 0.1f, 1000f, 30f),
                        clampRange(st.limReleaseMs, 10f, 2000f, 300f),
                        clampRange(st.limRatio, 1f, 50f, 3f),
                        st.limiterEnabled ? clampRange(st.limThresholdDb, -100f, 0f, -4f) : 0f,
                        st.limiterEnabled ? clampRange(st.limPostGainDb, -20f, 20f, 0f) : 0f
                );

                out.applyEqStages(effGains);
                out.applyMbcStage(st);
                out.applyLimiterStage(st);
                out.applyInputGainAndBalance(st);

                int rc = effect.setEnabled(true);
                if (rc != DynamicsProcessing.SUCCESS) {
                    out.release();
                    return null;
                }
                out.neutralizeConflictingLegacy(sessionId);
                return out;
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "XEQ DynamicsProcessing session=" + sessionId + " unavailable", e);
                return null;
            }
        }

        boolean update(State st, float[] freqs, float[] effGains) {
            if (dp == null || !dp.hasControl()) {
                return false;
            }
            boolean pre = usesPreEq(st.pipelineMode);
            boolean post = usesPostEq(st.pipelineMode);
            if (pre != usePre || post != usePost || st.bufferFrames != bufferFrames
                    || !Arrays.equals(gridFreqs, freqs)) {
                return false;
            }
            try {
                applyEqBandsLive(effGains);
                applyMbcStage(st);
                applyLimiterStage(st);
                applyInputGainAndBalance(st);
                return true;
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "XEQ DynamicsProcessing live update failed; reacquiring", e);
                return false;
            }
        }

        private void applyEqStages(float[] effGains) {
            for (int i = 0; i < gridFreqs.length; i++) {
                DynamicsProcessing.EqBand band = new DynamicsProcessing.EqBand(true, gridFreqs[i], effGains[i]);
                if (preEq != null) {
                    preEq.setBand(i, band);
                    dp.setPreEqBandAllChannelsTo(i, band);
                }
                if (postEq != null) {
                    postEq.setBand(i, band);
                    dp.setPostEqBandAllChannelsTo(i, band);
                }
            }
            if (preEq != null) {
                preEq.setEnabled(true);
                dp.setPreEqAllChannelsTo(preEq);
            }
            if (postEq != null) {
                postEq.setEnabled(true);
                dp.setPostEqAllChannelsTo(postEq);
            }
        }

        private void applyEqBandsLive(float[] effGains) {
            for (int i = 0; i < gridFreqs.length; i++) {
                DynamicsProcessing.EqBand band = new DynamicsProcessing.EqBand(true, gridFreqs[i], effGains[i]);
                if (preEq != null) {
                    preEq.setBand(i, band);
                    dp.setPreEqBandAllChannelsTo(i, band);
                }
                if (postEq != null) {
                    postEq.setBand(i, band);
                    dp.setPostEqBandAllChannelsTo(i, band);
                }
            }
        }

        private void applyMbcStage(State st) {
            try {
                float[] cutoffs = sanitizedMbcCutoffs(st);
                for (int i = 0; i < 3; i++) {
                    MbcBand src = st.mbcBands[i];
                    DynamicsProcessing.MbcBand band = mbc.getBand(i);
                    band.setEnabled(st.mbcEnabled && src.active);
                    band.setCutoffFrequency(cutoffs[i]);
                    band.setThreshold(st.mbcEnabled ? clampRange(src.thresholdDb, -100f, 0f, -14f) : 0f);
                    band.setRatio(clampRange(src.ratio, 1f, 50f, 8f));
                    band.setAttackTime(clampRange(src.attackMs, 0.1f, 1000f, 1f));
                    band.setReleaseTime(clampRange(src.releaseMs, 10f, 2000f, 150f));
                    band.setKneeWidth(clampRange(src.kneeWidthDb, 0f, 24f, 1f));
                    band.setNoiseGateThreshold(clampRange(src.noiseGateDb, -120f, 0f, -120f));
                    band.setExpanderRatio(1.0f);
                    band.setPreGain(st.mbcEnabled ? clampRange(src.preGainDb, -20f, 20f, 0f) : 0f);
                    band.setPostGain(st.mbcEnabled ? clampRange(src.postGainDb, -20f, 20f, 0f) : 0f);
                }
                mbc.setEnabled(st.mbcEnabled);
                dp.setMbcAllChannelsTo(mbc);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "XEQ MBC stage degraded by OEM HAL; bypassing MBC", e);
                try {
                    for (int i = 0; i < 3; i++) {
                        DynamicsProcessing.MbcBand band = mbc.getBand(i);
                        band.setThreshold(0f);
                        band.setPreGain(0f);
                        band.setPostGain(0f);
                        band.setEnabled(false);
                    }
                    mbc.setEnabled(false);
                    dp.setMbcAllChannelsTo(mbc);
                } catch (RuntimeException e2) {
                    VeloLog.w(TAG, "MBC fallback disable skipped", e2);
                }
            }
        }

        private void applyLimiterStage(State st) {
            try {
                limiter.setAttackTime(clampRange(st.limAttackMs, 0.1f, 1000f, 30f));
                limiter.setReleaseTime(clampRange(st.limReleaseMs, 10f, 2000f, 300f));
                limiter.setRatio(clampRange(st.limRatio, 1f, 50f, 3f));
                limiter.setThreshold(st.limiterEnabled ? clampRange(st.limThresholdDb, -100f, 0f, -4f) : 0f);
                limiter.setPostGain(st.limiterEnabled ? clampRange(st.limPostGainDb, -20f, 20f, 0f) : 0f);
                limiter.setEnabled(st.limiterEnabled);
                dp.setLimiterAllChannelsTo(limiter);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "XEQ Limiter stage degraded by OEM HAL; bypassing Limiter", e);
                try {
                    limiter.setThreshold(0f);
                    limiter.setPostGain(0f);
                    limiter.setEnabled(false);
                    dp.setLimiterAllChannelsTo(limiter);
                } catch (RuntimeException e2) {
                    VeloLog.w(TAG, "Limiter fallback disable skipped", e2);
                }
            }
        }

        private void applyInputGainAndBalance(State st) {
            float[] ch = calcChannelInputGains(st.inputGainDb, st.balancePct);
            dp.setInputGainbyChannel(0, ch[0]);
            try {
                dp.setInputGainbyChannel(1, ch[1]);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Mono HAL channel 1 input gain skipped", e);
            }
        }

        /** Holds legacy effects disabled at max priority while XEQ pipeline is active (XEQ {@code v41} parity). */
        private void neutralizeConflictingLegacy(int sid) {
            AudioEffect[] arr = new AudioEffect[4];
            try {
                Equalizer eq = new Equalizer(Integer.MAX_VALUE, sid);
                if (eq.hasControl()) {
                    short bands = eq.getNumberOfBands();
                    for (short b = 0; b < bands; b++) {
                        eq.setBandLevel(b, (short) 0);
                    }
                    eq.setEnabled(false);
                    arr[0] = eq;
                } else {
                    safeRelease(eq);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Legacy Equalizer neutralize skipped", e);
            }
            try {
                BassBoost bb = new BassBoost(Integer.MAX_VALUE, sid);
                if (bb.hasControl()) {
                    bb.setStrength((short) 0);
                    bb.setEnabled(false);
                    arr[1] = bb;
                } else {
                    safeRelease(bb);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Legacy BassBoost neutralize skipped", e);
            }
            try {
                Virtualizer virt = new Virtualizer(Integer.MAX_VALUE, sid);
                if (virt.hasControl()) {
                    virt.setStrength((short) 0);
                    virt.setEnabled(false);
                    arr[2] = virt;
                } else {
                    safeRelease(virt);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Legacy Virtualizer neutralize skipped", e);
            }
            try {
                LoudnessEnhancer le = new LoudnessEnhancer(sid);
                if (le.hasControl()) {
                    le.setTargetGain(0);
                    le.setEnabled(false);
                    arr[3] = le;
                } else {
                    safeRelease(le);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Legacy LoudnessEnhancer neutralize skipped", e);
            }
            this.neutralizedLegacy = arr;
        }

        void release() {
            if (neutralizedLegacy != null) {
                for (int i = 0; i < neutralizedLegacy.length; i++) {
                    safeRelease(neutralizedLegacy[i]);
                    neutralizedLegacy[i] = null;
                }
                neutralizedLegacy = null;
            }
            if (dp != null) {
                safeRelease(dp);
                dp = null;
            }
            preEq = null;
            postEq = null;
            mbc = null;
            limiter = null;
        }

        private static void safeRelease(AudioEffect eff) {
            if (eff == null) return;
            try {
                eff.setEnabled(false);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "AudioEffect disable skipped", e);
            }
            try {
                eff.release();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "AudioEffect release skipped", e);
            }
        }
    }

    // ------------------------------------------------------------------ API 24-27 Legacy Fallback Backend

    private static final class LegacyFallbackBackend {
        final int sessionId;
        private Equalizer eq;
        private LoudnessEnhancer loudness;

        private LegacyFallbackBackend(int sessionId) {
            this.sessionId = sessionId;
        }

        static LegacyFallbackBackend create(int sessionId) {
            LegacyFallbackBackend b = new LegacyFallbackBackend(sessionId);
            try {
                b.eq = new Equalizer(Integer.MAX_VALUE, sessionId);
                b.eq.setEnabled(true);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "API 24-27 fallback Equalizer unavailable", e);
                return null;
            }
            try {
                b.loudness = new LoudnessEnhancer(sessionId);
                b.loudness.setEnabled(true);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "API 24-27 fallback LoudnessEnhancer skipped", e);
            }
            return b;
        }

        void update(State st, float[] freqs, float[] effGains) {
            float stageMul = PIPELINE_STANDARD.equals(st.pipelineMode) ? 1.65f : 1.0f;
            if (eq != null) {
                try {
                    short bands = eq.getNumberOfBands();
                    short[] range = eq.getBandLevelRange();
                    short minMb = range != null && range.length >= 2 ? range[0] : -1500;
                    short maxMb = range != null && range.length >= 2 ? range[1] : 1500;
                    float[] sampled = resampleBands(effGains, freqs, extractCenterFreqs(eq, bands));
                    for (short b = 0; b < bands; b++) {
                        int mb = Math.max(minMb, Math.min(maxMb, Math.round(sampled[b] * stageMul * 100f)));
                        eq.setBandLevel(b, (short) mb);
                    }
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Fallback Equalizer update skipped", e);
                }
            }
            if (loudness != null) {
                try {
                    float makeupDb = st.inputGainDb
                            + (st.mbcEnabled ? (st.mbcBands[0].postGainDb + st.mbcBands[1].postGainDb) * 0.25f : 0f)
                            + (st.limiterEnabled ? st.limPostGainDb : 0f);
                    int targetMb = Math.max(0, Math.min(1200, Math.round(makeupDb * 100f)));
                    loudness.setTargetGain(targetMb);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Fallback LoudnessEnhancer update skipped", e);
                }
            }
        }

        private static float[] extractCenterFreqs(Equalizer eq, short bands) {
            float[] out = new float[bands];
            for (short b = 0; b < bands; b++) {
                out[b] = Math.max(20f, eq.getCenterFreq(b) / 1000f);
            }
            return out;
        }

        void release() {
            if (eq != null) {
                try {
                    eq.setEnabled(false);
                    eq.release();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Fallback eq release skipped", e);
                }
                eq = null;
            }
            if (loudness != null) {
                try {
                    loudness.setEnabled(false);
                    loudness.release();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Fallback loudness release skipped", e);
                }
                loudness = null;
            }
        }
    }
}

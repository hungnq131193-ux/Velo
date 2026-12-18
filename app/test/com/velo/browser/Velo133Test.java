package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * Velo 1.3.3 TDD Suite — Native XEQ Audio Engine & Studio replacement ("Âm thanh Velo"):
 * 1. Complete removal of legacy XDPER DSP (no K90PM/K100PM, no old 9 presets, no stacked woofer/surround hacks).
 * 2. XEQ 5 / 10 / 13 / 21-band Graphic EQ grids + logarithmic band resampling (t9.g parity).
 * 3. All 26 official XEQ Equalizer presets + Flat + Custom (28 entries) with exact 0.1 dB fidelity.
 * 4. XEQ 4-section RBJ Biquad Parametric EQ (LF Low-Shelf, LMF Bell, HMF Bell, HF High-Shelf) -> 35-band PEQ_35 synthesis.
 * 5. XEQ Dual-Stage Pipeline modes (Standard 2x Pre+Post EQ, Pre-only Control, Post-only Transparent), Dry Mix, Input Gain & Stereo Balance.
 * 6. XEQ 3-Band Multiband Compressor (Low/Mid/High crossovers & dynamics) + Master Limiter + MBC profiles.
 * 7. Full state JSON persistence + direct import of XEQ .xeq.json and encrypted .xeq.cjson presets.
 * 8. Zero allocations in onDraw across VeloAudioDspSheet custom views.
 */
public final class Velo133Test {

    public static void main(String[] args) throws Exception {
        testLegacyXdperCompletelyRemoved();
        testXeqFrequencyGridsAndResampling();
        testOfficial26XeqPresets();
        testPeqBiquad35BandSynthesis();
        testPipelineDryMixGainAndBalance();
        testThreeBandMbcAndLimiter();
        testPersistenceAndXeqPresetImport();
        testStudioUiZeroAllocOnDraw();
        System.out.println("Velo133Test: ALL XEQ AUDIO ENGINE & UI TESTS PASSED");
    }

    private static void testLegacyXdperCompletelyRemoved() throws Exception {
        File dir = new File("app/src/com/velo/browser");
        if (!dir.isDirectory()) {
            dir = new File("src/com/velo/browser");
        }
        File[] files = dir.listFiles();
        assert files != null && files.length >= 20;
        String[] banned = {
                "XDPER", "K90PM", "K100PM", "k90pm", "k100pm",
                "K90_PRESETS", "K100_PRESETS", "dsp_state_v1",
                "setWoofer", "adaptiveBassTrimDb"
        };
        for (File f : files) {
            if (!f.getName().endsWith(".java")) continue;
            String txt = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            for (String b : banned) {
                assert !txt.contains(b) : "Legacy XDPER token '" + b + "' still present in " + f.getName();
            }
        }
    }

    private static void testXeqFrequencyGridsAndResampling() {
        assert VeloAudioDsp.BANDS_5.length == 5;
        assert VeloAudioDsp.BANDS_10.length == 10;
        assert VeloAudioDsp.BANDS_13.length == 13;
        assert VeloAudioDsp.BANDS_21.length == 21;
        assert VeloAudioDsp.PEQ_35.length == 35;

        assert VeloAudioDsp.BANDS_10[0] == 31.25f
                && VeloAudioDsp.BANDS_10[1] == 62.5f
                && VeloAudioDsp.BANDS_10[2] == 141.0f
                && VeloAudioDsp.BANDS_10[9] == 16000.0f;
        assert VeloAudioDsp.PEQ_35[0] == 31.25f && VeloAudioDsp.PEQ_35[34] == 20000.0f;

        float[] vpower10 = VeloAudioDsp.presetCurve10("vpower");
        float[] vpower21 = VeloAudioDsp.resampleBands(vpower10, VeloAudioDsp.BANDS_10, VeloAudioDsp.BANDS_21);
        assert vpower21.length == 21;
        assert Math.abs(vpower21[0] - 5.8f) < 0.01f;
        assert Math.abs(vpower21[20] - 5.8f) < 0.01f;

        float[] roundTrip10 = VeloAudioDsp.resampleBands(vpower21, VeloAudioDsp.BANDS_21, VeloAudioDsp.BANDS_10);
        for (int i = 0; i < 10; i++) {
            assert Math.abs(roundTrip10[i] - vpower10[i]) < 0.01f
                    : "Anchor band " + i + " drifted: " + roundTrip10[i] + " vs " + vpower10[i];
        }
    }

    private static void testOfficial26XeqPresets() {
        // 26 official decrypted XEQ presets + flat + custom = 28
        assert VeloAudioDsp.PRESET_IDS.length == 28 : "Expected 28 XEQ preset entries, got " + VeloAudioDsp.PRESET_IDS.length;
        float[] vpower = VeloAudioDsp.presetCurve10("vpower");
        assert Math.abs(vpower[0] - 5.8f) < 0.01f && Math.abs(vpower[1] - 4.2f) < 0.01f && Math.abs(vpower[9] - 5.8f) < 0.01f;

        float[] xbass = VeloAudioDsp.presetCurve10("turbo_xbass");
        assert Math.abs(xbass[0] - 7.6f) < 0.01f && Math.abs(xbass[1] - 3.8f) < 0.01f && Math.abs(xbass[2] - (-1.6f)) < 0.01f;

        float[] clarity = VeloAudioDsp.presetCurve10("turbo_clarity");
        assert Math.abs(clarity[0]) < 0.01f && Math.abs(clarity[8] - 3.0f) < 0.01f && Math.abs(clarity[9] - 6.5f) < 0.01f;

        float[] master = VeloAudioDsp.presetCurve10("master");
        assert Math.abs(master[0] - 1.8f) < 0.01f && Math.abs(master[3] - 3.0f) < 0.01f && Math.abs(master[9] - 6.2f) < 0.01f;

        float[] metalX = VeloAudioDsp.presetCurve10("metal_xbass");
        assert Math.abs(metalX[0] - 7.7f) < 0.01f;

        float[] flat = VeloAudioDsp.presetCurve10("flat");
        for (float v : flat) {
            assert Math.abs(v) < 0.001f;
        }
    }

    private static void testPeqBiquad35BandSynthesis() {
        VeloAudioDsp.PeqParams flat = VeloAudioDsp.PeqParams.defaults();
        float[] flat35 = VeloAudioDsp.synthesizePeq35(flat, 48000f, 10f);
        assert flat35.length == 35;
        for (float g : flat35) {
            assert Math.abs(g) < 0.02f : "Flat PEQ must yield 0 dB, got " + g;
        }

        // Low-shelf +6 dB @ 100 Hz + High-shelf +5 dB @ 12 kHz + HMF Bell -4 dB @ 2.5 kHz (Q=2.0)
        VeloAudioDsp.PeqParams shaped = new VeloAudioDsp.PeqParams(
                100f, 6.0f,
                400f, 1.0f, 0.0f,
                2500f, 2.0f, -4.0f,
                12000f, 5.0f
        );
        float[] curve = VeloAudioDsp.synthesizePeq35(shaped, 48000f, 10f);
        assert curve[0] > 4.2f : "LF shelf must boost 31.25 Hz: " + curve[0];
        // Band index 16 is 2520 Hz
        assert curve[16] < -3.0f : "HMF bell cut must dip 2.52 kHz: " + curve[16];
        assert curve[34] > 3.5f : "HF shelf must boost 20 kHz: " + curve[34];

        // Dynamic range limit (+/-5 dB vs +/-10 dB) clamps PEQ synthesis
        float[] clamped5 = VeloAudioDsp.synthesizePeq35(shaped, 48000f, 5f);
        for (float g : clamped5) {
            assert g >= -5.001f && g <= 5.001f : "PEQ 5dB limit exceeded: " + g;
        }
    }

    private static void testPipelineDryMixGainAndBalance() {
        assert VeloAudioDsp.usesPreEq(VeloAudioDsp.PIPELINE_STANDARD)
                && VeloAudioDsp.usesPostEq(VeloAudioDsp.PIPELINE_STANDARD);
        assert VeloAudioDsp.usesPreEq(VeloAudioDsp.PIPELINE_PRE_ONLY)
                && !VeloAudioDsp.usesPostEq(VeloAudioDsp.PIPELINE_PRE_ONLY);
        assert !VeloAudioDsp.usesPreEq(VeloAudioDsp.PIPELINE_POST_ONLY)
                && VeloAudioDsp.usesPostEq(VeloAudioDsp.PIPELINE_POST_ONLY);

        // Dry mix formula: (1 - dryMix/100) * gain
        assert Math.abs(VeloAudioDsp.effectiveBandGain(8.0f, 0f, true, 10f) - 8.0f) < 0.01f;
        assert Math.abs(VeloAudioDsp.effectiveBandGain(8.0f, 25f, true, 10f) - 6.0f) < 0.01f;
        assert Math.abs(VeloAudioDsp.effectiveBandGain(8.0f, 100f, true, 10f)) < 0.01f;
        assert Math.abs(VeloAudioDsp.effectiveBandGain(8.0f, 0f, false, 10f)) < 0.01f;
        assert Math.abs(VeloAudioDsp.effectiveBandGain(8.0f, 0f, true, 5f) - 5.0f) < 0.01f;

        // Channel input gain + L/R balance attenuation (ub0.v parity)
        float[] center = VeloAudioDsp.calcChannelInputGains(3.5f, 0f);
        assert Math.abs(center[0] - 3.5f) < 0.01f && Math.abs(center[1] - 3.5f) < 0.01f;
        float[] right20 = VeloAudioDsp.calcChannelInputGains(2.0f, 20f);
        assert Math.abs(right20[0] - (-18.0f)) < 0.01f && Math.abs(right20[1] - 2.0f) < 0.01f;
        float[] left30 = VeloAudioDsp.calcChannelInputGains(2.0f, -30f);
        assert Math.abs(left30[0] - 2.0f) < 0.01f && Math.abs(left30[1] - (-28.0f)) < 0.01f;
    }

    private static void testThreeBandMbcAndLimiter() {
        VeloAudioDsp.State st = VeloAudioDsp.State.defaults();
        assert st.mbcEnabled && st.mbcBands.length == 3;
        assert st.mbcBands[0].cutoffHz == 120f
                && st.mbcBands[1].cutoffHz == 1200f
                && st.mbcBands[2].cutoffHz == 20000f;
        assert st.mbcBands[0].thresholdDb == -14f
                && st.mbcBands[0].ratio == 8f
                && st.mbcBands[0].preGainDb == 2f
                && st.mbcBands[0].postGainDb == 5f;

        assert st.limiterEnabled
                && st.limThresholdDb == -4f
                && st.limRatio == 3f
                && st.limAttackMs == 30f
                && st.limReleaseMs == 300f
                && st.limPostGainDb == 0f;

        // Monotonic crossover enforcement (ub0.B parity)
        st.mbcBands[0].cutoffHz = 1100f;
        st.mbcBands[1].cutoffHz = 900f;
        float[] cutoffs = VeloAudioDsp.sanitizedMbcCutoffs(st);
        assert cutoffs[0] == 1100f && cutoffs[1] > cutoffs[0] && cutoffs[2] > cutoffs[1];

        // MBC profile application
        VeloAudioDsp.applyMbcProfile(st, "vocal");
        assert st.mbcBands[2].thresholdDb == -8f && st.mbcBands[2].attackMs == 2f;
    }

    private static void testPersistenceAndXeqPresetImport() throws Exception {
        VeloAudioDsp.State st = VeloAudioDsp.State.defaults();
        st.enabled = true;
        st.eqType = VeloAudioDsp.EQ_TYPE_GEQ;
        st.setBandMode(21);
        st.gains[0] = 6.4f;
        st.gains[10] = -2.3f;
        st.pipelineMode = VeloAudioDsp.PIPELINE_PRE_ONLY;
        st.extendedDynamic = false;
        st.inputGainDb = 2.5f;
        st.dryMixPct = 15f;
        st.balancePct = -10f;
        st.bufferFrames = 4096;
        st.limThresholdDb = -6f;
        st.limPostGainDb = 1.5f;

        VeloAudioDsp.State loaded = VeloAudioDsp.State.fromJson(st.toJson());
        assert loaded.enabled && loaded.bandMode == 21 && loaded.gains.length == 21;
        assert Math.abs(loaded.gains[0] - 6.4f) < 0.01f && Math.abs(loaded.gains[10] - (-2.3f)) < 0.01f;
        assert VeloAudioDsp.PIPELINE_PRE_ONLY.equals(loaded.pipelineMode) && !loaded.extendedDynamic;
        assert Math.abs(loaded.inputGainDb - 2.5f) < 0.01f
                && Math.abs(loaded.dryMixPct - 15f) < 0.01f
                && Math.abs(loaded.balancePct - (-10f)) < 0.01f
                && loaded.bufferFrames == 4096;
        assert Math.abs(loaded.limThresholdDb - (-6f)) < 0.01f && Math.abs(loaded.limPostGainDb - 1.5f) < 0.01f;

        // Direct import of XEQ plain JSON preset (.xeq.json / shared JSON)
        String xeqJson = "{\"name\":\"SharedXeq\",\"data\":{\"presetName\":\"SharedXeq\",\"version\":2,"
                + "\"params\":{\"active\":true,\"eqType\":\"GEQ\","
                + "\"eqEffect\":{\"active\":true,\"bands\":["
                + "{\"index\":0,\"value\":6.2},{\"index\":1,\"value\":4.1},{\"index\":2,\"value\":1.5},"
                + "{\"index\":3,\"value\":-0.5},{\"index\":4,\"value\":-1.2},{\"index\":5,\"value\":0.0},"
                + "{\"index\":6,\"value\":1.4},{\"index\":7,\"value\":2.8},{\"index\":8,\"value\":3.9},{\"index\":9,\"value\":5.5}]},"
                + "\"gainEffect\":{\"active\":true,\"value\":1.5},"
                + "\"dryEffect\":{\"active\":true,\"value\":20.0},"
                + "\"balanceEffect\":{\"active\":true,\"value\":5.0},"
                + "\"limiterEffect\":{\"active\":true,\"attackTime\":25.0,\"releaseTime\":250.0,\"ratio\":4.0,\"threshold\":-5.0,\"postGain\":1.0}}}}";
        VeloAudioDsp.State imported = VeloAudioDsp.importXeqPresetPayload(xeqJson, st);
        assert imported != null && imported.enabled && "custom".equals(imported.preset);
        assert "SharedXeq".equals(imported.importedName);
        assert imported.bandMode == 10 && Math.abs(imported.gains[0] - 6.2f) < 0.01f && Math.abs(imported.gains[9] - 5.5f) < 0.01f;
        assert Math.abs(imported.inputGainDb - 1.5f) < 0.01f && Math.abs(imported.dryMixPct - 20.0f) < 0.01f;
        assert Math.abs(imported.limThresholdDb - (-5.0f)) < 0.01f && Math.abs(imported.limRatio - 4.0f) < 0.01f;

        // Round-trip encrypt -> import of XEQ .xeq.cjson AES-GCM envelope
        String encrypted = VeloAudioDsp.encryptXeqCjsonForTest(xeqJson);
        VeloAudioDsp.State importedEnc = VeloAudioDsp.importXeqPresetPayload(encrypted, st);
        assert importedEnc != null && Math.abs(importedEnc.gains[0] - 6.2f) < 0.01f
                && "SharedXeq".equals(importedEnc.importedName);
    }

    private static void testStudioUiZeroAllocOnDraw() throws Exception {
        Velo123FeaturesTest.Velo121FeaturesTestAccess.noNewInDraw("VeloAudioDspSheet.java", "protected void onDraw(Canvas c)");
        File f = new File("app/src/com/velo/browser/VeloAudioDspSheet.java");
        if (!f.isFile()) {
            f = new File("src/com/velo/browser/VeloAudioDspSheet.java");
        }
        String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        assert s.contains("APPLY_THROTTLE_MS") : "70ms live drag throttle must remain intact";
        assert s.contains("\"EQ\"") && s.contains("\"Bộ nén MBC\"") && s.contains("\"Giới hạn\"");
    }
}

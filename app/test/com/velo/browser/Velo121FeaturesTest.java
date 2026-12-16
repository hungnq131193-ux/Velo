package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * 1.2.1: PiP close/pause/entry-cancel fixes (Bugs 1-3 + R4-R6), seek preview + heatmap (F1),
 * dynamic background-media island (F2), and karaoke read-aloud highlight & scroll (F3).
 */
public class Velo121FeaturesTest {

    public static void main(String[] args) throws Exception {
        bug1PipCloseWithXStopsPlayback();
        bug2PipExpandPauseAndExitFullscreen();
        bug3PipEntryKeepPlayingCancellable();
        risksR4R5R6();
        f1SeekPreviewAndHeatmap();
        f2DynamicMediaIsland();
        f3KaraokeReadAloud();
        f4XdperAudioDspAndOriginalPackage();
        f5AppLinks();
        noPerFrameAllocations();
        jsSyntaxValid();
        System.out.println("Velo121FeaturesTest OK");
    }

    static void jsSyntaxValid() throws Exception {
        String[] scripts = {
                VeloVideoScriptBuilder.buildContentScript("tok121", true, true, ""),
                VeloVideoScriptBuilder.buildFrameScript(true, true),
                FullscreenVideoLayer.FS_FRAME_JS,
                FullscreenVideoLayer.Q_JS,
                FullscreenVideoLayer.pageControlsJs(true),
                FullscreenVideoLayer.pageControlsJs(false),
                FullscreenVideoLayer.commandJs("play", 0),
                FullscreenVideoLayer.META_JS,
                FullscreenVideoLayer.directThumbJs(42.5),
                VeloPageReader.EXTRACT_PAGE_JS,
                VeloPageReader.INSTALL_KARAOKE_JS,
                VeloPageReader.stepKaraokeJs(1, 0, 12, 0, 3, true, true),
                VeloPageReader.CLEAR_KARAOKE_JS,
        };
        File tmp = File.createTempFile("velo121_js_", ".js");
        try {
            for (int i = 0; i < scripts.length; i++) {
                Files.write(tmp.toPath(), scripts[i].getBytes(StandardCharsets.UTF_8));
                Process p = new ProcessBuilder("node", "--check", tmp.getAbsolutePath())
                        .redirectErrorStream(true).start();
                byte[] out = new byte[4096];
                int n = p.getInputStream().read(out);
                int code = p.waitFor();
                assert code == 0 : "JS syntax error in snippet #" + i + ": "
                        + (n > 0 ? new String(out, 0, n, StandardCharsets.UTF_8) : "");
            }
        } finally {
            tmp.delete();
        }
    }

    static void f5AppLinks() throws Exception {
        String shop = "https://shopee.vn/product/1/2";
        assert VeloAppLinks.shouldTryApp(true, false, true, shop, "www.google.com", true, false)
                : "tapped cross-site link tries the app";
        assert VeloAppLinks.shouldTryApp(true, false, true, shop, "", true, false) : "from a Velo page";
        assert VeloAppLinks.shouldTryApp(true, false, true, shop, "www.google.com", false, true)
                : "redirect right after a tap";
        assert !VeloAppLinks.shouldTryApp(true, false, true, shop, "www.google.com", false, false)
                : "no tap -> page cannot push the user into an app";
        assert !VeloAppLinks.shouldTryApp(true, false, true, shop, "mall.shopee.vn", true, false) : "same site";
        assert !VeloAppLinks.shouldTryApp(false, false, true, shop, "www.google.com", true, false) : "setting off";
        assert !VeloAppLinks.shouldTryApp(true, true, true, shop, "www.google.com", true, false) : "incognito";
        assert !VeloAppLinks.shouldTryApp(true, false, false, shop, "www.google.com", true, false) : "sub frame";
        assert !VeloAppLinks.shouldTryApp(true, false, true, "https://m.youtube.com/watch?v=x", "a.vn", true, false)
                : "YouTube stays in Velo's own player";
        assert !VeloAppLinks.shouldTryApp(true, false, true, "https://accounts.google.com/x", "a.vn", true, false);
        assert !VeloAppLinks.shouldTryApp(true, false, true, "https://www.google.com.vn/search?q=a", "a.vn", true, false);
        assert !VeloAppLinks.shouldTryApp(true, false, true, "intent://x#Intent;end", "a.vn", true, false);
        assert VeloAppLinks.shouldTryApp(true, false, true, "https://www.tiktok.com/@a", "www.google.com", true, false);

        String act = src("VeloBrowserActivity.java");
        String ov = between(act, "public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request)",
                "VeloSiteRules.isDesktopSite(VeloBrowserActivity.this, target)");
        assert ov.contains("maybeOpenInApp(tab, target, request.hasGesture(),") : "main-frame links checked";
        assert act.contains("maybeOpenInApp(tab, extra, true, false)") && act.contains("maybeOpenInApp(opener, u, true, false)")
                : "target=_blank links checked before a new tab is made";
        String links = src("VeloAppLinks.java");
        assert links.contains("FLAG_ACTIVITY_REQUIRE_NON_BROWSER") : "Android 11+: only real app owners";
        assert src("SiteCardMenu.java").contains("OverflowMenu.ACTION_OPEN_IN_APP");
        assert src("VeloSettingsActivity.java").contains("VeloConfig.setOpenAppLinksEnabled(");
    }

    static void bug1PipCloseWithXStopsPlayback() throws Exception {
        // Pure predicate: keepPlayingAfterPip runnable may fire ONLY when activity is actively resumed & not stopped
        assert VeloBrowserActivity.shouldRunAfterPipResume(true, false, false, true, 100L, 200L);
        assert !VeloBrowserActivity.shouldRunAfterPipResume(false, false, false, true, 100L, 200L)
                : "closing PiP with X leaves activity paused -> never auto-play";
        assert !VeloBrowserActivity.shouldRunAfterPipResume(true, true, false, true, 100L, 200L)
                : "stopped activity never auto-plays";
        assert !VeloBrowserActivity.shouldRunAfterPipResume(true, false, true, true, 100L, 200L)
                : "still in PiP -> handled by PiP path, not post-PiP expand";
        assert !VeloBrowserActivity.shouldRunAfterPipResume(true, false, false, false, 100L, 200L)
                : "tab changed";
        assert !VeloBrowserActivity.shouldRunAfterPipResume(true, false, false, true, 250L, 200L)
                : "user touched after expand";

        String act = src("VeloBrowserActivity.java");
        String kp = between(act, "private void keepPlayingAfterPip(", "private void reapplyFullscreenVideoChrome()");
        assert kp.contains("shouldRunAfterPipResume(") && kp.contains("activityResumed")
                && kp.contains("lastTouchDownMs < startedAt");
        String stop = between(act, "protected void onStop()", "protected void onResume()");
        assert stop.contains("cancelKeepPlayingAfterPip()") : "onStop cancels pending post-PiP play timers";
        assert stop.contains("justLeftPip") && stop.contains("__veloUserPaused")
                : "PiP closed with X pauses media explicitly even when background play is enabled";
    }

    static void bug2PipExpandPauseAndExitFullscreen() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String kp = between(act, "private void keepPlayingAfterPip(", "private void reapplyFullscreenVideoChrome()");
        assert !kp.contains("__veloPreparePipTransition")
                : "keepPlayingAfterPip must not re-arm the 4.5 s pipGuardUntil window";

        String pageJs = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert pageJs.contains("window.__veloUserPaused=function()")
                && pageJs.contains("veloExplicitPause=true;pipGuardUntil=0;");
        assert pageJs.contains("e.isTrusted&&!fsPipActive&&!pipHold")
                : "real user touch after PiP clears pipGuardUntil immediately so site pause & fullscreen exit work";

        String frameJs = VeloVideoScriptBuilder.buildFrameScript(true, true);
        assert frameJs.contains("window.__veloUserPaused=function()")
                : "sub-frames also expose __veloUserPaused for embedded players";

        assert FullscreenVideoLayer.FS_CORE_JS.contains("if(window.__veloUserPaused)window.__veloUserPaused();v.pause();")
                : "Velo player pause command immediately disarms pipGuardUntil in the video's frame";
    }

    static void bug3PipEntryKeepPlayingCancellable() throws Exception {
        assert FullscreenVideoLayer.shouldRunExitKeepPlaying(true, false, false, false)
                : "PiP open and user did not pause -> keep playing";
        assert FullscreenVideoLayer.shouldRunExitKeepPlaying(false, true, false, false)
                : "activity resumed and user did not pause -> keep playing";
        assert !FullscreenVideoLayer.shouldRunExitKeepPlaying(false, false, true, false)
                : "PiP dismissed to stopped -> cancel";
        assert !FullscreenVideoLayer.shouldRunExitKeepPlaying(true, false, false, true)
                : "user paused via PiP button -> cancel";

        String fs = src("FullscreenVideoLayer.java");
        assert fs.contains("static void cancelKeepPlayingAfterExit(WebView wv)")
                && fs.contains("shouldRunExitKeepPlaying(");
        String bridge = src("VeloVideoBridge.java");
        String bcast = between(bridge, "public static void handlePipControlBroadcast(", "public static void showVideoActionSheet(");
        assert bcast.contains("FullscreenVideoLayer.cancelKeepPlayingAfterExit(webView)")
                : "PiP button cancels exit auto-resume";
        assert bcast.contains("FullscreenVideoLayer.commandJs(")
                : "PiP controls reach embedded iframe videos even after custom view exited";
    }

    static void risksR4R5R6() throws Exception {
        // R4: movie site custom subtitle classes & lower-half text cues stay visible
        String hide = FullscreenVideoLayer.pageControlsJs(true);
        assert hide.contains("data-velo-sub")
                && hide.contains(":not([class*=\\'srt\\'])")
                && hide.contains(":not([class*=\\'vtt\\'])")
                && hide.contains(":not([class*=\\'lyric\\'])");

        // R5: onResume releases orientation lock if PiP never opened after fullscreen exit
        String act = src("VeloBrowserActivity.java");
        String resume = between(act, "protected void onResume()", "private void restoreBrowserBars()");
        assert resume.contains("releaseOrientationInPip")
                && resume.contains("ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED");

        // R6: Google Translate TTS silence frames compensated for NATURAL_TEMPO = 1.2x
        int comp = VeloGoogleTts.tempoCompensatedPauseMs(VeloGoogleTts.PAUSE_SENTENCE_MS, VeloGoogleTts.NATURAL_TEMPO);
        assert Math.abs(comp / VeloGoogleTts.NATURAL_TEMPO - VeloGoogleTts.PAUSE_SENTENCE_MS) <= 2f : comp;
        assert VeloGoogleTts.tempoCompensatedPauseMs(0, VeloGoogleTts.NATURAL_TEMPO) == 0;
    }

    static void f1SeekPreviewAndHeatmap() {
        // 1. YouTube storyboard spec parsing & frame tile location
        String spec = "https://i.ytimg.com/sb/abc123/storyboard3_L$L/$N.jpg?sqp=-oaymw"
                + "|48#27#100#10#10#2000#default.jpg#rs$AOn4CL_l0"
                + "|80#45#100#10#10#2000#M$M.jpg#rs$AOn4CL_l1"
                + "|160#90#100#5#5#2000#M$M.jpg#rs$AOn4CL_l2";
        FullscreenVideoLayer.Storyboard sb = FullscreenVideoLayer.parseYoutubeStoryboard(spec);
        assert sb != null && sb.tileW == 160 && sb.tileH == 90 && sb.cols == 5 && sb.rows == 5 : sb;
        // At 54.5 s with 2000 ms interval -> frame 27 -> sheet 1 (25 per sheet), index 2 -> row 0, col 2
        FullscreenVideoLayer.StoryboardTile tile = sb.tileAt(54.5, 200.0);
        assert tile != null && tile.sheetIndex == 1 && tile.col == 2 && tile.row == 0;
        assert tile.url.contains("storyboard3_L2/M1.jpg") && tile.url.contains("sigh=rs$AOn4CL_l2") : tile.url;
        assert sb.tileAt(-5, 200) != null && sb.tileAt(-5, 200).sheetIndex == 0;
        assert FullscreenVideoLayer.parseYoutubeStoryboard("") == null;
        assert FullscreenVideoLayer.parseYoutubeStoryboard("https://bad.example/no-levels") == null;

        // 2. Heatmap parsing & normalization (0..1)
        float[] hm = FullscreenVideoLayer.parseHeatmap("10,30,80,100,40,20,50,70");
        assert hm != null && hm.length == 8;
        assert Math.abs(hm[0] - 0.10f) < 0.01f && Math.abs(hm[3] - 1.0f) < 0.01f;
        assert FullscreenVideoLayer.parseHeatmap("") == null;
        assert FullscreenVideoLayer.parseHeatmap("1,2") == null : "too few samples for a heatmap";
        assert !FullscreenVideoLayer.META_JS.contains("innerHTML");
    }

    static void f2DynamicMediaIsland() {
        assert "\u25B6 03:12".equals(CapsuleBar.mediaPillLabel(true, 192));
        assert "\u2016 03:12".equals(CapsuleBar.mediaPillLabel(false, 192));
        assert "\u25B6 1:02:05".equals(CapsuleBar.mediaPillLabel(true, 3725));

        // Soundwave bar heights: animated in MODE_FULL while playing, calm static in REDUCED/OFF, flat when paused
        float hPaused = CapsuleBar.waveBarFraction(0, 500L, false, VeloMotionSpec.MODE_FULL);
        float hOff = CapsuleBar.waveBarFraction(1, 500L, true, VeloMotionSpec.MODE_OFF);
        float hOff2 = CapsuleBar.waveBarFraction(1, 900L, true, VeloMotionSpec.MODE_OFF);
        float hFull1 = CapsuleBar.waveBarFraction(1, 100L, true, VeloMotionSpec.MODE_FULL);
        float hFull2 = CapsuleBar.waveBarFraction(1, 350L, true, VeloMotionSpec.MODE_FULL);
        assert hPaused <= 0.30f : hPaused;
        assert hOff == hOff2 && hOff > hPaused : "motion off: static wave, zero animation frames";
        assert Math.abs(hFull1 - hFull2) > 0.05f : "full motion: wave breathes smoothly";

        // Swipe horizontally to dismiss
        assert CapsuleBar.shouldDismissIslandSwipe(180f, 120f);
        assert CapsuleBar.shouldDismissIslandSwipe(-150f, 120f);
        assert !CapsuleBar.shouldDismissIslandSwipe(40f, 120f);

        // Visibility gate: never over fullscreen player, PiP, IME keyboard, or full-screen overlays
        assert CapsuleBar.shouldShowMediaIsland(true, false, false, false, false);
        assert !CapsuleBar.shouldShowMediaIsland(false, false, false, false, false);
        assert !CapsuleBar.shouldShowMediaIsland(true, true, false, false, false) : "hidden in fullscreen video";
        assert !CapsuleBar.shouldShowMediaIsland(true, false, true, false, false) : "hidden in PiP";
        assert !CapsuleBar.shouldShowMediaIsland(true, false, false, true, false) : "hidden over keyboard";
        assert !CapsuleBar.shouldShowMediaIsland(true, false, false, false, true) : "hidden over switcher/omnibox";
    }

    static void f3KaraokeReadAloud() throws Exception {
        String para = "Hà Nội vào thu rất đẹp. Gió heo may thổi nhẹ qua phố cổ, mang hương cốm mới.";
        List<String> items = Arrays.asList(para);
        List<VeloSpeech.Chunk> planned = VeloSpeech.plan(items, 0, new int[]{30, 100});
        assert planned.size() == 2 : planned.size();
        assert planned.get(0).charStart == 0
                && para.substring(planned.get(0).charStart, planned.get(0).charEnd).startsWith("Hà Nội");
        assert planned.get(1).charStart >= planned.get(0).charEnd
                && para.substring(planned.get(1).charStart, planned.get(1).charEnd).startsWith("Gió heo may");

        // 1. Vietnamese numbers & abbreviations carry spoken-syllable weight (not raw character length)
        int wNum = VeloSpeech.spokenSyllableWeight("1.500.000", "vi");
        int wAbbr = VeloSpeech.spokenSyllableWeight("TP.HCM", "vi");
        int wPlain = VeloSpeech.spokenSyllableWeight("đẹp", "vi");
        assert wNum >= wPlain * 4 : "1.500.000 takes ~5-6 syllables, not 1 word: " + wNum + " vs " + wPlain;
        assert wAbbr >= wPlain * 3 : "TP.HCM expands to Thành phố Hồ Chí Minh: " + wAbbr + " vs " + wPlain;

        // 2. Multi-sentence single chunk -> exact single active sentence + piece pause freeze
        String multi = "Năm 2026 tại TP.HCM rất sôi động. Người dân đi dạo quanh hồ trung tâm. Không khí thật mát mẻ.";
        VeloSpeech.Chunk bigChunk = new VeloSpeech.Chunk(0, multi, 0, multi.length());
        // Piece 0: sentence 1 speaks 0..1800ms, pauses 1800..2100ms; Piece 1: sentence 2 speaks 2100..3600ms, pauses 3600..3900ms;
        // Piece 2: sentence 3 speaks 3900..5000ms
        int end1 = multi.indexOf("Người dân");
        int end2 = multi.indexOf("Không khí");
        bigChunk.timeline = new VeloSpeech.ChunkTimeline(
                new int[]{0, end1, end2},
                new int[]{end1 - 1, end2 - 1, multi.length()},
                new int[]{0, 2100, 3900},
                new int[]{1800, 3600, 5000});
        int[] atS1 = VeloSpeech.resolveKaraokeSpans(multi, bigChunk, 900, 5200);
        int[] atPause1 = VeloSpeech.resolveKaraokeSpans(multi, bigChunk, 1950, 5200);
        int[] atS2 = VeloSpeech.resolveKaraokeSpans(multi, bigChunk, 2200, 5200);
        int[] atS3 = VeloSpeech.resolveKaraokeSpans(multi, bigChunk, 4800, 5200);
        assert multi.substring(atS1[0], atS1[1]).startsWith("Năm 2026")
                && !multi.substring(atS1[0], atS1[1]).contains("Người dân")
                : "only sentence 1 highlighted, not the whole multi-sentence chunk: " + multi.substring(atS1[0], atS1[1]);
        assert multi.substring(atPause1[0], atPause1[1]).startsWith("Năm 2026")
                : "during inter-sentence silence pause, highlight waits instead of jumping early into sentence 2";
        assert "Người".equals(multi.substring(atS2[2], atS2[3]))
                : "sentence 2 starts cleanly on its first word at 2100ms: " + multi.substring(atS2[2], atS2[3]);
        assert multi.substring(atS3[0], atS3[1]).startsWith("Không khí")
                && "mẻ".equals(multi.substring(atS3[2], atS3[3]))
                : "sentence 3 ends on last word: " + multi.substring(atS3[2], atS3[3]);

        // 3. WAV PCM acoustic pause valley alignment (24 kHz 16-bit mono: burst 0..900ms, silence 900..1260ms, burst 1260..1800ms)
        int sr = 24000;
        byte[] pcm = new byte[(int) (sr * 1.9 * 2)];
        for (int s = (int) (sr * 0.05); s < (int) (sr * 0.90); s++) {
            short v = (short) (5500 * Math.sin(s * 0.11));
            pcm[s * 2] = (byte) (v & 0xFF);
            pcm[s * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        for (int s = (int) (sr * 1.26); s < (int) (sr * 1.80); s++) {
            short v = (short) (5500 * Math.sin(s * 0.11));
            pcm[s * 2] = (byte) (v & 0xFF);
            pcm[s * 2 + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        byte[] wav = VeloGeminiTts.wav(pcm, sr);
        String twoSent = "Câu đầu ngắn. Câu tiếp theo ở sau.";
        VeloSpeech.Chunk wavChunk = new VeloSpeech.Chunk(0, twoSent, 0, twoSent.length());
        VeloSpeech.ChunkTimeline wt = VeloSpeech.buildWavTimeline(twoSent, wavChunk, wav, "vi");
        assert wt != null && wt.count() == 2 : wt;
        assert wt.startMs[1] >= 1180 && wt.startMs[1] <= 1320
                : "sentence 2 snapped to real acoustic valley end (~1260ms): " + wt.startMs[1];

        // 4. Live WebView TextNode whitespace-collapsing map (verified in Node against HTML indentation & nested tags)
        assert !VeloPageReader.EXTRACT_PAGE_JS.contains("innerHTML")
                && VeloPageReader.EXTRACT_PAGE_JS.contains("data-velo-ri");
        String stepJs = VeloPageReader.stepKaraokeJs(2, 10, 35, 14, 18, true, true);
        assert !stepJs.contains("innerHTML") && stepJs.contains("__veloReadStep");
        verifyDomNormMapInNode();
    }

    private static void verifyDomNormMapInNode() throws Exception {
        // Simulate raw DOM TextNodes with leading indentation, internal \n wraps, \u00a0, and split tags
        String testJs = VeloPageReader.NORM_MAP_CORE_JS + "\n"
                + "var nodes = [\n"
                + "  {nodeValue: '\\n        Hà Nội\\u00a0vào '},\n"
                + "  {nodeValue: 'thu\\n      rất '},\n"
                + "  {nodeValue: 'đẹp.   Gió   heo may!'}\n"
                + "];\n"
                + "var m = __veloNormNodes(nodes);\n"
                + "var expected = 'Hà Nội vào thu rất đẹp. Gió heo may!';\n"
                + "if (m.text !== expected) { console.error('TEXT MISMATCH:', m.text); process.exit(1); }\n"
                + "function sliceRaw(a, b) {\n"
                + "  var p0 = __veloMapPos(m, a, false), p1 = __veloMapPos(m, b, true);\n"
                + "  if (p0.n === p1.n) return p0.n.nodeValue.slice(p0.o, p1.o);\n"
                + "  var s = p0.n.nodeValue.slice(p0.o);\n"
                + "  for (var i = nodes.indexOf(p0.n) + 1; i < nodes.indexOf(p1.n); i++) s += nodes[i].nodeValue;\n"
                + "  return s + p1.n.nodeValue.slice(0, p1.o);\n"
                + "}\n"
                + "var w1 = expected.indexOf('rất');\n"
                + "if (sliceRaw(w1, w1 + 3) !== 'rất') { console.error('BAD w1:', sliceRaw(w1, w1 + 3)); process.exit(1); }\n"
                + "var w2 = expected.indexOf('heo');\n"
                + "if (sliceRaw(w2, w2 + 3) !== 'heo') { console.error('BAD w2:', sliceRaw(w2, w2 + 3)); process.exit(1); }\n";
        File tmp = File.createTempFile("velo_norm_test_", ".js");
        try {
            Files.write(tmp.toPath(), testJs.getBytes(StandardCharsets.UTF_8));
            Process p = new ProcessBuilder("node", tmp.getAbsolutePath()).redirectErrorStream(true).start();
            byte[] out = new byte[4096];
            int n = p.getInputStream().read(out);
            int code = p.waitFor();
            assert code == 0 : "DOM norm map test failed: " + (n > 0 ? new String(out, 0, n, StandardCharsets.UTF_8) : "");
        } finally {
            tmp.delete();
        }
    }

    static void noPerFrameAllocations() throws Exception {
        assertNoNewInDraw("CapsuleBar.java", "protected void onDraw(Canvas canvas)");
        assertNoNewInDraw("FullscreenVideoLayer.java", "protected void onDraw(Canvas c)");
        assertNoNewInDraw("VeloAudioDspSheet.java", "protected void onDraw(Canvas c)");
    }

    static void f4XdperAudioDspAndOriginalPackage() throws Exception {
        // 1. Original package identity com.velo.browser & MODIFY_AUDIO_SETTINGS permission
        File mfFile = new File("app/AndroidManifest.xml");
        if (!mfFile.isFile()) {
            mfFile = new File("AndroidManifest.xml");
        }
        String mf = new String(Files.readAllBytes(mfFile.toPath()), StandardCharsets.UTF_8);
        assert mf.contains("package=\"com.velo.browser\"") : "Manifest must use com.velo.browser";
        assert !mf.contains("netease") && !mf.contains("cloudmusic") : "Legacy package leak in Manifest";
        assert mf.contains("android.permission.MODIFY_AUDIO_SETTINGS") : "Missing MODIFY_AUDIO_SETTINGS";

        // 2. 10-band XDPER frequency table & device profile auto-detection
        assert VeloAudioDsp.FREQS.length == 10;
        assert VeloAudioDsp.FREQS[0] == 20f && VeloAudioDsp.FREQS[4] == 650f && VeloAudioDsp.FREQS[9] == 16000f;
        assert VeloAudioDsp.PROFILE_K90PM.equals(VeloAudioDsp.detectDeviceProfile("Redmi K90 Pro Max", "canoe"));
        assert VeloAudioDsp.PROFILE_K100PM.equals(VeloAudioDsp.detectDeviceProfile("25102RKBEC", "k100pm_cn"));
        assert VeloAudioDsp.PROFILE_K90PM.equals(VeloAudioDsp.detectDeviceProfile("Pixel 9", "tokay"));

        // 3. All 9 presets & K90PM vs K100PM acoustic calibration
        assert VeloAudioDsp.PRESET_IDS.length == 9;
        float[] k90Bass = VeloAudioDsp.presetCurve(VeloAudioDsp.PROFILE_K90PM, "bass");
        float[] k100Bass = VeloAudioDsp.presetCurve(VeloAudioDsp.PROFILE_K100PM, "bass");
        assert k90Bass[0] == 13.5f && k100Bass[0] == 15.5f : "K100PM starts +2dB deeper than K90PM";
        float[] movie = VeloAudioDsp.presetCurve(VeloAudioDsp.PROFILE_K90PM, "movie");
        float[] vocal = VeloAudioDsp.presetCurve(VeloAudioDsp.PROFILE_K90PM, "vocal");
        assert movie[0] > vocal[0] && vocal[5] > movie[5] : "Cinema boosts sub-bass; Vocal lifts 1kHz";

        // 4. Composite enhancement matrix: Bass Engine (5 toggles + Woofer linkage) + 3D Surround + Preamp + Clamp
        VeloAudioDsp.State st = VeloAudioDsp.State.defaults(VeloAudioDsp.PROFILE_K90PM);
        st.enabled = true;
        st.preset = "vocal";
        st.bassEnh = false;
        st.air = false;
        float[] cleanVocal = VeloAudioDsp.calcFinalGains(st, 0f);
        assert Math.abs(cleanVocal[0] - 3.0f) < 0.01f && Math.abs(cleanVocal[5] - 4.0f) < 0.01f;

        // Turning on Woofer mode auto-links Virtual Bass (dynBass) + Sub-bass Impact (subImpact)
        st.setWoofer(true);
        assert st.woofer && st.dynBass && st.subImpact : "Woofer must auto-link dynBass + subImpact";
        float[] wooferGains = VeloAudioDsp.calcFinalGains(st, 0f);
        assert wooferGains[0] == 15.0f : "Stacked sub-bass must clamp safely at +15.0 dB: " + wooferGains[0];
        assert wooferGains[4] < cleanVocal[4] : "Woofer V-curve dips 650Hz midrange";

        // 3D Surround (wide / cinema / close) scales smoothly by surroundAmt (0..100%)
        st.setWoofer(false);
        st.dynBass = false;
        st.subImpact = false;
        st.surroundOn = true;
        st.surroundMode = "cinema";
        st.surroundAmt = 50;
        float[] sur50 = VeloAudioDsp.calcFinalGains(st, 0f);
        assert Math.abs(sur50[0] - (cleanVocal[0] + 1.0f)) < 0.01f
                && Math.abs(sur50[9] - (cleanVocal[9] + 2.5f)) < 0.01f;

        // 5. Fletcher-Munson volume-adaptive bass trim & dynamic MBC punch envelope
        assert VeloAudioDsp.adaptiveBassTrimDb(2, 16) == 5.0f;
        assert VeloAudioDsp.adaptiveBassTrimDb(5, 16) == 3.0f;
        assert VeloAudioDsp.adaptiveBassTrimDb(9, 16) == 1.0f;
        assert VeloAudioDsp.adaptiveBassTrimDb(12, 16) == 0.0f;
        assert VeloAudioDsp.adaptiveBassTrimDb(15, 16) == -2.0f;
        assert VeloAudioDsp.mbcAttackMs(100) < VeloAudioDsp.mbcAttackMs(0);
        assert VeloAudioDsp.mbcReleaseMs(100) < VeloAudioDsp.mbcReleaseMs(0);

        // 6. Smart Velo-playback lifecycle (never hijacks other apps or drains battery when Velo is idle in bg)
        assert !VeloAudioDsp.shouldEngageDsp(false, true, true);
        assert VeloAudioDsp.shouldEngageDsp(true, true, false);
        assert VeloAudioDsp.shouldEngageDsp(true, false, true);
        assert !VeloAudioDsp.shouldEngageDsp(true, false, false);

        // 7. Full state persistence round-trip
        st.preset = "custom";
        st.customGains = new float[]{-3.5f, 4.0f, 2.5f, 0f, -1.5f, 1.0f, 3.0f, 4.5f, 5.0f, 6.5f};
        st.vocalClarity = true;
        st.wideStage = true;
        st.loudnessComp = true;
        st.adaptBass = true;
        st.preamp = -1.5f;
        st.punch = 80;
        VeloAudioDsp.State loaded = VeloAudioDsp.State.fromJson(st.toJson(), VeloAudioDsp.PROFILE_K90PM);
        assert loaded.enabled && "custom".equals(loaded.preset) && loaded.punch == 80;
        assert Math.abs(loaded.preamp - (-1.5f)) < 0.01f && Math.abs(loaded.customGains[0] - (-3.5f)) < 0.01f;
        assert loaded.vocalClarity && loaded.wideStage && loaded.loudnessComp && loaded.adaptBass && loaded.surroundOn;

        // 8. Reachable from Fullscreen Video Player, Cinema Player, MediaFx Sheet, Settings,
        //    PLUS auto-detected outer UI (Capsule Bar, YouTube Bottom Bar, Auto Floating Pill, Inline Video Bar, Media Island Deck)
        assert src("FullscreenVideoLayer.java").contains("VeloAudioDspSheet.show(");
        assert src("VeloCinemaPlayerActivity.java").contains("VeloAudioDspSheet.show(");
        assert src("VeloMediaFx.java").contains("VeloAudioDspSheet.show(");
        assert src("VeloSettingsActivity.java").contains("VeloAudioDspSheet.show(");
        assert src("VeloVideoBridge.java").contains("VeloAudioDspSheet.show(");

        // 9. Auto audio-detection visibility rules (toolbar button + floating pill when audible sound plays)
        assert !VeloAudioDsp.shouldShowToolbarDsp(true, false, false) : "NTP idle hides DSP icon";
        assert VeloAudioDsp.shouldShowToolbarDsp(true, false, true) : "NTP with bg music playing shows DSP icon";
        assert VeloAudioDsp.shouldShowToolbarDsp(false, true, false) : "Page playing audio/video shows DSP icon";
        assert !VeloAudioDsp.shouldShowToolbarDsp(false, false, false) : "Paused / idle page hides DSP icon (even with DSP on)";

        assert !VeloAudioDsp.shouldShowFloatingDspPill(false, false, false, false, false, false)
                : "Silent page must not show floating DSP pill";
        assert VeloAudioDsp.shouldShowFloatingDspPill(true, false, false, false, false, false)
                : "Audible playback surfaces floating DSP pill out in the open";
        assert !VeloAudioDsp.shouldShowFloatingDspPill(true, true, false, false, false, false)
                : "User dismissal for current host suppresses floating pill";
        assert !VeloAudioDsp.shouldShowFloatingDspPill(true, false, true, false, false, false)
                : "Fullscreen video uses fullscreen toolbar DSP button instead of floating pill";
        assert !VeloAudioDsp.shouldShowFloatingDspPill(true, false, false, true, false, false)
                : "PiP window must never show floating DSP pill";
        assert !VeloAudioDsp.shouldShowFloatingDspPill(true, false, false, false, true, false)
                : "Keyboard open hides floating DSP pill";

        String contentJs = VeloVideoScriptBuilder.buildContentScript("tok121", true, true, "");
        assert contentJs.contains("onAudioState") && contentJs.contains("AudioContext")
                : "Content script must auto-detect <audio>, <video>, and WebAudio AudioContext playback";
        assert contentJs.contains("'dsp'") : "Inline floating video bar must expose 1-tap DSP action";

        String browserSrc = src("VeloBrowserActivity.java");
        assert browserSrc.contains("dspBarBtn") && browserSrc.contains("ytDspBtn") && browserSrc.contains("dspAutoPill")
                : "Main browser screen must surface toolbar, YouTube-mode, and auto-detected floating DSP controls";
        assert src("CapsuleBar.java").contains("onOpenDsp")
                : "Background-media Dynamic Island deck must expose 1-tap DSP button";
    }

    private static void assertNoNewInDraw(String file, String sig) throws Exception {
        String s = src(file);
        int idx = 0;
        int count = 0;
        while ((idx = s.indexOf(sig, idx)) >= 0) {
            int open = s.indexOf('{', idx);
            int depth = 1;
            int p = open + 1;
            while (p < s.length() && depth > 0) {
                char ch = s.charAt(p++);
                if (ch == '{') depth++;
                else if (ch == '}') depth--;
            }
            String body = s.substring(open, p);
            assert !body.contains("new ") : file + ": allocation in " + sig;
            count++;
            idx = p;
        }
        assert count > 0 : "missing " + sig + " in " + file;
    }

    static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        assert i >= 0 : "missing " + a;
        int j = s.indexOf(b, i);
        assert j > i : "missing " + b;
        return s.substring(i, j);
    }

    static String src(String name) throws Exception {
        File f = new File("app/src/com/velo/browser/" + name);
        if (!f.isFile()) {
            f = new File("src/com/velo/browser/" + name);
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}

package com.netease.cloudmusic;

public class PipAndVideoScriptTest {
    public static void main(String[] args) {
        // 1. Aspect ratio clamping within Android PiP [100/239, 239/100]
        int[] fallback = PipIsolationController.clampAspectRatio(0, 0);
        assert fallback[0] == 16 && fallback[1] == 9;
        int[] normal16x9 = PipIsolationController.clampAspectRatio(1920, 1080);
        assert Math.abs((normal16x9[0] / (double) normal16x9[1]) - (16.0 / 9.0)) < 0.02;
        int[] ultraTall = PipIsolationController.clampAspectRatio(300, 1200); // 0.25 < 0.4184
        double tallR = ultraTall[0] / (double) ultraTall[1];
        assert tallR >= (100.0 / 239.0) - 1e-6 && tallR <= 0.43;
        int[] ultraWide = PipIsolationController.clampAspectRatio(3000, 500); // 6.0 > 2.39
        double wideR = ultraWide[0] / (double) ultraWide[1];
        assert wideR <= (239.0 / 100.0) + 1e-6 && wideR >= 2.38;

        // 2. CSS rect -> Screen sourceRectHint conversion
        int[] rect = PipIsolationController.computeSourceRectOnScreen(0, 168, 1080, 2000, 0f, 50f, 360f, 202.5f, 3.0f);
        assert rect != null && rect[0] == 0 && rect[1] == 318 && rect[2] == 1080 && rect[3] == 926;
        assert PipIsolationController.computeSourceRectOnScreen(0, 168, 1080, 2000, 0f, -500f, 360f, 100f, 3.0f) == null;

        // 3. Fullscreen-only PiP policy: NEVER enter OS PiP on inline webpage; ONLY when video is fullscreen
        assert !VeloVideoBridge.shouldAllowOsPip(false) : "Inline webpage video must NEVER enter OS PiP";
        assert VeloVideoBridge.shouldAllowOsPip(true) : "Fullscreen video must allow OS PiP to home screen";

        // 4. Hardened JS content script: __veloBridge + closed token + fullscreen-safe PiP + zero innerHTML
        String token = "0123456789abcdef0123456789abcdef";
        String js = VeloVideoScriptBuilder.buildContentScript(token, true, true, "");
        assert !js.contains(".innerHTML") : "No innerHTML allowed (TrustedHTML CSP)";
        assert js.contains("__veloBridge") : "Must call __veloBridge";
        assert js.contains("var TOKEN='" + token + "'") && !js.contains("window.TOKEN");
        assert !js.contains("'PiP'") : "Inline floating video bar must not expose webpage PiP button";
        assert js.contains("__veloSetFsPipClean") : "Must include fullscreen-safe PiP control-bar cleaner";

        String jsBothOff = VeloVideoScriptBuilder.buildContentScript(token, false, false, "");
        assert jsBothOff.contains("__veloSetFsPipClean")
                && jsBothOff.contains("var BRIDGE=window.__veloBridge;")
                : "Fullscreen PiP helper and video detection must remain active when bar & bgplay are off";
        for (int i = 0; i < js.length(); i++) {
            char ch = js.charAt(i);
            assert ch < 0x2600 || ch == '\u2022' : "No emoji allowed in JS";
        }
        System.out.println("PIP_AND_VIDEO_SCRIPT_TEST_PASSED");
    }
}

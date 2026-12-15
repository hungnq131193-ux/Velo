package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 1.2.0: fullscreen player after PiP / rotation, slim seek capsule, natural Google TTS pace. */
public class Velo120FeaturesTest {

    public static void main(String[] args) throws Exception {
        pipReturn();
        orientation();
        pageControls();
        seekCapsule();
        ttsTempo();
        pipKeepsPlaying();
        geminiKeyboard();
        pipReturnPlaysUpright();
        System.out.println("Velo120FeaturesTest OK");
    }

    static void pipReturn() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String pip = between(act, "public void onPictureInPictureModeChanged(", "private void reapplyFullscreenVideoChrome()");
        int end = pip.indexOf("endPipPresentation();");
        int bridge = pip.indexOf("VeloVideoBridge.onPipModeChanged(");
        assert end > 0 && bridge > 0 && end < bridge : "WebView layout comes back before bars / page scroll";
        assert pip.contains("reapplyFullscreenVideoChrome();") : "player re-hides the system bars after PiP";
        String resume = between(act, "protected void onResume()", "private void restoreBrowserBars()");
        assert resume.contains("reapplyFullscreenVideoChrome();") : "PiP closed with X, app opened again";
        assert resume.contains("activeCustomVideoView == null && !isInPipCompat()) {\n            showBars(false);")
                : "no browser bars over the player";
        String focus = between(act, "public void onWindowFocusChanged(", "public void onProvideAssistContent(");
        assert focus.contains("applyFullscreenVideoSystemBars();");
        String cfg = between(act, "public void onConfigurationChanged(", "private boolean isInPipCompat()");
        assert cfg.contains("reapplyFullscreenVideoChrome();") && cfg.contains("} else if (!isInPipCompat()) {\n            showBars(false);");
        String bars = between(act, "public void onPipBarsHiddenChanged(", "public void onConfigurationChanged(");
        assert bars.contains("restoreBrowserBars();") && !bars.contains("topToolbar.setVisibility(View.VISIBLE)")
                : "one restore path for every toolbar layout";
        String fsBars = between(act, "private void applyFullscreenVideoSystemBars()", "public void onVideoPlayingChanged(");
        assert fsBars.contains("ic.hide(android.view.WindowInsets.Type.systemBars());") : "Android 11+: bars hidden for real";
        String sys = between(act, "private void updateSystemBars()", "int barColor = VeloTheme.toolbarBg(this, inc);");
        assert act.contains("w.peekDecorView() == null") && !act.contains("w.getInsetsController() != null")
                : "no insets controller before the decor view exists (crashed at start-up)";
        assert sys.contains("activeCustomVideoView == null") && sys.contains(".show(android.view.WindowInsets.Type.systemBars())")
                : "bars come back when the player closes, never while it is open";
        String restore = between(act, "private void restoreBrowserBars()", "protected void onDestroy()");
        assert restore.contains("viewportContainer.setBackground(null);") : "PiP black background removed";
        String js = PipIsolationController.buildFullscreenPipCleanJs();
        assert js.contains("if(wasPip&&exiting){preFsResizeAt=Date.now();fsPipRelayout(pipScrollX,pipScrollY);}")
                && js.contains("new Event('resize')") : "page players re-measure after the PiP restyle";
        assert js.contains("pipScrollX=preFsX;pipScrollY=preFsY;") : "back at the reader's place, not where fullscreen left it";
        assert js.contains("clearFsPipClean();fsPipActive=true;") && js.contains("__veloExitOsPip=function(){clearFsPipClean(true);}")
                : "no relayout / scroll jump while PiP is starting";
    }

    static void orientation() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String hide = between(act, "public void onHideCustomView()", "public boolean onShowFileChooser(");
        int pipBranch = hide.indexOf("pipIsolationMode = true;");
        int unlock = hide.indexOf("setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);");
        assert pipBranch > 0 && hide.contains("if (isInPipCompat()) {\n                        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);")
                && hide.contains("releaseOrientationInPip = true;")
                : "no rotation while PiP is still opening (it broke the PiP picture and the page scroll)";
        String bridge = src("VeloVideoBridge.java");
        assert bridge.contains("if (mode != 2 && state.callback != null && state.callback.isVideoFullscreen()) {")
                : "Velo's player owns portrait / landscape";
        assert src("FullscreenVideoLayer.java").contains("VeloVideoBridge.noteFullscreenVideoSize(act, host.activeWebView(), w, h);")
                : "portrait video gets a portrait PiP window";
        String page = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert page.contains("fsForced=false;setTimeout(function(){if(window.__veloEnsurePipPlaying)");
    }

    static void pageControls() {
        String hide = FullscreenVideoLayer.pageControlsJs(true);
        assert hide.contains("data-velo-fsr") && hide.contains("data-velo-fsv") && hide.contains("data-velo-fsa");
        assert hide.contains("[data-velo-fsr]>*:not(") && !hide.contains("[data-velo-fsr] *")
                : "only side branches: text inside captions / Velo's read-out must stay visible";
        assert hide.contains(":not([class*=\\'caption\\'])") && hide.contains(":not([class*=\\'subtitle\\'])")
                : "subtitles stay visible";
        assert hide.contains(":not([id^=\\'__velo\\'])") : "Velo's own seek read-out stays visible";
        assert hide.contains("c:'hideCtl',a:1") : "embedded (iframe) players too";
        assert FullscreenVideoLayer.pageControlsJs(false).contains("__vfHide(false)");
        assert FullscreenVideoLayer.FS_FRAME_JS.contains("if(d.c==='hideCtl'){__vfHide(!!d.a);");
        assert FullscreenVideoLayer.FS_FRAME_JS.indexOf("d.c==='hideCtl'")
                < FullscreenVideoLayer.FS_FRAME_JS.indexOf("__vfDo(v,d.c,d.a)") : "handled before player commands";
    }

    static void seekCapsule() throws Exception {
        String fs = src("FullscreenVideoLayer.java");
        assert fs.contains("seekHud.setOrientation(LinearLayout.HORIZONTAL);") : "one line";
        assert fs.contains("VeloTheme.rounded(act, SEEK_PILL_BG, 999f, 1, SEEK_PILL_STROKE)") : "capsule";
        assert !fs.contains("COMPLEX_UNIT_SP, 26f") : "no oversized digits";
        assert fs.contains("t.setFontFeatureSettings(\"tnum\");") : "digits keep their width";
        assert fs.contains("c.setMinWidth(dp(40));") : "speed panel fits 360dp portrait";
        assert fs.contains("spinner.setVisibility(buffering && !deckShown && !pipMode && !readOutShown() ? VISIBLE : GONE);")
                && fs.contains("private void showSeekHud(double target, double delta, double dur) {\n        spinner.setVisibility(GONE);")
                : "loading ring never drawn through the seek capsule";
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert js.contains("border-radius:999px") && js.contains("font-variant-numeric:tabular-nums");
        assert !js.contains("width:170px") && !js.contains("font:700 22px") : "inline read-out is slim";
        assert js.contains("skMain.textContent=si>0?txt.slice(0,si):txt;");
    }

    static void ttsTempo() {
        assert VeloGoogleTts.NATURAL_TEMPO >= 1.1f && VeloGoogleTts.NATURAL_TEMPO <= 1.3f;
        assert close(VeloSpeech.playbackSpeed(1f, VeloGoogleTts.NATURAL_TEMPO), VeloGoogleTts.NATURAL_TEMPO);
        assert close(VeloSpeech.playbackSpeed(1.5f, 1.2f), 1.8f);
        assert close(VeloSpeech.playbackSpeed(0f, 0f), 1f) : "unset values mean normal";
        assert close(VeloSpeech.playbackSpeed(3f, 1.2f), 3f) : "clamped";
        assert VeloSpeech.NET_SPEECH_RATE > 1f && VeloSpeech.NET_SPEECH_RATE < 1.3f;
    }

    static void pipKeepsPlaying() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String layer = src("FullscreenVideoLayer.java");
        assert act.contains("fullscreenVideoContainer.pipAction(intent.getAction())")
                : "PiP buttons reach a video inside a site's iframe";
        assert act.contains("fullscreenVideoContainer.noteLeaving();") : "playing state noted as the user leaves";
        assert act.contains("FullscreenVideoLayer.keepPlayingAfterExit(tab.webView);")
                : "site leaving fullscreen on the way to PiP does not stop the video";
        assert layer.contains("post(pipKeepPlaying);") && layer.contains("command(\"play\", 0);");
        String island = between(act, "private void setReadingIslandShown(boolean shown) {", "if (!shown) {");
        assert island.contains("activeCustomVideoView != null || isInPipCompat()")
                : "no host pill over fullscreen video / PiP";
        String js = PipIsolationController.buildFullscreenPipCleanJs();
        assert js.contains("__veloPipScrollAt") : "the PiP centring scroll is not taken as the reader's place";
    }

    static void pipReturnPlaysUpright() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String ret = between(act, "public void onPictureInPictureModeChanged(", "private boolean releaseOrientationInPip;");
        assert ret.indexOf("VeloVideoBridge.wasPlayingAtPipExit(cur.webView)") < ret.indexOf("endPipPresentation();")
                : "playing state read before the PiP layout is undone";
        assert ret.contains("keepPlayingAfterPip(cur.webView);") : "video plays on after opening PiP back up";
        assert ret.indexOf("SCREEN_ORIENTATION_UNSPECIFIED") < ret.indexOf("endPipPresentation();")
                : "page out of fullscreen: no landscape on the way back (YouTube re-enters fullscreen)";
        assert act.contains("releaseOrientationInPip = true;") : "lock released once PiP is open";
        assert act.contains("lastTouchDownMs < startedAt") : "a pause by the user wins over the auto-resume";
        // fullscreen page keeps its full-screen layout in PiP (YouTube stops below ~200 px)
        float[] t = FullscreenVideoLayer.pipFitScale(2400, 1080, 0, 0, 592, 333);
        assert Math.abs(t[0] - 592f / 2400f) < 0.001f && Math.abs(t[2] - (333 - 1080 * t[0]) / 2f) < 0.01f;
        // 16:9 video in a 20:9 screen: the picture (1920 x 1080) fills a 16:9 window, no side bars
        t = FullscreenVideoLayer.pipFitScale(2400, 1080, 1920, 1080, 592, 333);
        assert Math.abs(t[0] - 592f / 1920f) < 0.001f;
        assert Math.abs(t[1] + (2400 - 1920) / 2f * t[0]) < 0.5f : "side bar pushed out of the window";
        String layer = src("FullscreenVideoLayer.java");
        assert layer.contains("if ((pipMode || pipPending) && pipLayoutW > 0") && layer.contains("pipPending = pipLayoutW > 0;")
                : "layout locked before the window shrinks";
    }

    static void geminiKeyboard() throws Exception {
        // 1.2.3: the page questions moved into Trợ lý Velo (VeloAssistantActivity); same keyboard rules there
        String g = src("VeloAssistantActivity.java");
        assert g.contains("WindowInsets.Type.ime()") && g.contains("updateThreadMax()")
                : "answer box shrinks above the keyboard";
        assert g.contains("hideSoftInputFromWindow(input.getWindowToken(), 0)") : "keyboard goes down after sending";
        assert !g.contains("fullScroll(") : "fullScroll moves focus away from the question box";
    }

    static boolean close(float a, float b) {
        return Math.abs(a - b) < 0.001f;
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

package com.netease.cloudmusic;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 1.1.9: Velo's own fullscreen video player (time-aware seeking, controls over any site). */
public class Velo119FeaturesTest {

    public static void main(String[] args) throws Exception {
        stateParsing();
        labels();
        fitScale();
        scripts();
        inlineSeekHud();
        wiring();
        System.out.println("Velo119FeaturesTest OK");
    }

    static void stateParsing() {
        double[] s = FullscreenVideoLayer.parseState("\"30.00,600.00,1.5,1280,720,1,0,0,90.0,1\"");
        assert s != null && s.length == 10 && s[9] == 1 : "muted";
        assert s[0] == 30 && s[1] == 600 && s[2] == 1.5 && s[3] == 1280 && s[4] == 720;
        assert s[5] == 1 && s[6] == 0 && s[7] == 0 && s[8] == 90;
        double[] old = FullscreenVideoLayer.parseState("\"12.5,600,1,1080,1920\"");
        assert old != null && old[5] == 0 : "5-field form: playing assumed";
        assert FullscreenVideoLayer.parseState("\"\"") == null;
        assert FullscreenVideoLayer.parseState("null") == null;
        assert FullscreenVideoLayer.parseState(null) == null;
        double[] live = FullscreenVideoLayer.parseState("\"5,0,0,640,360,0,0,1,0\"");
        assert live != null && live[1] == 0 && live[2] == 1 : "live stream: no length, rate defaults to 1";
        assert live[7] == 1 : "buffering flag";
        // the orientation check still reads the first five numbers
        double[] info = FullscreenVideoLayer.parseInfo("\"30.00,600.00,1.5,1280,720,1,0,0,90.0\"");
        assert info != null && info[3] == 1280 && info[4] == 720;
    }

    static void labels() {
        assert FullscreenVideoLayer.deltaLabel(30).equals("+30 giây") : FullscreenVideoLayer.deltaLabel(30);
        assert FullscreenVideoLayer.deltaLabel(-5).equals("-5 giây");
        assert FullscreenVideoLayer.deltaLabel(0).equals("+0 giây");
        assert FullscreenVideoLayer.deltaLabel(75).equals("+1:15") : FullscreenVideoLayer.deltaLabel(75);
        assert FullscreenVideoLayer.deltaLabel(-3725).equals("-1:02:05");
        assert FullscreenVideoLayer.formatTime(323).equals("05:23");
        assert FullscreenVideoLayer.cleanTitle("Bài hát hay - YouTube").equals("Bài hát hay");
        assert FullscreenVideoLayer.cleanTitle("(3) Tin mới - YouTube").equals("Tin mới");
        assert FullscreenVideoLayer.cleanTitle(null).equals("");
        assert FullscreenVideoLayer.formatSpeed(0.25f).equals("0.25x");
        assert FullscreenVideoLayer.formatSpeed(1.75f).equals("1.75x");
        assert FullscreenVideoLayer.PANEL_SPEEDS.length == 8 && FullscreenVideoLayer.PANEL_SPEEDS[3] == 1f;
        assert FullscreenVideoLayer.nextFitMode(FullscreenVideoLayer.FIT_CONTAIN) == FullscreenVideoLayer.FIT_COVER;
        assert FullscreenVideoLayer.nextFitMode(FullscreenVideoLayer.FIT_COVER) == FullscreenVideoLayer.FIT_STRETCH;
        assert FullscreenVideoLayer.nextFitMode(FullscreenVideoLayer.FIT_STRETCH) == FullscreenVideoLayer.FIT_CONTAIN;
        assert FullscreenVideoLayer.fitLabel(FullscreenVideoLayer.FIT_COVER).equals("Lấp đầy màn hình");
    }

    static void fitScale() {
        float[] c = FullscreenVideoLayer.fitScale(2400, 1080, 1280, 720, FullscreenVideoLayer.FIT_CONTAIN);
        assert c[0] == 1f && c[1] == 1f;
        // 16:9 on a 20:9 screen: letterboxed 1920x1080 -> cover scales by 2400/1920
        float[] cover = FullscreenVideoLayer.fitScale(2400, 1080, 1280, 720, FullscreenVideoLayer.FIT_COVER);
        assert Math.abs(cover[0] - 1.25f) < 0.001f && cover[0] == cover[1];
        float[] st = FullscreenVideoLayer.fitScale(2400, 1080, 1280, 720, FullscreenVideoLayer.FIT_STRETCH);
        assert Math.abs(st[0] - 1.25f) < 0.001f && Math.abs(st[1] - 1f) < 0.001f;
        // 4:3 video on a portrait screen: pillar/letterbox handled the same way
        float[] p = FullscreenVideoLayer.fitScale(1080, 2400, 640, 480, FullscreenVideoLayer.FIT_COVER);
        assert Math.abs(p[0] - 2400f / 810f) < 0.01f;
        float[] unknown = FullscreenVideoLayer.fitScale(2400, 1080, 0, 0, FullscreenVideoLayer.FIT_COVER);
        assert unknown[0] == 1f && unknown[1] == 1f : "size unknown: untouched";
    }

    static void scripts() {
        String q = FullscreenVideoLayer.Q_JS;
        assert q.contains("window.__veloFsQ()") && q.contains("__veloFsCtl") && q.contains("__veloFsSt");
        assert q.endsWith("window.__veloFsQ()");
        assert !q.contains("innerHTML");
        String cmd = FullscreenVideoLayer.commandJs("seek", 12.5);
        assert cmd.endsWith("window.__veloFsDo('seek',12.500)") : cmd;
        assert FullscreenVideoLayer.FS_CORE_JS.contains("p.catch(function(){})") : "play() rejection is swallowed";
        assert FullscreenVideoLayer.FS_CORE_JS.contains("c==='unmute'") && FullscreenVideoLayer.FS_CORE_JS.contains("v.muted||v.volume===0");
        String frame = FullscreenVideoLayer.FS_FRAME_JS;
        assert frame.contains("e.source!==window.parent&&e.source!==window.top") : "only the page above may drive the video";
        assert frame.contains("window.top.postMessage({__veloFsSt:1");
        String fs = VeloVideoScriptBuilder.buildFrameScript(true, true);
        assert fs.contains("if(!IS_TOP){" + FullscreenVideoLayer.FS_FRAME_JS + "}");
        assert fs.contains("onJsSeekClaimed:function(t,c){_rp('claim'") : "frame seek claim reaches the app";
        String hide = FullscreenVideoLayer.pageControlsJs(true);
        assert hide.contains(FullscreenVideoLayer.HIDE_PAGE_CONTROLS_ID) && hide.contains("pointer-events:none");
        assert FullscreenVideoLayer.pageControlsJs(false).contains("removeChild");
    }

    static void inlineSeekHud() {
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert js.contains("function showSeekHud(txt,sub,frac)");
        assert js.contains("showSeekHud(fmtSec(skTarget)+(dur>0?(' / '+fmtSec(dur)):''),deltaTxt(diff),dur>0?skTarget/dur:-1)");
        assert js.contains("if(hostEl&&hostEl.tagName==='VIDEO')hostEl=hostEl.parentElement") : "HUD never inside a <video>";
        assert js.contains("gi\\u00e2y");
    }

    static void wiring() throws Exception {
        String fs = src("FullscreenVideoLayer.java");
        assert fs.contains("return playerTouch(ev, a);");
        assert fs.contains("postDelayed(poll, 120L);") && fs.contains("removeCallbacks(poll);");
        assert fs.contains("void setPipMode(boolean on)");
        String act = src("VeloBrowserActivity.java");
        assert act.contains("fullscreenVideoContainer.setPipMode(isInPictureInPictureMode);");
        assert act.contains("void exitVideoFullscreen()") && act.contains("VeloVideoBridge.downloadFromPlayer(");
        String bridge = src("VeloVideoBridge.java");
        assert bridge.contains("if (\"claim\".equals(kind))");
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/netease/cloudmusic/" + name).toPath()),
                StandardCharsets.UTF_8);
    }
}

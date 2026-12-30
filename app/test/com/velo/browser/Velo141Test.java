package com.velo.browser;

/** 1.4.1: PiP only for a video the user is watching; the element picker takes the tap itself. */
public class Velo141Test {

    public static void main(String[] args) throws Exception {
        pip();
        picker();
        System.out.println("Velo141Test OK");
    }

    static void pip() throws Exception {
        assert VeloVideoBridge.shouldAllowOsPip(false, true) && !VeloVideoBridge.shouldAllowOsPip(false, false);
        String ready = VeloVideoScriptBuilder.PIP_READY_JS;
        assert ready.contains("v.__veloUser===1||!pipSilent(v)") : "a silent video counts only after a tap on it";
        assert ready.contains("addEventListener('pointerup'") && ready.contains("t.controls&&navigator.userActivation")
                : "the WebView's own player controls send no click to the page";
        assert PageBottomFit.js(1, 2, 3).contains("if(!R)return 0;") : "a page without its first element yet";
        assert ready.contains("!c.isConnected||c.paused||c.ended") : "a player the page removed is not playing";
        assert ready.contains("pipFrames[i].t>4000") : "an embedded player that went quiet is forgotten";
        for (String js : new String[]{VeloVideoScriptBuilder.buildContentScript("t", false, true, null),
                VeloVideoScriptBuilder.buildFrameScript(true, true)}) {
            int at = js.indexOf(ready);
            assert at > 0 && at < js.indexOf("if(!BAR_ON)return;") : "also with the video bar switched off";
            assert js.contains("_rp('pip',[on?'1':'0'])") && js.contains("if(d.m==='pip')");
        }
        String bridge = Velo113FeaturesTest.src("VeloVideoBridge.java");
        assert bridge.contains("st.pipReady = false; // a page") : "a new page starts without a video";
        assert bridge.split("syncLivePipParams\\(\\(Activity\\) webView", -1).length == 2
                && bridge.contains("webView.getVisibility() == View.VISIBLE && webView.getContext()")
                : "tabs behind the shown one never touch the PiP switch";
        assert bridge.contains("releasePipPage(before)") : "the page that was in PiP is always let go";
    }

    static void picker() throws Exception {
        String js = VeloZapper.PICKER_JS;
        assert js.contains("Z.pick=function(px,py)") && !js.contains("addEventListener('click'")
                : "no tap catcher inside the page: adverts can lie above it";
        String z = Velo113FeaturesTest.src("VeloZapper.java");
        assert z.contains("setTouchGate(webView, new Picker())") && z.contains("setTouchGate(webView, null)")
                : "the page gets its touches back";
        assert Velo113FeaturesTest.src("BrowserPageClient.java").contains("ui.zapper.webView() == view) {\n            return true;");
        assert Velo113FeaturesTest.src("BrowserChromeClient.java").contains("ui.zapper.webView() == view)) {\n            return false;");
    }
}

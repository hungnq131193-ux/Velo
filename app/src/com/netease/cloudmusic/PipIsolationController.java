package com.netease.cloudmusic;

/**
 * Pure-Java video-only Picture-in-Picture geometry, aspect-ratio clamping,
 * screen-space sourceRectHint calculator, and CSP-safe DOM ancestor isolator.
 */
public final class PipIsolationController {

    // Android PiP aspect ratio hard bounds: [1/2.39, 2.39/1] => [100/239, 239/100]
    private static final double MIN_RATIO = 100.0 / 239.0;
    private static final double MAX_RATIO = 239.0 / 100.0;

    private PipIsolationController() {
    }

    public static int[] clampAspectRatio(int videoW, int videoH) {
        if (videoW <= 0 || videoH <= 0) {
            return new int[]{16, 9};
        }
        double r = (double) videoW / (double) videoH;
        if (r < MIN_RATIO) {
            return new int[]{100, 239};
        }
        if (r > MAX_RATIO) {
            return new int[]{239, 100};
        }
        int num = (int) Math.round(r * 100.0);
        num = Math.max(42, Math.min(239, num));
        return new int[]{num, 100};
    }

    /**
     * Converts CSS viewport coordinates of a playing {@code <video>} element into absolute
     * screen pixel coordinates clipped to the WebView's visible screen bounds for {@code setSourceRectHint}.
     */
    public static int[] computeSourceRectOnScreen(int webViewScreenX, int webViewScreenY,
                                                  int webViewW, int webViewH,
                                                  float cssLeft, float cssTop,
                                                  float cssW, float cssH,
                                                  float pageScale) {
        if (webViewW <= 0 || webViewH <= 0 || cssW < 32f || cssH < 24f || pageScale <= 0f) {
            return null;
        }
        int rawL = webViewScreenX + Math.round(cssLeft * pageScale);
        int rawT = webViewScreenY + Math.round(cssTop * pageScale);
        int rawR = webViewScreenX + Math.round((cssLeft + cssW) * pageScale);
        int rawB = webViewScreenY + Math.round((cssTop + cssH) * pageScale);

        int clipL = Math.max(webViewScreenX, rawL);
        int clipT = Math.max(webViewScreenY, rawT);
        int clipR = Math.min(webViewScreenX + webViewW, rawR);
        int clipB = Math.min(webViewScreenY + webViewH, rawB);

        if (clipR - clipL < 48 || clipB - clipT < 36) {
            return null;
        }
        return new int[]{clipL, clipT, clipR, clipB};
    }

    /**
     * CSP-safe JS helper used ONLY when entering OS PiP from a Fullscreen video session:
     * 1. {@code window.__veloSetFsPipClean(active, resume)} hides player control overlays while in HTML5 fullscreen.
     * 2. {@code window.__veloEnterOsPip(resume)} / {@code window.__veloExitOsPip()} keeps the {@code <video>}
     *    (or fullscreen player {@code <iframe>}) pinned to 100vw x 100vh on a pure black canvas when Chromium
     *    WebView exits {@code onShowCustomView} upon resizing into the small OS PiP window.
     */
    public static String buildFullscreenPipCleanJs() {
        return "var fsPipActive=false,fsPipSheet=null,pipTarget=null,pipScrollX=0,pipScrollY=0,pipSavedStyle='';"
                // 1.2.0: where the reader was before the video went fullscreen. Fullscreen (and the
                // resizes around it) report scrollY 0, so reading it when PiP starts lost the place.
                + "var preFsX=window.scrollX||0,preFsY=window.scrollY||0,preFsResizeAt=0;"
                + "window.addEventListener('resize',function(){preFsResizeAt=Date.now();},true);"
                + "window.addEventListener('scroll',function(){"
                + "if(fsPipActive||document.fullscreenElement||document.webkitFullscreenElement)return;"
                + "if(Date.now()-(window.__veloPipScrollAt||0)<1500)return;"
                + "if(Date.now()-preFsResizeAt<800&&!(window.scrollY||0)&&preFsY>0)return;"
                + "preFsX=window.scrollX||0;preFsY=window.scrollY||0;},{capture:true,passive:true});"
                // the page left fullscreen by itself (or on the way to PiP): back to where the reader was
                + "var fsWasOn=false;function fsBackToPlace(){if(fsPipActive)return;var x=preFsX,y=preFsY,n=0;"
                + "var f=function(){if(fsPipActive||document.fullscreenElement||document.webkitFullscreenElement)return;"
                + "if(Math.abs((window.scrollY||0)-y)>4){try{window.scrollTo(x,y);}catch(e){}}if(++n<5)setTimeout(f,n*200);};f();}"
                + "var fsChg=function(){var on=!!(document.fullscreenElement||document.webkitFullscreenElement);"
                + "if(fsWasOn&&!on)fsBackToPlace();fsWasOn=on;};"
                + "document.addEventListener('fullscreenchange',fsChg,true);document.addEventListener('webkitfullscreenchange',fsChg,true);"
                + "function fsPipRelayout(x,y){var f=function(){try{window.dispatchEvent(new Event('resize'));}catch(e){}"
                + "if(Math.abs((window.scrollY||0)-y)>4||Math.abs((window.scrollX||0)-x)>4){try{window.scrollTo(x,y);}catch(e){}}};"
                + "f();setTimeout(f,120);setTimeout(f,400);}"
                + "function clearFsPipClean(exiting){"
                + "var wasPip=fsPipActive||!!pipTarget;"
                + "fsPipActive=false;"
                + "var st=document.getElementById('__velo_pip_fs_clean');"
                + "if(st&&st.parentNode)st.parentNode.removeChild(st);"
                + "if(fsPipSheet&&document.adoptedStyleSheets){try{var a=document.adoptedStyleSheets,b=[];"
                + "for(var i=0;i<a.length;i++)if(a[i]!==fsPipSheet)b.push(a[i]);"
                + "document.adoptedStyleSheets=b;}catch(e){}}"
                + "fsPipSheet=null;"
                + "var ch=document.querySelectorAll('[data-velo-pip-chain],[data-velo-pip-target]');"
                + "for(var i=0;i<ch.length;i++){ch[i].removeAttribute('data-velo-pip-chain');ch[i].removeAttribute('data-velo-pip-target');}"
                + "if(pipTarget){try{pipTarget.style.cssText=pipSavedStyle||'';}catch(e){}pipTarget=null;"
                + "if(exiting){try{window.scrollTo(pipScrollX,pipScrollY);}catch(e){}}}"
                // players that size the video from JS re-measure; the page goes back to the reader's place
                + "if(wasPip&&exiting){preFsResizeAt=Date.now();fsPipRelayout(pipScrollX,pipScrollY);}"
                + "else if(exiting&&window.__veloPipScrollBack){var sb=window.__veloPipScrollBack;window.__veloPipScrollBack=null;"
                + "preFsResizeAt=Date.now();fsPipRelayout(sb[0],sb[1]);}}"
                + "window.__veloEnterOsPip=function(resume){"
                + "var t=miniVid||activeVid||findBestDomVideo();"
                + "if(t&&t.isConnected===false)t=null;"
                + "if(!t){var ifs=document.querySelectorAll('iframe');"
                + "for(var j=0;j<ifs.length;j++){var ir=ifs[j].getBoundingClientRect();"
                + "if(ir.width>=160&&ir.height>=90){t=ifs[j];break;}}}"
                + "if(!t)return false;"
                + "if(fsPipActive&&pipTarget===t&&t.isConnected!==false){if(resume&&t.tagName==='VIDEO'&&t.paused){try{var _q=t.play();if(_q&&_q.catch)_q.catch(function(){});}catch(e){}}return true;}"
                + "if(miniVid)exitInAppMini();"
                + "clearFsPipClean();fsPipActive=true;"
                + "if(bar)bar.style.display='none';"
                + "pipTarget=t;pipScrollX=preFsX;pipScrollY=preFsY;"
                + "try{window.scrollTo(0,0);}catch(e){}"
                + "t.setAttribute('data-velo-pip-target','1');"
                + "pipSavedStyle=t.style.cssText||'';"
                + "try{t.style.cssText='position:fixed!important;left:0!important;top:0!important;right:0!important;bottom:0!important;"
                + "inset:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;"
                + "object-fit:contain!important;background:#000!important;display:block!important;visibility:visible!important;"
                + "opacity:1!important;z-index:2147483647!important;margin:0!important;padding:0!important;border:0!important;"
                + "transform:none!important;will-change:none!important;';}catch(e){}"
                + "var anc=t.parentNode;"
                + "while(anc){if(anc.nodeType===1)anc.setAttribute('data-velo-pip-chain','1');"
                + "anc=(anc.nodeType===11&&anc.host)?anc.host:anc.parentNode;}"
                + "var css='html,body,[data-velo-pip-chain]{background:#000!important;background-image:none!important;"
                + "color:transparent!important;transform:none!important;contain:none!important;filter:none!important;"
                + "will-change:none!important;backdrop-filter:none!important;-webkit-backdrop-filter:none!important;container-type:normal!important;"
                + "perspective:none!important;clip-path:none!important;overflow:hidden!important;margin:0!important;"
                + "padding:0!important;border:0!important;box-shadow:none!important;position:static!important;"
                + "width:100vw!important;height:100vh!important;min-height:0!important;max-width:none!important;max-height:none!important;}"
                + "html::before,html::after,body::before,body::after,[data-velo-pip-chain]::before,[data-velo-pip-chain]::after{"
                + "display:none!important;content:none!important;}"
                + "body *:not([data-velo-pip-chain]):not([data-velo-pip-target]),"
                + "html>*:not(head):not(body):not([data-velo-pip-chain]):not([data-velo-pip-target]){"
                + "display:none!important;visibility:hidden!important;opacity:0!important;pointer-events:none!important;}"
                + "[data-velo-pip-target=\"1\"]{display:block!important;position:fixed!important;left:0!important;top:0!important;"
                + "right:0!important;bottom:0!important;inset:0!important;width:100vw!important;height:100vh!important;"
                + "max-width:none!important;max-height:none!important;object-fit:contain!important;background:#000!important;"
                + "visibility:visible!important;opacity:1!important;z-index:2147483647!important;margin:0!important;"
                + "padding:0!important;border:0!important;transform:none!important;will-change:none!important;}';"
                + "var applied=false;"
                + "try{if(window.CSSStyleSheet&&document.adoptedStyleSheets!==undefined){"
                + "var sh=new CSSStyleSheet();sh.replaceSync(css);"
                + "document.adoptedStyleSheets=document.adoptedStyleSheets.concat([sh]);fsPipSheet=sh;applied=true;}}catch(e){}"
                + "if(!applied){var root=document.head||document.documentElement;"
                + "if(root){var st=document.createElement('style');st.id='__velo_pip_fs_clean';st.textContent=css;root.appendChild(st);}}"
                + "if(resume&&t.tagName==='VIDEO'&&t.paused){try{var _p=t.play();if(_p&&typeof _p.catch==='function')_p.catch(function(){});}catch(e){}}"
                + "return true;};"
                + "window.__veloExitOsPip=function(){clearFsPipClean(true);};"
                + "window.__veloSetFsPipClean=function(active,resume){"
                + "return active?window.__veloEnterOsPip(resume):(clearFsPipClean(true),false);};";
    }
}

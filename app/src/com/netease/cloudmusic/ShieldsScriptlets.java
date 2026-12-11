package com.netease.cloudmusic;

import android.content.Context;

/**
 * Page-level AdGuard & privacy scriptlets:
 * 1. Clean URLs (strips fbclid, gclid, utm_*, mc_eid, igshid with history.replaceState)
 * 2. Trusted-gesture Popup & Clickjacking Overlay Guard (blocks background window.open & transparent full-page ad traps)
 * 3. Event-driven YouTube Mobile video ad auto-skip (MutationObserver, zero setInterval polling!)
 */
public final class ShieldsScriptlets {

    private ShieldsScriptlets() {
    }

    public static String getPageScriptlet(Context ctx) {
        if (ctx == null) {
            return "";
        }
        boolean shieldsOn = VeloConfig.isShieldsEnabled(ctx);
        boolean cleanUrls = shieldsOn && VeloConfig.isCleanUrlsEnabled(ctx);
        boolean blockPopups = VeloConfig.isBlockPopupsEnabled(ctx);
        if (!shieldsOn && !blockPopups) {
            return "";
        }
        int key = (cleanUrls ? 1 : 0) | (blockPopups ? 2 : 0);
        Object[] c = cachedScriptlet;
        if (c != null && (Integer) c[0] == key) {
            return (String) c[1];
        }
        String built = buildPageScriptletSource(cleanUrls, blockPopups);
        cachedScriptlet = new Object[]{key, built};
        return built;
    }

    /** {key, source}: one reference so a reader never pairs a key with another key's source. */
    private static volatile Object[] cachedScriptlet;

    public static String buildPageScriptletSource(boolean cleanUrls) {
        return buildPageScriptletSource(cleanUrls, true);
    }

    public static String buildPageScriptletSource(boolean cleanUrls, boolean blockPopups) {
        return "(function(){"
                + "if(window.__veloShieldBooted)return;window.__veloShieldBooted=true;"
                + "var host=(location.hostname||'').toLowerCase();"
                + (cleanUrls
                ? "try{if(location.search&&location.search.length>1){"
                + "var BAD={fbclid:1,gclid:1,dclid:1,msclkid:1,twclid:1,yclid:1,mc_eid:1,igshid:1,ttclid:1,"
                + "utm_source:1,utm_medium:1,utm_campaign:1,utm_term:1,utm_content:1,utm_id:1,_hsenc:1,_hsmi:1,mkt_tok:1,vero_id:1};"
                + "var u=new URL(location.href),ch=false;"
                + "Array.from(u.searchParams.keys()).forEach(function(k){if(BAD[k.toLowerCase()]){u.searchParams.delete(k);ch=true;}});"
                + "if(ch&&history.replaceState)history.replaceState(null,'',u.toString());}}catch(e){}"
                : "")
                + (blockPopups
                ? "try{var _lastTrustTs=0;"
                + "document.addEventListener('pointerup',function(e){if(e&&e.isTrusted)_lastTrustTs=Date.now();},true);"
                + "document.addEventListener('touchend',function(e){if(e&&e.isTrusted)_lastTrustTs=Date.now();},true);"
                + "var _origOpen=window.open;"
                + "if(typeof _origOpen==='function'){"
                + "window.open=function(u,n,f){"
                + "var s=String(u||'');"
                + "if(!s||s==='about:blank'||/^javascript:/i.test(s))return null;"
                + "var ev=window.event;"
                + "var trusted=(ev&&ev.isTrusted)||(Date.now()-_lastTrustTs<900);"
                + "if(!trusted)return null;"
                + "return _origOpen.apply(window,arguments);};}}catch(e){}"
                : "")
                + "if(host.indexOf('youtube.com')>=0||host==='youtu.be'){"
                + "var ytRule='ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ytm-companion-ad-renderer,"
                + "ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,#masthead-ad,.ytp-ad-overlay-container,"
                + ".ytp-ad-message-container,ytm-statement-banner-renderer,ytm-SearchPyvRenderer{display:none!important;}';"
                + "var ytOk=false;try{if(window.CSSStyleSheet&&document.adoptedStyleSheets!==undefined){"
                + "var ys=new CSSStyleSheet();ys.replaceSync(ytRule);"
                + "document.adoptedStyleSheets=document.adoptedStyleSheets.concat([ys]);ytOk=true;}}catch(e){}"
                + "if(!ytOk){var ytCss=document.createElement('style');ytCss.textContent=ytRule;"
                + "var yr=document.head||document.documentElement;if(yr)yr.appendChild(ytCss);}"
                + "function skipYtAd(){try{"
                + "var player=document.querySelector('#movie_player.ad-showing,.html5-video-player.ad-showing');"
                + "if(!player)return;"
                + "var btn=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');"
                + "if(btn)btn.click();"
                + "var v=player.querySelector('video');if(v&&v.duration>0&&v.duration<180){v.muted=true;v.currentTime=v.duration;}"
                + "}catch(e){}}"
                + "var observedPlayer=null;"
                + "function attachYtObserver(){try{"
                + "var p=document.querySelector('#movie_player,.html5-video-player');"
                + "if(p&&p!==observedPlayer){observedPlayer=p;"
                + "new MutationObserver(skipYtAd).observe(p,{attributes:true,attributeFilter:['class']});"
                + "skipYtAd();}}catch(e){}}"
                + "attachYtObserver();"
                + "document.addEventListener('loadeddata',function(){attachYtObserver();skipYtAd();},true);"
                + "document.addEventListener('play',function(){attachYtObserver();skipYtAd();},true);"
                + "}"
                + "})();";
    }
}

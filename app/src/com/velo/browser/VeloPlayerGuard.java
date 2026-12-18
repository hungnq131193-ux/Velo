package com.velo.browser;

/**
 * 1.2.9: pressing play on a video page must not take the user to another site.
 *
 * <p>Film / video sites put ad catchers over the player: a transparent link (or empty positioned box)
 * stretched over the video that opens an ad, a pop-under or the ad in this tab, and disappears after the
 * first tap. To Velo such a tap looked like a tap on a real link, so the 1.2.7 tap checks let it through.
 *
 * <p>{@link #TOP_JS} runs in the top document (inside the media content script, where {@code BRIDGE},
 * {@code TOKEN} and {@code IS_TOP} exist). On the first touch it looks at what is under the finger:
 * <ul>
 *   <li>a player under the finger ({@code <video>}, a big iframe, or a box with a player-like class) tells
 *   the app ({@code onPlayerTap}): for {@link VeloBrowserActivity#VIDEO_TAP_GUARD_MS} the page may not move
 *   to or open another site;</li>
 *   <li>a link to another site, or an empty transparent positioned box, lying over at least
 *   {@link #COVER_PERCENT}% of that player but not part of it, is switched off ({@code pointer-events:none})
 *   before the browser picks the click target, so the same tap lands on the player. The page's own
 *   handlers never see the touch on it.</li>
 * </ul>
 * Embedded players (cross-origin iframes) report a touch through the frame relay ({@code ptap}).
 */
final class VeloPlayerGuard {

    private VeloPlayerGuard() {
    }

    /** How long after a touch on the player the page may not open or move to anything (JS side). */
    static final long ARM_MS = 10000L;

    /** An overlay is an ad catcher only when it covers this share of the player. */
    static final int COVER_PERCENT = 40;

    /** Class / id words of player boxes (also before a {@code <video>} exists: poster + play button). */
    static final String PLAYER_CLASS_RE =
            "/(^|[\\s_-])(plyr|jwplayer|jw-wrapper|jw-media|video-js|vjs-tech|dplayer|artplayer|art-video-player"
                    + "|flowplayer|mejs__container|player|video-player|videoplayer|player-wrapper|player-container|aspect-video|aspect-w-16)"
                    + "([\\s_-]|$)/i";

    static final String TOP_JS = "if(IS_TOP&&!window.__veloPlayerGuard){window.__veloPlayerGuard=1;(function(){"
            + "var PL=" + PLAYER_CLASS_RE + ";"
            + "function cls(e){try{var c=e.className;if(c&&typeof c!=='string')c=c.baseVal||'';return (c||'')+' '+(e.id||'');}catch(x){return '';}}"
            + "function box(e){try{return e.getBoundingClientRect();}catch(x){return null;}}"
            + "function big(r){return r&&r.width>=180&&r.height>=100;}"
            + "function playerAt(x,y){var st=[];try{st=document.elementsFromPoint(x,y)||[];}catch(e){}"
            + "for(var i=0;i<st.length;i++){var t=st[i].tagName;if(t==='VIDEO'||(t==='IFRAME'&&big(box(st[i]))))return st[i];}"
            // a poster frame holding a (still hidden) video: video-shaped, never the page itself
            + "function frame(e){if(e===document.body||e===document.documentElement)return false;var r=box(e);"
            + "return big(r)&&r.height<innerHeight*0.9&&r.width/r.height>=1.2&&r.width/r.height<=2.6&&!!(e.querySelector&&e.querySelector('video'));}"
            + "for(var j=0;j<st.length;j++){var c=st[j];if(c===document.body||c===document.documentElement)continue;"
            + "if((PL.test(cls(c))&&big(box(c)))||frame(c))return c;}return null;}"
            + "function playerRoot(m){var root=m,e=m.parentElement,n=0;"
            + "while(e&&e!==document.body&&e!==document.documentElement&&n<8){if(PL.test(cls(e)))root=e;e=e.parentElement;n++;}return root;}"
            + "function siteOf(h){h=String(h||'').toLowerCase().replace(/\\.$/,'');var p=h.split('.');if(p.length<=2)return h;"
            + "var sl=p[p.length-2];var two=sl.length<=3&&/^(com|net|org|gov|edu|co|ac|biz|info)$/.test(sl);return p.slice(two?-3:-2).join('.');}"
            + "function crossSite(href){try{var u=new URL(href,location.href);"
            + "if(u.protocol==='javascript:')return false;if(!/^https?:$/.test(u.protocol))return true;"
            + "return siteOf(u.hostname)!==siteOf(location.hostname);}catch(e){return false;}}"
            + "function covers(el,pr){var a=box(el),b=box(pr);if(!a||!b||b.width<=0||b.height<=0)return false;"
            + "var w=Math.min(a.right,b.right)-Math.max(a.left,b.left),h=Math.min(a.bottom,b.bottom)-Math.max(a.top,b.top);"
            + "return w>0&&h>0&&w*h*100>=b.width*b.height*" + COVER_PERCENT + ";}"
            + "function emptyCatcher(t,m){try{var s=getComputedStyle(t);if(s.position!=='absolute'&&s.position!=='fixed')return false;"
            // the player's own click layer sits right next to the video: an ad box comes from far up the tree
            + "var ca=t.parentElement,d=0;while(ca&&!ca.contains(m))ca=ca.parentElement;"
            + "for(var e=m;e&&e!==ca;e=e.parentElement)d++;if(ca&&ca!==document.body&&ca!==document.documentElement&&d<=3)return false;"
            + "if(parseFloat(s.opacity)<0.05)return true;"
            + "var bg=s.backgroundColor,clear=(bg==='transparent'||/rgba\\([^)]*,\\s*0(\\.0+)?\\)$/.test(bg))&&s.backgroundImage==='none';"
            + "return clear&&!(t.textContent||'').trim()&&!t.querySelector('img,svg,video,canvas,button,input,iframe');}catch(e){return false;}}"
            + "var off=[],lastTap=0,lastDownAt=0,plCached=false,plCheckAt=0;"
            + "function hasPlayerDom(){if(document.getElementsByTagName('video').length>0||document.getElementsByTagName('iframe').length>0)return true;"
            + "var now=Date.now();if(now-plCheckAt<1500)return plCached;plCheckAt=now;"
            + "try{plCached=!!(document.querySelector&&document.querySelector('[class*=\"player\"],[id*=\"player\"],[class*=\"vjs-\"],[class*=\"jw-\"],[class*=\"plyr\"],[class*=\"aspect-video\"]'));}catch(e){plCached=false;}"
            + "return plCached;}"
            + "function isOff(t){for(var i=0;i<off.length;i++){if(off[i]===t||off[i].contains(t))return true;}return false;}"
            + "function down(e){var t=e.target;if(!t||t.nodeType!==1)return;"
            + "if(isOff(t)){e.stopImmediatePropagation();return;}"
            + "var now0=Date.now();if(e.type==='pointerdown')lastDownAt=now0;else if(e.type==='touchstart'&&now0-lastDownAt<80)return;"
            + "if(!hasPlayerDom()){if(e.isTrusted)window.__veloArmedUntil=0;return;}"
            + "var p=e.touches&&e.touches[0]?e.touches[0]:e,x=p.clientX,y=p.clientY;if(typeof x!=='number')return;"
            + "var m=playerAt(x,y);if(!m){if(e.isTrusted)window.__veloArmedUntil=0;return;}"
            + "if(BRIDGE&&BRIDGE.on&&!BRIDGE.on())return;"
            + "window.__veloPev=e;window.__veloPevUntil=Date.now()+1500;"
            + "window.__veloArmedUntil=Date.now()+" + ARM_MS + ";"
            + "var now=Date.now();if(now-lastTap>300){lastTap=now;try{if(BRIDGE&&BRIDGE.onPlayerTap)BRIDGE.onPlayerTap(TOKEN,location.href);}catch(err){}}"
            + "var root=playerRoot(m);if(root.contains(t)||t.contains(root))return;"
            + "var a=t.closest?t.closest('a[href]'):null,bad=null;"
            + "if(a){if(!a.contains(root)&&crossSite(a.getAttribute('href'))&&covers(a,root))bad=a;}"
            + "else if(emptyCatcher(t,m)&&covers(t,root))bad=t;"
            + "if(!bad)return;"
            + "try{bad.style.setProperty('pointer-events','none','important');}catch(err){}"
            + "off.push(bad);e.stopImmediatePropagation();"
            + "try{if(BRIDGE&&BRIDGE.onAdLayer)BRIDGE.onAdLayer(TOKEN,location.href,a?String(a.href):'');}catch(err){}}"
            + "function later(e){var t=e.target;"
            // the rest of the same tap (touchend, mousedown, click...) on the player is shielded too
            + "if(Date.now()<(window.__veloPevUntil||0)){var q=e.changedTouches&&e.changedTouches[0]?e.changedTouches[0]:e;"
            + "if(typeof q.clientX==='number'&&hasPlayerDom()&&playerAt(q.clientX,q.clientY))window.__veloPev=e;}"
            + "if(!t||t.nodeType!==1||!isOff(t))return;"
            // no preventDefault on touch / pointer ends: that would cancel the click the tap is forwarded as
            + "e.stopImmediatePropagation();if(e.cancelable&&/^(click|auxclick|mouse)/.test(e.type))e.preventDefault();"
            // the same tap goes on to what lies under the switched-off catcher (play button, video)
            + "if(e.type==='click'&&typeof e.clientX==='number'){var u=null;try{u=document.elementFromPoint(e.clientX,e.clientY);}catch(x){}"
            + "if(u&&!isOff(u)){try{(window.__veloDispatch||u.dispatchEvent).call(u,new MouseEvent('click',{bubbles:true,cancelable:true,view:window,"
            + "clientX:e.clientX,clientY:e.clientY}));}catch(x){}}}}"
            + "var DP=['pointerdown','touchstart'],LP=['pointerup','touchend'],LM=['mouseup','click','auxclick'];"
            + "for(var i=0;i<DP.length;i++)window.addEventListener(DP[i],down,{capture:true,passive:true});"
            + "window.addEventListener('mousedown',down,{capture:true,passive:false});"
            + "for(var j=0;j<LP.length;j++)window.addEventListener(LP[j],later,{capture:true,passive:true});"
            + "for(var k=0;k<LM.length;k++)window.addEventListener(LM[k],later,{capture:true,passive:false});"
            + "})();}";

    /** Name of the token-free bridge of {@link #DOC_START_JS} (it can only make Velo stricter). */
    static final String JS_NAME = "__veloJumpGuard";

    /**
     * Traps that only bite while armed (right after a touch on the player): {@code window.open}, script
     * clicks / synthetic click events on links that open a new window or another site, and form submits
     * into a new window, the top window or another site. Installed before any page script, so ad code
     * cannot keep the native functions (it would otherwise copy {@code window.open} on load).
     */
    static final String ARMED_TRAPS_JS = "(function(){if(window.__veloArmedTraps)return;window.__veloArmedTraps=1;"
            + "function armed(){return Date.now()<(window.__veloArmedUntil||0);}"
            + "function site(h){h=String(h||'').toLowerCase();var p=h.split('.');if(p.length<=2)return h;"
            + "var sl=p[p.length-2];return p.slice(sl.length<=3&&/^(com|net|org|gov|edu|co|ac|biz|info)$/.test(sl)?-3:-2).join('.');}"
            + "function away(u){try{var x=new URL(String(u||''),location.href);if(x.protocol==='javascript:')return false;"
            + "if(!/^https?:$/.test(x.protocol))return true;return site(x.hostname)!==site(location.hostname);}catch(e){return false;}}"
            + "function note(k,u){try{var J=window." + JS_NAME + ";if(J)J.blocked(String(k),String(u||''));}catch(e){}}"
            + "var W=window,o=W.open;"
            + "if(typeof o==='function'){W.open=function(u){if(armed()){note('open',u);return null;}return o.apply(this,arguments);};}"
            + "var A=HTMLAnchorElement.prototype,ac=A.click;"
            + "A.click=function(){if(armed()&&(this.target==='_blank'||away(this.getAttribute('href')))){note('a.click',this.href);return;}"
            + "return ac.apply(this,arguments);};"
            + "var E=EventTarget.prototype,de=E.dispatchEvent;window.__veloDispatch=de;"
            + "E.dispatchEvent=function(ev){try{if(armed()&&ev&&!ev.isTrusted&&/^(click|auxclick)$/.test(ev.type)&&this.closest){"
            + "var a=this.closest('a[href]');if(a&&(a.target==='_blank'||away(a.getAttribute('href')))){note('a.dispatch',a.href);return false;}}}catch(e){}"
            + "return de.apply(this,arguments);};"
            + "var F=HTMLFormElement.prototype;"
            + "function badForm(f){var t=String(f.target||'').toLowerCase();return t==='_blank'||t==='_top'||t==='_parent'||away(f.getAttribute('action')||location.href);}"
            + "var fs=F.submit;F.submit=function(){if(armed()&&badForm(this)){note('form',this.action);return;}return fs.apply(this,arguments);};"
            + "var rs=F.requestSubmit;if(rs){F.requestSubmit=function(){if(armed()&&badForm(this)){note('form',this.action);return;}"
            + "return rs.apply(this,arguments);};}"
            // a bot-check page must see the native functions again (VeloPageGuard runs the undo list)
            + "try{var G=window.__veloGuard;if(G&&G.u)G.u.push(function(){if(o)W.open=o;A.click=ac;E.dispatchEvent=de;F.submit=fs;"
            + "if(rs)F.requestSubmit=rs;window.__veloArmedUntil=0;});}catch(e){}"
            + "})();";

    /**
     * Listeners that pages add on window / document / html / body for touch, pointer, mouse and click events
     * are wrapped: for an event of a touch on the player ({@code window.__veloPev}, set by the guard's first
     * capture listener) their preventDefault / stopPropagation do nothing, so a pop-under script that catches
     * every touch at the document cannot swallow the tap on play. Elements' own listeners are not touched.
     */
    static final String TAP_SHIELD_JS = "(function(){if(window.__veloTapShield)return;window.__veloTapShield=1;"
            + "var ET=EventTarget.prototype,ael=ET.addEventListener,rel=ET.removeEventListener,M=new WeakMap();"
            + "var TY=/^(touchstart|touchend|pointerdown|pointerup|mousedown|mouseup|click)$/;"
            + "function top(o){return o===window||o===document||o===document.documentElement||o===document.body;}"
            + "function noop(){}"
            + "ET.addEventListener=function(t,fn,o){if(!fn||!TY.test(String(t))||!top(this))return ael.apply(this,arguments);"
            + "var w=M.get(fn);if(!w){w=function(ev){var mark=ev&&ev===window.__veloPev;"
            + "if(mark){try{Object.defineProperty(ev,'preventDefault',{value:noop,configurable:true});"
            + "Object.defineProperty(ev,'stopPropagation',{value:noop,configurable:true});"
            + "Object.defineProperty(ev,'stopImmediatePropagation',{value:noop,configurable:true});}catch(x){}}"
            + "try{return typeof fn==='function'?fn.apply(this,arguments):(fn.handleEvent&&fn.handleEvent(ev));}"
            + "finally{if(mark){try{delete ev.preventDefault;delete ev.stopPropagation;delete ev.stopImmediatePropagation;}catch(x){}}}};"
            + "M.set(fn,w);}return ael.call(this,t,w,o);};"
            + "ET.removeEventListener=function(t,fn,o){var w=fn?M.get(fn):null;return rel.call(this,t,w||fn,o);};"
            + "try{var G=window.__veloGuard;if(G&&G.u)G.u.push(function(){ET.addEventListener=ael;ET.removeEventListener=rel;});}catch(e){}"
            + "})();";

    /**
     * Document-start script for the top document: the player guard and the armed traps run before any page
     * script, so their touch listeners come first and ad code never sees the touch on a switched-off catcher.
     */
    static final String DOC_START_JS = "(function(){if(window.top!==window.self)return;"
            + "var IS_TOP=true,TOKEN='';var J=window." + JS_NAME + ";"
            + "var BRIDGE=J?{on:function(){try{return J.on();}catch(e){return true;}},onPlayerTap:function(){try{J.playerTap();}catch(e){}},"
            + "onAdLayer:function(t,u,h){try{J.adLayer(String(h||''));}catch(e){}}}:null;"
            + ARMED_TRAPS_JS + TAP_SHIELD_JS + TOP_JS + "})();";

    /** Bridge of {@link #DOC_START_JS}: a touch on the player, a switched-off catcher, a trapped open. */
    static final class JumpBridge {
        private final android.webkit.WebView webView;

        JumpBridge(android.webkit.WebView webView) {
            this.webView = webView;
        }

        /** Whether the guard bites (either "Chặn cửa sổ bật lên" or "Chặn trang tự chuyển hướng" is on). */
        @android.webkit.JavascriptInterface
        public boolean on() {
            android.content.Context c = webView.getContext();
            return c != null && (VeloConfig.isBlockPopupsEnabled(c) || VeloConfig.isBlockAutoRedirectsEnabled(c));
        }

        @android.webkit.JavascriptInterface
        public void playerTap() {
            VeloVideoBridge.notePlayerTap(webView);
        }

        @android.webkit.JavascriptInterface
        public void adLayer(String href) {
            VeloVideoBridge.notePlayerTap(webView);
            VeloJumpLog.add("js", "lớp phủ quảng cáo", href);
        }

        @android.webkit.JavascriptInterface
        public void blocked(String kind, String url) {
            VeloJumpLog.add("js", "chặn " + kind, url);
        }
    }

    /** Sub-frame part (an embedded player): a touch in a frame that holds a video counts as a player tap. */
    static final String FRAME_JS = "window.addEventListener('pointerdown',function(){try{"
            + "if(document.querySelector('video'))_rp('ptap',['1']);}catch(e){}},true);";
}

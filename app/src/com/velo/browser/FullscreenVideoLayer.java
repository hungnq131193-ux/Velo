package com.velo.browser;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * Fullscreen web video (WebChromeClient custom view) shown in Velo's own player (1.1.9):
 *
 * <ul>
 *   <li>its own controls over any site, embedded (cross-origin iframe) players included: back, title,
 *       download, picture-in-picture; rewind 10 s / play-pause / forward 10 s; a seek bar with the
 *       current time and the length; lock, playback speed, picture size (fit / fill / stretch) and rotate;</li>
 *   <li>drag sideways anywhere: seek, the target time ("05:23 / 20:10", "+30 giây") shown big in the
 *       middle and on the seek bar while dragging;</li>
 *   <li>drag up/down on the left half: screen brightness; on the right half: media volume;</li>
 *   <li>double tap the left / right side: back / forward 10 s (more taps add 10 s), the middle: play/pause;</li>
 *   <li>touch and hold: plays at 2x until released; pinch: fill the screen / fit the video;</li>
 *   <li>a tap shows / hides the controls; they hide by themselves while the video plays.</li>
 * </ul>
 *
 * The video's state comes from the page by script ({@link #Q_JS}); embedded players answer through the
 * sub-frame script ({@link #FS_FRAME_JS}). When no video answers (very old WebView without sub-frame
 * scripts), or the user picks the site's own controls, the layer falls back to gestures over the page's
 * player (the page keeps receiving plain taps).
 */
final class FullscreenVideoLayer extends FrameLayout {

    interface Host {
        WebView activeWebView();

        /** Leaves fullscreen (same as the system back). */
        void exitFullscreen();

        void enterPip();

        void downloadVideo();
    }

    private static final int MODE_NONE = 0;
    private static final int MODE_BRIGHTNESS = 1;
    private static final int MODE_VOLUME = 2;
    private static final int MODE_SEEK = 3;
    private static final int MODE_PASS = 4;
    private static final int MODE_DOUBLE_TAP = 5;
    private static final int MODE_HOLD = 6;
    private static final int MODE_PINCH = 7;

    static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 0.5f, 0.75f};
    /** Speeds offered by the player's speed panel, in order. */
    static final float[] PANEL_SPEEDS = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    static final int FIT_CONTAIN = 0;
    static final int FIT_COVER = 1;
    static final int FIT_STRETCH = 2;
    private static final long DOUBLE_TAP_MS = 300L;
    private static final long CONTROLS_SHOW_MS = 3200L;
    private static final long PLAYER_HIDE_MS = 3500L;
    private static final long LONG_PRESS_MS = 450L;

    /** Finds the fullscreen (or largest playing) video of the page and returns time info. */
    static final String PICK_VIDEO_JS = "(function(){if(!window.__veloFsV){"
            // remember when the page last paused: the first tap of a double tap may pause the player
            + "document.addEventListener('pause',function(){window.__veloFsPauseAt=Date.now();},true);"
            + "window.__veloFsV=function(){"
            + "var r=document.fullscreenElement||document.webkitFullscreenElement,vs=[];"
            + "try{if(r){if(r.tagName==='VIDEO')return r;vs=r.querySelectorAll('video');}"
            + "if(!vs.length)vs=document.querySelectorAll('video');}catch(e){}"
            + "var best=null,ba=0;for(var i=0;i<vs.length;i++){var v=vs[i],b=v.getBoundingClientRect(),"
            + "a=b.width*b.height;if(!v.paused)a*=4;if(a>ba){ba=a;best=v;}}return best;};}"
            + "var v=window.__veloFsV();if(!v)return '';"
            + "return [v.currentTime||0,isFinite(v.duration)?v.duration:0,v.playbackRate||1,"
            + "v.videoWidth||0,v.videoHeight||0].join(',');})()";

    /**
     * Shared by the top frame and every sub-frame: {@code __vfSt(v)} = "cur,dur,rate,w,h,paused,ended,
     * buffering,bufferedEnd"; {@code __vfDo(v,cmd,arg)} runs play / pause / toggle / seek / by / rate.
     */
    static final String FS_CORE_JS = "var __vfPick=function(el){if(!el)return null;if(el.tagName==='VIDEO')return el;"
            + "var vs=el.querySelectorAll?el.querySelectorAll('video'):[],best=null,ba=-1;"
            + "for(var i=0;i<vs.length;i++){var v=vs[i],b=v.getBoundingClientRect?v.getBoundingClientRect():{width:0,height:0};"
            + "if(b.width<4&&b.height<4&&v.paused&&(v.currentTime||0)===0)continue;"
            + "var a=Math.max(1,b.width*b.height)+((v.videoWidth||0)*(v.videoHeight||0)*0.01);"
            + "if(!v.paused&&!v.ended)a*=8;else if((v.currentTime||0)>0||v.readyState>=2)a*=2;"
            + "if(a>ba){ba=a;best=v;}}return best;};"
            + "var __vfSt=function(v){var b=0;try{var bf=v.buffered,t=v.currentTime||0;"
            + "for(var i=0;i<bf.length;i++){if(bf.start(i)<=t+1)b=bf.end(i);}}catch(e){}"
            + "return [(v.currentTime||0).toFixed(2),isFinite(v.duration)?(+v.duration).toFixed(2):0,v.playbackRate||1,"
            + "v.videoWidth||0,v.videoHeight||0,v.paused?1:0,v.ended?1:0,(!v.paused&&v.readyState<3)?1:0,(+b).toFixed(1),(v.muted||v.volume===0)?1:0].join(',');};"
            + "var __vfDo=function(v,c,a){try{"
            + "if(c==='play'||(c==='toggle'&&(v.paused||v.ended))){if(window.__veloClearPipGuard)window.__veloClearPipGuard();if(v.ended)v.currentTime=0;var p=v.play();if(p&&p.catch)p.catch(function(){});}"
            + "else if(c==='pause'||c==='toggle'){if(window.__veloUserPaused)window.__veloUserPaused();v.pause();try{var mp=v.closest&&v.closest('#movie_player');if(mp&&typeof mp.pauseVideo==='function')mp.pauseVideo();}catch(e2){}}"
            + "else if(c==='seek'||c==='by'){var d=isFinite(v.duration)?v.duration:1e9,t=c==='by'?(v.currentTime||0)+(+a):+a;"
            + "v.currentTime=Math.max(0,Math.min(d-0.3,t));}"
            + "else if(c==='unmute'){v.muted=false;if(v.volume===0)v.volume=1;}"
            + "else if(c==='rate'){v.playbackRate=+a;try{if(window.__veloFx&&window.__veloFx.r){window.__veloFx.r=+a;window.__veloFx.ru=location.href;}}catch(e){}}"
            + "}catch(e){}};";

    /** CSS id of the style that hides the page player's own controls under Velo's (every frame). */
    static final String HIDE_PAGE_CONTROLS_ID = "__velo_fs_hide";

    /**
     * Shared by the top frame and sub-frames: {@code __vfHide(on)} hides the site player's own
     * controls under Velo's. Known player bars by class, plus (1.2.0/1.2.1) anything inside the fullscreen
     * box that is neither the video, one of its parents, a caption / subtitle layer (including custom .sub /
     * .srt / .vtt / .lyric or lower-half button-free cue boxes) nor Velo's own UI.
     */
    static final String HIDE_CORE_JS = "var __vfHide=function(on){var id='" + HIDE_PAGE_CONTROLS_ID + "',d=document,s=d.getElementById(id);"
            + "try{var old=d.querySelectorAll('[data-velo-fsr],[data-velo-fsa],[data-velo-fsv],[data-velo-sub]');"
            + "for(var i=0;i<old.length;i++){old[i].removeAttribute('data-velo-fsr');old[i].removeAttribute('data-velo-fsa');old[i].removeAttribute('data-velo-fsv');old[i].removeAttribute('data-velo-sub');}}catch(e){}"
            + "if(!on){if(s&&s.parentNode)s.parentNode.removeChild(s);return;}"
            + "try{var r=d.fullscreenElement||d.webkitFullscreenElement;"
            + "if(r&&r.tagName!=='VIDEO'&&r.tagName!=='IFRAME'){var vs=r.querySelectorAll('video'),v=null,ba=-1;"
            + "for(var j=0;j<vs.length;j++){var b=vs[j].getBoundingClientRect(),a=b.width*b.height*(vs[j].paused?1:4);if(a>ba){ba=a;v=vs[j];}}"
            + "if(v){v.setAttribute('data-velo-fsv','1');var vb=v.getBoundingClientRect(),p=v.parentElement;"
            + "while(p&&p!==r){p.setAttribute('data-velo-fsa','1');p=p.parentElement;}r.setAttribute('data-velo-fsr','1');"
            // 1.2.1 R4: keep custom lower-half subtitle overlays that have text and zero interactive buttons
            + "var boxes=r.querySelectorAll('[data-velo-fsr]>*:not([data-velo-fsa]):not([data-velo-fsv]),[data-velo-fsa]>*:not([data-velo-fsa]):not([data-velo-fsv])');"
            + "for(var m=0;m<boxes.length;m++){var el=boxes[m];if(el.querySelector&&el.querySelector('button,input,select,svg,[role=button],[role=slider]'))continue;"
            + "var tx=(el.textContent||'').trim();if(!tx||tx.length>260)continue;var eb=el.getBoundingClientRect();"
            + "if(vb.height>80&&eb.height>0&&eb.height<vb.height*0.42&&eb.top>=vb.top+vb.height*0.45)el.setAttribute('data-velo-sub','1');}}}}catch(e){}"
            + "if(s)return;s=d.createElement('style');s.id=id;"
            + "s.textContent='#player-control-overlay,.player-controls-top,.player-controls-bottom,ytm-custom-control,"
            + ".ytp-chrome-bottom,.ytp-chrome-top,.ytp-gradient-bottom,.ytp-gradient-top,.vjs-control-bar,.vjs-big-play-button,"
            + ".jw-controls,.plyr__controls,.plyr__control--overlaid,.art-bottom,.art-mask"
            + "{opacity:0!important;pointer-events:none!important}"
            // only the direct side branches of the video's parent chain: their whole subtree fades with
            // them, while captions and Velo's own read-out keep their children visible
            + "[data-velo-fsr]>*:not([data-velo-fsa]):not([data-velo-fsv]):not([data-velo-sub]):not([id^=\\'__velo\\']):not(track):not([class*=\\'caption\\']):not([class*=\\'subtitle\\']):not([class*=\\'text-track\\']):not([class*=\\'cue\\']):not([class*=\\'srt\\']):not([class*=\\'vtt\\']):not([class*=\\'lyric\\']):not([class*=\\'sub-\\']):not([class*=\\'-sub\\']),"
            + "[data-velo-fsa]>*:not([data-velo-fsa]):not([data-velo-fsv]):not([data-velo-sub]):not([id^=\\'__velo\\']):not(track):not([class*=\\'caption\\']):not([class*=\\'subtitle\\']):not([class*=\\'text-track\\']):not([class*=\\'cue\\']):not([class*=\\'srt\\']):not([class*=\\'vtt\\']):not([class*=\\'lyric\\']):not([class*=\\'sub-\\']):not([class*=\\'-sub\\'])"
            + "{opacity:0!important;pointer-events:none!important}';"
            + "(d.head||d.documentElement).appendChild(s);};";

    /**
     * Sub-frame side (runs inside the media content script of every frame): answers the top frame's
     * player commands for its own video, or passes them on to its own frames.
     */
    static final String FS_FRAME_JS = FS_CORE_JS + HIDE_CORE_JS
            + "window.addEventListener('message',function(e){var d=e.data;"
            + "if(!d||d.__veloFsCtl!==1||(e.source!==window.parent&&e.source!==window.top))return;"
            + "if(d.c==='hideCtl'){__vfHide(!!d.a);var hf=document.getElementsByTagName('iframe');"
            + "for(var k=0;k<hf.length;k++){try{hf[k].contentWindow.postMessage(d,'*');}catch(x){}}return;}"
            + "var r=document.fullscreenElement||document.webkitFullscreenElement,v=null;"
            + "if(!(r&&r.tagName==='IFRAME')){try{v=r?__vfPick(r):null;}catch(x){}"
            + "if(!v)v=findBestDomVideo();}"
            + "if(v){if(d.c!=='q')__vfDo(v,d.c,d.a);try{window.top.postMessage({__veloFsSt:1,s:__vfSt(v)},'*');}catch(x){}return;}"
            + "var fs=(r&&r.tagName==='IFRAME')?[r]:document.getElementsByTagName('iframe');"
            + "for(var i=0;i<fs.length;i++){try{fs[i].contentWindow.postMessage(d,'*');}catch(x){}}},false);";

    /** Top frame: defines {@code __veloFsQ()} (state, or '' while unknown) and {@code __veloFsDo(cmd,arg)}. */
    static final String FS_TOP_JS = "(function(){var W=window;if(W.__veloFsQ)return;" + FS_CORE_JS
            + "W.__vfR=[];"
            + "W.addEventListener('message',function(e){var d=e.data;if(!d||d.__veloFsSt!==1||typeof d.s!=='string')return;"
            + "var R=W.__vfR,now=Date.now(),f=false;for(var i=0;i<R.length;i++){if(R[i].w===e.source){R[i].s=d.s;R[i].at=now;f=true;}}"
            + "if(!f){R.push({w:e.source,s:d.s,at:now});if(R.length>8)R.shift();}},false);"
            + "function root(){return document.fullscreenElement||document.webkitFullscreenElement;}"
            + "function local(){var r=root();if(r){if(r.tagName==='VIDEO')return r;"
            + "if(r.tagName==='IFRAME'){try{var cd=r.contentDocument;if(cd){var x=__vfPick(cd);if(x)return x;}}catch(e){}return null;}"
            + "try{var y=__vfPick(r);if(y)return y;if(r.querySelector&&r.querySelector('iframe'))return null;}catch(e){}}"
            + "return W.__veloFsV?W.__veloFsV():null;}"
            + "function best(){var R=W.__vfR,now=Date.now(),b=null,bs=-1;for(var i=0;i<R.length;i++){var it=R[i];if(now-it.at>3000)continue;"
            + "var p=it.s.split(','),sc=(+p[3])*(+p[4])+1;if(p[5]==='0')sc*=4;if(+p[1]>0)sc*=2;if(sc>bs){bs=sc;b=it;}}return b;}"
            + "function post(m){var b=best();if(b&&m.c!=='q'){try{b.w.postMessage(m,'*');}catch(e){}return;}"
            + "var r=root(),fs=(r&&r.tagName==='IFRAME')?[r]:((r&&r.querySelectorAll)?r.querySelectorAll('iframe'):document.getElementsByTagName('iframe'));"
            + "if(!fs.length&&r)fs=document.getElementsByTagName('iframe');"
            + "for(var i=0;i<fs.length;i++){try{fs[i].contentWindow.postMessage(m,'*');}catch(e){}}}"
            + "W.__veloFsQ=function(){var v=local();if(v)return __vfSt(v);post({__veloFsCtl:1,c:'q'});var b=best();return b?b.s:'';};"
            + "W.__veloFsDo=function(c,a){var v=local();if(v){__vfDo(v,c,a);return __vfSt(v);}post({__veloFsCtl:1,c:c,a:a});return '';};"
            + "})();";


    /** Hides / shows the site player's own control bars while Velo's player is in charge (all frames). */
    static String pageControlsJs(boolean hide) {
        return "(function(){" + HIDE_CORE_JS + "__vfHide(" + (hide ? "true" : "false") + ");"
                + "var fs=document.getElementsByTagName('iframe');for(var i=0;i<fs.length;i++){"
                + "try{fs[i].contentWindow.postMessage({__veloFsCtl:1,c:'hideCtl',a:" + (hide ? 1 : 0) + "},'*');}catch(e){}}"
                + "})()";
    }

    /** Evaluates to the fullscreen video's state string ("" while unknown). */
    static final String Q_JS = PICK_VIDEO_JS + ";" + FS_TOP_JS + ";window.__veloFsQ()";

    static String commandJs(String cmd, double arg) {
        return PICK_VIDEO_JS + ";" + FS_TOP_JS + ";window.__veloFsDo('" + cmd + "',"
                + String.format(Locale.ROOT, "%.3f", arg) + ")";
    }

    /**
     * 1.2.1 F1: one-shot probe for YouTube storyboard sprite-sheet spec and "Most Replayed" heatmap
     * intensities (returns {@code "spec\ncsv"}, CSP-safe, zero innerHTML).
     */
    static final String META_JS = "(function(){try{"
            + "var sb='',hm='',mp=document.getElementById('movie_player'),pr=null;"
            + "if(mp&&typeof mp.getPlayerResponse==='function'){try{pr=mp.getPlayerResponse();}catch(e){}}"
            + "if(!pr)pr=window.ytInitialPlayerResponse||null;"
            + "if(pr&&pr.storyboards&&pr.storyboards.playerStoryboardSpecRenderer){"
            + "sb=String(pr.storyboards.playerStoryboardSpecRenderer.spec||'');}"
            + "function findHm(o,d){if(!o||d>8||hm)return;if(Array.isArray(o)){for(var i=0;i<o.length&&!hm;i++)findHm(o[i],d+1);return;}"
            + "if(typeof o!=='object')return;"
            + "if(o.markerType==='MARKER_TYPE_HEATMAP'&&Array.isArray(o.markers)&&o.markers.length>=6){"
            + "var a=[];for(var k=0;k<o.markers.length;k++){var v=+(o.markers[k]&&o.markers[k].intensityScoreNormalized||0);a.push(Math.round(Math.max(0,Math.min(1,v))*100));}"
            + "hm=a.join(',');return;}"
            + "var ks=Object.keys(o);for(var j=0;j<ks.length&&!hm;j++){var k2=ks[j];"
            + "if(k2==='frameworkUpdates'||k2==='entityBatchUpdate'||k2==='mutations'||k2==='payload'||k2==='macroMarkersListEntity'||k2==='markersList')findHm(o[k2],d+1);}}"
            + "findHm(window.ytInitialData,0);if(!hm&&pr)findHm(pr,0);"
            + "if(!hm){var hp=document.querySelector('.ytp-heat-map-path');if(hp){var pd=hp.getAttribute('d')||'';"
            + "var ms=pd.match(/-?\\d+(?:\\.\\d+)?,-?\\d+(?:\\.\\d+)?/g);if(ms&&ms.length>=8){var b=[];"
            + "for(var n=0;n<ms.length;n+=Math.max(1,Math.floor(ms.length/48))){var y=parseFloat(ms[n].split(',')[1]);if(isFinite(y))b.push(Math.round(Math.max(0,Math.min(100,100-y))));}"
            + "if(b.length>=6)hm=b.join(',');}}}"
            + "return sb+'\\n'+hm;}catch(e){return '';}})()";

    /**
     * 1.2.1 F1: lightweight detached mirror-video frame sampler for direct MP4/WebM HTML5 videos (same-origin
     * or CORS-clean). Never touches the playing video; skipped automatically on blob:/MSE or CORS errors.
     */
    static String directThumbJs(double targetSec) {
        return "(function(t){try{"
                + "var v=window.__veloFsV&&window.__veloFsV();if(!v)return 'NO';"
                + "var s=v.currentSrc||v.src||'';if(!/^https?:\\/\\//i.test(s)||/\\.m3u8(\\?|$)/i.test(s))return 'NO';"
                + "var W=window,tv=W.__veloThV,cv=W.__veloThC;"
                + "if(!tv||tv.__src!==s){if(tv){try{tv.removeAttribute('src');tv.load();}catch(e){}}"
                + "tv=document.createElement('video');tv.muted=true;tv.playsInline=true;tv.preload='metadata';tv.crossOrigin='anonymous';"
                + "tv.__src=s;tv.src=s;W.__veloThV=tv;"
                + "cv=document.createElement('canvas');W.__veloThC=cv;}"
                + "clearTimeout(W.__veloThIdle);W.__veloThIdle=setTimeout(function(){try{if(W.__veloThV){W.__veloThV.removeAttribute('src');W.__veloThV.load();W.__veloThV=null;}}catch(e){}},3500);"
                + "if(tv.readyState<1)return '';"
                + "if(Math.abs((tv.currentTime||0)-t)>0.6&&!tv.seeking){try{tv.currentTime=t;}catch(e){}return '';}"
                + "if(tv.seeking||tv.readyState<2||!tv.videoWidth)return '';"
                + "var vw=tv.videoWidth,vh=tv.videoHeight,cw=vw>=vh?160:96,ch=Math.max(54,Math.round(cw*vh/vw));"
                + "cv.width=cw;cv.height=ch;cv.getContext('2d').drawImage(tv,0,0,cw,ch);"
                + "return cv.toDataURL('image/jpeg',0.62);}catch(e){return 'NO';}})("
                + String.format(Locale.ROOT, "%.2f", targetSec) + ")";
    }

    private final Activity act;
    private final Host host;
    private final AudioManager audio;

    private View videoView;
    private boolean locked = false;

    // gesture state
    private int mode = MODE_NONE;
    private boolean candidate = false;
    private float downX;
    private float downY;
    private long downTime;
    private float startBrightness;
    private int startVolume;
    private int maxVolume = 1;
    private boolean volumeEdgeBuzzed = false;
    private double seekBaseSec = -1;
    private double durationSec = 0;
    private double pendingSeekSec = 0;
    private int pendingSteps = 0;
    private long lastTapUpTime = 0L;
    private float lastTapX;
    private float lastTapY;
    private int doubleTapSide = 0;
    private int doubleTapCount = 0;
    private int speedIndex = 0;
    private boolean userRotated = false;

    // Velo player (1.1.9)
    private boolean playerMode = false;    // the page's video answers: Velo's own controls are in charge
    private boolean pageControls = false;  // the user picked the site's own controls for this video
    private boolean pipMode = false;
    private boolean routeToDeck = false;
    private boolean deckShown = false;
    private boolean deckBeforeTap = false;
    private boolean seekDragging = false;
    private double curSec = 0;
    private double durSec = 0;
    private float rate = 1f;
    private int videoW = 0;
    private int videoH = 0;
    private boolean paused = true;
    private boolean ended = false;
    private boolean buffering = false;
    private boolean muted = false;
    private double bufferedSec = 0;
    private long holdStateUntil = 0L;
    private float holdPrevRate = 1f;
    private int fitMode = FIT_CONTAIN;
    private float pinchStartSpan = 0f;
    private float pinchBaseScale = 1f;
    private int stateMisses = 0;

    // overlay views
    private final LinearLayout hud;
    private final ImageView hudIcon;
    private final TextView hudText;
    private final ProgressBar hudBar;
    private final LinearLayout controls;
    // 1.3.0: "Tùy chỉnh các cử chỉ" panel (built on first open)
    private FrameLayout gesturePanel;
    private final TextView speedChip;
    private final View playerChip;
    private final LinearLayout unlockChip;

    private final FrameLayout deck;
    private final LinearLayout topBar;
    private final TextView titleText;
    private final LinearLayout centerRow;
    private final ImageView playBtn;
    private final LinearLayout bottomBar;
    private final TextView curText;
    private final TextView durText;
    private final SeekBarView seekBar;
    private final TextView speedBtn;
    private final ImageView fitBtn;
    private final LinearLayout dspBtn;
    private final ImageView dspBtnIcon;
    private final TextView dspBtnText;
    private final LinearLayout speedPanel;
    private final LinearLayout unmuteChip;
    private final LinearLayout seekHud;
    private final TextView seekHudMain;
    private final TextView seekHudSub;
    private final TextView seekHudDur;
    // 1.2.1 F1: thumbnail preview card above seekHud + storyboard cache
    private final FrameLayout seekThumbCard;
    private final ImageView seekThumbView;
    private Storyboard storyboard;
    private String metaProbedUrl = "";
    private boolean directThumbUnsupported = false;
    private long lastDirectThumbReqMs = 0L;
    private int seekPreviewSeq = 0;
    private final java.util.Map<String, Bitmap> storyboardSheets = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> e) {
                    return size() > 5;
                }
            });
    private final java.util.Set<String> loadingSheets = java.util.Collections.synchronizedSet(
            new java.util.HashSet<String>());
    private final TextView tapLabelLeft;
    private final TextView tapLabelRight;
    private final TextView holdChip;
    private final ProgressBar spinner;

    private final Runnable hideControls = new Runnable() {
        @Override
        public void run() {
            fade(controls, false);
            fade(unlockChip, false);
        }
    };
    private final Runnable hideHud = new Runnable() {
        @Override
        public void run() {
            fade(hud, false);
            fade(seekHud, false);
            fade(seekThumbCard, false);
            if (column != null) {
                column.hide();
            }
            if (buffering && playerMode && !deckShown && !pipMode && !seekDragging && mode != MODE_SEEK) {
                spinner.setVisibility(VISIBLE); // still loading once the read-out is gone
            }
        }
    };
    private final Runnable autoHideDeck = new Runnable() {
        @Override
        public void run() {
            if (!paused && !ended && !seekDragging && mode != MODE_SEEK && speedPanel.getVisibility() != VISIBLE) {
                showDeck(false);
            }
        }
    };
    private final Runnable hideTapLabels = new Runnable() {
        @Override
        public void run() {
            fade(tapLabelLeft, false);
            fade(tapLabelRight, false);
        }
    };
    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            if (mode != MODE_NONE || !candidate || !playerMode || paused || ended || locked
                    || !VideoGestures.hold(act)) {
                return;
            }
            mode = MODE_HOLD;
            holdPrevRate = rate > 0 ? rate : 1f;
            float fast = holdPrevRate >= 2f ? holdPrevRate : 2f;
            command("rate", fast);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            holdChip.setText(formatSpeed(fast) + "  ▸▸");
            fade(holdChip, true);
            showDeck(false);
        }
    };
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (videoView == null || getWindowVisibility() != VISIBLE) {
                return;
            }
            queryState(); // nothing while the screen is off / the app is in the background
            postDelayed(this, deckShown || seekDragging ? 400L : ((paused || ended) && SystemClock.uptimeMillis() >= holdStateUntil ? 2500L : 1000L));
        }
    };

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        removeCallbacks(poll);
        if (visibility == VISIBLE && videoView != null) {
            postDelayed(poll, 120L);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(poll);
        super.onDetachedFromWindow();
    }

    // ------------------------------------------------------------------ action light (1.1.3)

    private static final int BRIGHTNESS_LIGHT = 0xFFFFE2B0;
    private static final int VOLUME_LIGHT = 0xFF4DA3FF;
    private static final int SEEK_LIGHT = 0xFFFFB547;
    private static final int LOCK_LIGHT = 0xFF5CE1E6;
    private VeloActionLight.LevelColumn column;
    private VeloActionLight.Shockwave waves;

    /** Soft light column on the edge being dragged: warm white for brightness, electric blue for volume. */
    private void edgeColumn(int side, float level, int color) {
        if (!VeloActionLight.enabled(act)) {
            return;
        }
        if (column == null) {
            column = VeloActionLight.attach(this, new VeloActionLight.LevelColumn(act));
        }
        VeloActionLight.fit(this, column);
        column.show(side, level, color);
    }

    private VeloActionLight.Shockwave waves() {
        if (!VeloActionLight.enabled(act) || getWidth() == 0) {
            return null;
        }
        if (waves == null) {
            waves = VeloActionLight.attach(this, new VeloActionLight.Shockwave(act));
        }
        VeloActionLight.fit(this, waves);
        return waves;
    }

    /** Seek: half-moon ripples open from the middle of the left (rewind) or right (forward) edge. */
    private void seekRipple(int dir) {
        VeloActionLight.Shockwave w = waves();
        if (w == null || dir == 0) {
            return;
        }
        float x = dir > 0 ? getWidth() : 0f;
        float y = getHeight() / 2f;
        float r = getWidth() / 3f;
        w.fire(x, y, SEEK_LIGHT, r, 0L, false);
        w.fire(x, y, SEEK_LIGHT, r * 0.7f, 110L, false);
    }

    FullscreenVideoLayer(Activity act, Host host) {
        super(act);
        this.act = act;
        this.host = host;
        this.audio = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        setBackgroundColor(Color.BLACK);

        // ---------------------------------------------------------- Velo player deck
        deck = new FrameLayout(act);
        deck.setVisibility(GONE);
        View topScrim = new View(act);
        topScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xA6000000, 0x00000000}));
        deck.addView(topScrim, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120), Gravity.TOP));
        View bottomScrim = new View(act);
        bottomScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0xBF000000}));
        deck.addView(bottomScrim, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150), Gravity.BOTTOM));

        topBar = new LinearLayout(act);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(6), dp(6), dp(6), dp(6));
        topBar.addView(iconBtn(VeloIcons.BACK, "Thoát toàn màn hình", 44, 22, new OnClickListener() {
            @Override
            public void onClick(View v) {
                host.exitFullscreen();
            }
        }));
        titleText = new TextView(act);
        titleText.setTextColor(Color.WHITE);
        titleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        titleText.setTypeface(VeloTheme.medium());
        titleText.setSingleLine(true);
        titleText.setEllipsize(TextUtils.TruncateAt.END);
        titleText.setPadding(dp(6), 0, dp(8), 0);
        topBar.addView(titleText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(iconBtn(VeloIcons.EXTERNAL, "Dùng điều khiển của trang", 44, 20, new OnClickListener() {
            @Override
            public void onClick(View v) {
                usePageControls(true);
            }
        }));
        topBar.addView(iconBtn(VideoGestures.ICON, VideoGestures.TITLE, 44, 22, new OnClickListener() {
            @Override
            public void onClick(View v) {
                showGesturePanel();
            }
        }));
        topBar.addView(iconBtn(VeloIcons.DOWNLOAD, "Tải video", 44, 22, new OnClickListener() {
            @Override
            public void onClick(View v) {
                bumpDeck();
                host.downloadVideo();
            }
        }));
        topBar.addView(iconBtn(VeloIcons.PIP, "Xem nổi (PiP)", 44, 22, new OnClickListener() {
            @Override
            public void onClick(View v) {
                host.enterPip();
            }
        }));
        deck.addView(topBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        centerRow = new LinearLayout(act);
        centerRow.setGravity(Gravity.CENTER);
        centerRow.addView(skipBtn(-1));
        playBtn = new ImageView(act);
        playBtn.setScaleType(ImageView.ScaleType.CENTER);
        playBtn.setBackground(VeloTheme.rounded(act, 0x59000000, 38f, 0, 0));
        playBtn.setContentDescription("Phát / Tạm dừng");
        playBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(76), dp(76));
        pp.leftMargin = dp(36);
        pp.rightMargin = dp(36);
        centerRow.addView(playBtn, pp);
        centerRow.addView(skipBtn(1));
        deck.addView(centerRow, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        bottomBar = new LinearLayout(act);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(14), 0, dp(14), dp(6));
        LinearLayout timeRow = new LinearLayout(act);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        curText = timeText();
        timeRow.addView(curText);
        seekBar = new SeekBarView(act);
        seekBar.listener = new SeekBarView.Listener() {
            @Override
            public void onSeekStart() {
                seekDragging = true;
                removeCallbacks(autoHideDeck);
                centerRow.setVisibility(INVISIBLE);
            }

            @Override
            public void onSeekMove(float f) {
                if (durSec <= 0) {
                    return;
                }
                double target = clampTarget(f * durSec, durSec);
                curText.setText(formatTime(target));
                showSeekHud(target, target - curSec, durSec);
            }

            @Override
            public void onSeekEnd(float f, boolean commit) {
                seekDragging = false;
                centerRow.setVisibility(VISIBLE);
                if (commit && durSec > 0) {
                    double target = clampTarget(f * durSec, durSec);
                    seekRipple(target >= curSec ? 1 : -1);
                    seekTo(target);
                }
                removeCallbacks(hideHud);
                postDelayed(hideHud, 450L);
                bumpDeck();
            }
        };
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        sp.leftMargin = dp(6);
        sp.rightMargin = dp(6);
        timeRow.addView(seekBar, sp);
        durText = timeText();
        timeRow.addView(durText);
        bottomBar.addView(timeRow);
        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        btnRow.addView(iconBtn(VeloIcons.LOCK, "Khóa màn hình", 44, 21, new OnClickListener() {
            @Override
            public void onClick(View v) {
                setLocked(true);
            }
        }));
        speedBtn = new TextView(act);
        speedBtn.setTextColor(Color.WHITE);
        speedBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        speedBtn.setTypeface(VeloTheme.medium());
        speedBtn.setFontFeatureSettings("tnum");
        speedBtn.setGravity(Gravity.CENTER);
        speedBtn.setMinWidth(dp(52));
        speedBtn.setPadding(dp(8), 0, dp(8), 0);
        speedBtn.setText("1x");
        speedBtn.setContentDescription("Tốc độ phát");
        speedBtn.setBackground(VeloTheme.ripple(act, Color.TRANSPARENT, 20f, true));
        speedBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSpeedPanel();
            }
        });
        btnRow.addView(speedBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        fitBtn = iconBtn(VeloIcons.ASPECT, "Kích thước khung hình", 44, 21, new OnClickListener() {
            @Override
            public void onClick(View v) {
                setFitMode(nextFitMode(fitMode), true);
                bumpDeck();
            }
        });
        btnRow.addView(fitBtn);
        dspBtn = new LinearLayout(act);
        dspBtn.setOrientation(LinearLayout.HORIZONTAL);
        dspBtn.setGravity(Gravity.CENTER_VERTICAL);
        dspBtn.setPadding(dp(10), dp(6), dp(11), dp(6));
        dspBtn.setContentDescription("Chỉnh âm XDPER DSP");
        dspBtnIcon = new ImageView(act);
        dspBtn.addView(dspBtnIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        dspBtnText = new TextView(act);
        dspBtnText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        dspBtnText.setTypeface(VeloTheme.medium());
        dspBtnText.setSingleLine(true);
        dspBtnText.setPadding(dp(5), 0, 0, 0);
        dspBtn.addView(dspBtnText);
        refreshDspBadge();
        dspBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                removeCallbacks(hideControls);
                VeloAudioDspSheet.show(act, act instanceof VeloIncognitoActivity, new Runnable() {
                    @Override
                    public void run() {
                        refreshDspBadge();
                        bumpDeck();
                    }
                });
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        dlp.leftMargin = dp(4);
        btnRow.addView(dspBtn, dlp);
        btnRow.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        btnRow.addView(iconBtn(VeloIcons.ROTATE, "Xoay màn hình", 44, 21, new OnClickListener() {
            @Override
            public void onClick(View v) {
                rotate();
            }
        }));
        bottomBar.addView(btnRow);
        deck.addView(bottomBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        speedPanel = new LinearLayout(act);
        speedPanel.setGravity(Gravity.CENTER_VERTICAL);
        speedPanel.setPadding(dp(4), dp(4), dp(4), dp(4));
        speedPanel.setBackground(VeloTheme.rounded(act, 0xE6141517, 22f, 1, 0x30FFFFFF));
        for (final float s : PANEL_SPEEDS) {
            TextView c = new TextView(act);
            c.setTag(s);
            c.setText(formatSpeed(s));
            c.setGravity(Gravity.CENTER);
            c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            c.setTypeface(VeloTheme.medium());
            c.setFontFeatureSettings("tnum");
            // 1.2.0: 8 x 40dp fits a 360dp portrait screen (48dp cut 0.25x and 2x off)
            c.setMinWidth(dp(40));
            c.setPadding(dp(4), 0, dp(4), 0);
            c.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    setSpeed(s);
                    speedPanel.setVisibility(GONE);
                    bumpDeck();
                }
            });
            speedPanel.addView(c, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        }
        speedPanel.setVisibility(GONE);
        LayoutParams spl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        spl.bottomMargin = dp(100);
        deck.addView(speedPanel, spl);
        // muted autoplay videos (feeds): the page's own tap-to-unmute is under our controls
        unmuteChip = new LinearLayout(act);
        unmuteChip.setGravity(Gravity.CENTER_VERTICAL);
        unmuteChip.setPadding(dp(12), dp(7), dp(14), dp(7));
        unmuteChip.setBackground(VeloTheme.rounded(act, 0xD8141517, 18f, 1, 0x30FFFFFF));
        ImageView mi = new ImageView(act);
        mi.setImageDrawable(VeloIcons.stroke(act, VeloIcons.VOLUME, 18, Color.WHITE));
        unmuteChip.addView(mi, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView mt = new TextView(act);
        mt.setText("Bật tiếng");
        mt.setTextColor(Color.WHITE);
        mt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        mt.setTypeface(VeloTheme.medium());
        mt.setPadding(dp(8), 0, 0, 0);
        unmuteChip.addView(mt);
        unmuteChip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                command("unmute", 0);
                muted = false;
                holdStateUntil = SystemClock.uptimeMillis() + 700L;
                unmuteChip.setVisibility(GONE);
                bumpDeck();
            }
        });
        unmuteChip.setVisibility(GONE);
        LayoutParams ucl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        ucl.topMargin = dp(60);
        ucl.rightMargin = dp(14);
        deck.addView(unmuteChip, ucl);
        addView(deck, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        spinner = new ProgressBar(act);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        spinner.setVisibility(GONE);
        addView(spinner, new LayoutParams(dp(52), dp(52), Gravity.CENTER));

        // 1.2.0: seek read-out = one slim Velo capsule "+30 giây  05:23 / 20:10" (fixed-width digits)
        seekHud = new LinearLayout(act);
        seekHud.setOrientation(LinearLayout.HORIZONTAL);
        seekHud.setGravity(Gravity.CENTER_VERTICAL);
        seekHud.setPadding(dp(14), dp(7), dp(14), dp(7));
        seekHud.setBackground(VeloTheme.rounded(act, SEEK_PILL_BG, 999f, 1, SEEK_PILL_STROKE));
        seekHudSub = pillText(13f, VeloTheme.DARK_ACCENT, true);
        seekHud.addView(seekHudSub);
        seekHudMain = pillText(15f, Color.WHITE, true);
        LinearLayout.LayoutParams smp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        smp.leftMargin = dp(8);
        seekHud.addView(seekHudMain, smp);
        seekHudDur = pillText(13f, 0x99FFFFFF, false);
        seekHud.addView(seekHudDur);
        seekHud.setVisibility(GONE);
        addView(seekHud, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        // 1.2.1 F1: seek preview thumbnail frame floating right above the slim "+30 giây 05:23 / 20:10" capsule
        seekThumbCard = new FrameLayout(act);
        seekThumbCard.setPadding(dp(2), dp(2), dp(2), dp(2));
        seekThumbCard.setBackground(VeloTheme.rounded(act, SEEK_PILL_BG, 10f, 1, SEEK_PILL_STROKE));
        seekThumbView = new ImageView(act);
        seekThumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        seekThumbView.setClipToOutline(true);
        seekThumbCard.addView(seekThumbView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        seekThumbCard.setVisibility(GONE);
        LayoutParams stp = new LayoutParams(dp(152), dp(86), Gravity.CENTER);
        stp.bottomMargin = dp(76); // sits cleanly above seekHud at Gravity.CENTER
        addView(seekThumbCard, stp);

        tapLabelLeft = tapLabel();
        LayoutParams tll = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        tll.leftMargin = dp(56);
        addView(tapLabelLeft, tll);
        tapLabelRight = tapLabel();
        LayoutParams tlr = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        tlr.rightMargin = dp(56);
        addView(tapLabelRight, tlr);

        holdChip = new TextView(act);
        holdChip.setTextColor(Color.WHITE);
        holdChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        holdChip.setTypeface(VeloTheme.medium());
        holdChip.setFontFeatureSettings("tnum");
        holdChip.setIncludeFontPadding(false);
        holdChip.setPadding(dp(14), dp(7), dp(14), dp(7));
        holdChip.setBackground(VeloTheme.rounded(act, SEEK_PILL_BG, 999f, 1, SEEK_PILL_STROKE));
        holdChip.setVisibility(GONE);
        LayoutParams hcl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hcl.topMargin = dp(28);
        addView(holdChip, hcl);

        // ---------------------------------------------------------- shared HUD (brightness / volume / notes)
        hud = new LinearLayout(act);
        hud.setOrientation(LinearLayout.VERTICAL);
        hud.setGravity(Gravity.CENTER_HORIZONTAL);
        int hp = dp(16);
        hud.setPadding(hp, dp(12), hp, dp(12));
        hud.setBackground(VeloTheme.rounded(act, SEEK_PILL_BG, 20f, 1, SEEK_PILL_STROKE));
        LinearLayout hudRow = new LinearLayout(act);
        hudRow.setGravity(Gravity.CENTER_VERTICAL);
        hudIcon = new ImageView(act);
        hudRow.addView(hudIcon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        hudText = new TextView(act);
        hudText.setTextColor(Color.WHITE);
        hudText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        hudText.setTypeface(VeloTheme.medium());
        hudText.setFontFeatureSettings("tnum");
        hudText.setIncludeFontPadding(false);
        hudText.setPadding(dp(10), 0, 0, 0);
        hudRow.addView(hudText);
        hud.addView(hudRow);
        hudBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        hudBar.setMax(1000);
        hudBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        hudBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55FFFFFF));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(128), dp(3));
        bp.topMargin = dp(9);
        hud.addView(hudBar, bp);
        hud.setVisibility(GONE);
        addView(hud, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        // ---------------------------------------------------------- quick controls over the site's own player
        controls = new LinearLayout(act);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_HORIZONTAL);
        controls.setPadding(dp(6), dp(6), dp(6), dp(6));
        controls.setBackground(VeloTheme.rounded(act, 0xB0141517, 22f, 1, 0x24FFFFFF));
        playerChip = chip(VeloIcons.VIDEO, "Trình phát Velo", new OnClickListener() {
            @Override
            public void onClick(View v) {
                usePageControls(false);
            }
        });
        playerChip.setVisibility(GONE);
        controls.addView(playerChip);
        controls.addView(chip(VeloIcons.LOCK, "Khóa màn hình", new OnClickListener() {
            @Override
            public void onClick(View v) {
                setLocked(true);
            }
        }));
        controls.addView(chip(VeloIcons.ROTATE, "Xoay màn hình", new OnClickListener() {
            @Override
            public void onClick(View v) {
                rotate();
            }
        }));
        controls.addView(chip(VideoGestures.ICON, VideoGestures.TITLE, new OnClickListener() {
            @Override
            public void onClick(View v) {
                showGesturePanel();
            }
        }));
        speedChip = new TextView(act);
        speedChip.setTextColor(Color.WHITE);
        speedChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        speedChip.setTypeface(VeloTheme.medium());
        speedChip.setGravity(Gravity.CENTER);
        speedChip.setMinWidth(dp(48));
        speedChip.setPadding(dp(10), 0, dp(10), 0);
        speedChip.setText("1x");
        speedChip.setContentDescription("Tốc độ phát");
        speedChip.setBackground(VeloTheme.ripple(act, Color.TRANSPARENT, 18f, true));
        speedChip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleSpeed();
            }
        });
        controls.addView(speedChip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        controls.setVisibility(GONE);
        // left edge, vertically centred: away from the site's own top / bottom player controls
        LayoutParams clp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        clp.leftMargin = dp(28);
        addView(controls, clp);

        unlockChip = new LinearLayout(act);
        unlockChip.setGravity(Gravity.CENTER_VERTICAL);
        unlockChip.setPadding(dp(14), dp(8), dp(16), dp(8));
        unlockChip.setBackground(VeloTheme.rounded(act, 0xD8141517, 22f, 1, 0x30FFFFFF));
        ImageView ui = new ImageView(act);
        ui.setImageDrawable(VeloIcons.stroke(act, VeloIcons.UNLOCK, 18, Color.WHITE));
        unlockChip.addView(ui, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView ut = new TextView(act);
        ut.setText("Chạm để mở khóa");
        ut.setTextColor(Color.WHITE);
        ut.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        ut.setPadding(dp(8), 0, 0, 0);
        unlockChip.addView(ut);
        unlockChip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                setLocked(false);
            }
        });
        unlockChip.setVisibility(GONE);
        LayoutParams ulp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ulp.topMargin = dp(24);
        addView(unlockChip, ulp);
        refreshPlayButton();
        refreshTimes();
    }

    // ------------------------------------------------------------------ show / hide

    /** Puts the page's fullscreen view under the gesture overlays. */
    void showVideo(View view) {
        clearVideo();
        videoView = view;
        addView(view, 0, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        locked = false;
        userRotated = false;
        speedIndex = 0;
        speedChip.setText("1x");
        resetPlayerState();
        setVisibility(VISIBLE);
        if (act instanceof VeloBrowserActivity) {
            ((VeloBrowserActivity) act).syncKeepScreenOn();
        }
        act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        // the video's real shape is known once metadata loaded: check a few times
        matchOrientationToVideo(150L);
        matchOrientationToVideo(700L);
        matchOrientationToVideo(1800L);
        removeCallbacks(poll);
        postDelayed(poll, 120L);
    }

    /** Removes the page's view and restores brightness; overlays stay for the next time. */
    void clearVideo() {
        if (videoView != null) {
            videoView.setScaleX(1f);
            videoView.setScaleY(1f);
            videoView.setTranslationX(0f);
            videoView.setTranslationY(0f);
            videoView.setLayoutParams(new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            removeView(videoView);
            videoView = null;
        }
        if (mode == MODE_HOLD) {
            command("rate", holdPrevRate);
        }
        if (playerMode) {
            setPageControlsHidden(false);
        }
        locked = false;
        mode = MODE_NONE;
        removeCallbacks(hideControls);
        removeCallbacks(hideHud);
        removeCallbacks(poll);
        removeCallbacks(autoHideDeck);
        removeCallbacks(longPress);
        removeCallbacks(hideTapLabels);
        hideGesturePanel();
        controls.setVisibility(GONE);
        unlockChip.setVisibility(GONE);
        hud.setVisibility(GONE);
        resetPlayerState();
        if (act instanceof VeloBrowserActivity) {
            ((VeloBrowserActivity) act).syncKeepScreenOn();
        }
        if (column != null) {
            column.hide();
        }
        WindowManager.LayoutParams lp = act.getWindow().getAttributes();
        if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            act.getWindow().setAttributes(lp);
        }
    }

    private void resetPlayerState() {
        playerMode = false;
        pageControls = false;
        routeToDeck = false;
        seekDragging = false;
        curSec = 0;
        durSec = 0;
        rate = 1f;
        videoW = 0;
        videoH = 0;
        paused = true;
        ended = false;
        buffering = false;
        muted = false;
        unmuteChip.setVisibility(GONE);
        bufferedSec = 0;
        holdStateUntil = 0L;
        fitMode = FIT_CONTAIN;
        stateMisses = 0;
        deckShown = false;
        deck.animate().cancel();
        deck.setVisibility(GONE);
        speedPanel.setVisibility(GONE);
        seekHud.setVisibility(GONE);
        seekThumbCard.setVisibility(GONE);
        seekThumbView.setImageDrawable(null);
        storyboard = null;
        metaProbedUrl = "";
        directThumbUnsupported = false;
        seekPreviewSeq++;
        storyboardSheets.clear();
        loadingSheets.clear();
        seekBar.setHeatmap(null);
        holdChip.setVisibility(GONE);
        tapLabelLeft.setVisibility(GONE);
        tapLabelRight.setVisibility(GONE);
        spinner.setVisibility(GONE);
        centerRow.setVisibility(VISIBLE);
        playerChip.setVisibility(GONE);
        speedBtn.setText("1x");
        refreshPlayButton();
        refreshTimes();
    }

    // ------------------------------------------------------------------ 1.2.0 PiP keeps playing

    /** Playing when the user left for the home screen: PiP must keep it playing. */
    private boolean playingAtLeave;
    /** Until this time a pause in PiP is undone (sites pause on fullscreen exit / visibility). */
    private long keepPlayingUntil;

    /** Called as the activity is left (onPause / onUserLeaveHint) while this player is up. */
    void noteLeaving() {
        if (videoView == null || pipMode) {
            return;
        }
        rememberPipLayout();
        pipPending = pipLayoutW > 0;
        // the poll may be a second old: the last command wins over a stale "paused"
        boolean playing = SystemClock.uptimeMillis() < holdStateUntil ? !paused : !(paused || ended);
        playingAtLeave = playing;
        keepPlayingUntil = SystemClock.uptimeMillis() + 4000L;
    }

    /** Was playing, or was playing as the user left: the video must keep playing in PiP. */
    boolean wasPlayingForPip() {
        return videoView != null && (playingAtLeave || isPlayingNow());
    }

    /** 1.2.1 Bug 3: whether a queued post-fullscreen-exit play retry is still allowed to fire. */
    static boolean shouldRunExitKeepPlaying(boolean inPip, boolean activityResumed,
                                            boolean activityStopped, boolean userPausedInPip) {
        return (inPip || activityResumed) && !activityStopped && !userPausedInPip;
    }

    private static final java.util.Map<WebView, java.util.List<Runnable>> EXIT_PLAY_TASKS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<WebView, java.util.List<Runnable>>());

    /** 1.2.1 Bug 3: cancels pending keepPlayingAfterExit retries when the user pauses or dismisses PiP. */
    static void cancelKeepPlayingAfterExit(WebView wv) {
        if (wv == null) {
            return;
        }
        java.util.List<Runnable> list = EXIT_PLAY_TASKS.remove(wv);
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                wv.removeCallbacks(list.get(i));
            }
        }
    }

    /** After the site left fullscreen on the way to PiP: play the video wherever it lives, unless cancelled. */
    static void keepPlayingAfterExit(final WebView wv) {
        if (wv == null) {
            return;
        }
        cancelKeepPlayingAfterExit(wv);
        final String js = commandJs("play", 0);
        long[] at = {0L, 300L, 900L, 1800L, 3000L};
        final java.util.List<Runnable> tasks = new java.util.ArrayList<Runnable>(at.length);
        EXIT_PLAY_TASKS.put(wv, tasks);
        for (long d : at) {
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    if (!wv.isAttachedToWindow()) {
                        return;
                    }
                    Context ctx = wv.getContext();
                    boolean inPip = Build.VERSION.SDK_INT >= 24 && ctx instanceof Activity
                            && ((Activity) ctx).isInPictureInPictureMode();
                    boolean resumed = !(ctx instanceof VeloBrowserActivity)
                            || ((VeloBrowserActivity) ctx).isActivityResumed();
                    boolean stopped = ctx instanceof VeloBrowserActivity
                            && ((VeloBrowserActivity) ctx).isActivityStopped();
                    VeloVideoBridge.TabMediaState st = VeloVideoBridge.stateFor(wv);
                    boolean userPaused = st != null && st.userPausedInPip;
                    if (shouldRunExitKeepPlaying(inPip, resumed, stopped, userPaused)) {
                        wv.evaluateJavascript(js, null);
                    }
                }
            };
            tasks.add(r);
            wv.postDelayed(r, d);
        }
    }

    boolean isPlayingNow() {
        return !(paused || ended);
    }

    /** True while fullscreen video should hold FLAG_KEEP_SCREEN_ON (releases timeout once paused or ended). */
    boolean shouldHoldScreenOn() {
        return videoView != null && (!playerMode || isPlayingNow() || SystemClock.uptimeMillis() < holdStateUntil && !paused);
    }

    private final Runnable pipKeepPlaying = new Runnable() {
        @Override
        public void run() {
            if (videoView == null || !pipMode || !playingAtLeave
                    || SystemClock.uptimeMillis() > keepPlayingUntil) {
                return;
            }
            command("play", 0);
            queryState();
            postDelayed(this, 450L);
        }
    };

    /** A PiP window button. Returns false when this player has no video (the page handles it). */
    boolean pipAction(String action) {
        if (videoView == null || action == null) {
            return false;
        }
        if (VeloVideoBridge.ACTION_PIP_PLAY_PAUSE.equals(action)) {
            boolean willPlay = paused || ended;
            playingAtLeave = false; // the user decides from here on
            removeCallbacks(pipKeepPlaying);
            cancelKeepPlayingAfterExit(host.activeWebView());
            command(willPlay ? "play" : "pause", 0);
            paused = !willPlay;
            ended = false;
            holdStateUntil = SystemClock.uptimeMillis() + 700L;
            return true;
        }
        if (VeloVideoBridge.ACTION_PIP_REWIND.equals(action)) {
            command("by", -10);
            return true;
        }
        if (VeloVideoBridge.ACTION_PIP_FORWARD.equals(action)) {
            command("by", 10);
            return true;
        }
        return false;
    }

    /** The activity entered / left picture-in-picture: no controls in the small window. */
    void setPipMode(boolean on) {
        if (on && !pipMode && pipLayoutW <= 0) {
            // no onPause / leave hint first (PiP button): this view still has its fullscreen size,
            // unless the window already shrank, then take the screen in landscape / portrait
            if (getWidth() >= dp(320)) {
                rememberPipLayout();
            } else {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                int a = Math.max(dm.widthPixels, dm.heightPixels);
                int b = Math.min(dm.widthPixels, dm.heightPixels);
                boolean land = videoW <= 0 || videoW >= videoH;
                pipLayoutW = land ? a : b;
                pipLayoutH = land ? b : a;
            }
        }
        pipMode = on;
        pipPending = false;
        if (!on) {
            pipLayoutW = 0;
            pipLayoutH = 0;
        }
        removeCallbacks(pipKeepPlaying);
        if (on && playingAtLeave) {
            keepPlayingUntil = SystemClock.uptimeMillis() + 4000L;
            post(pipKeepPlaying);
        } else if (!on) {
            playingAtLeave = false;
        }
        if (on) {
            removeCallbacks(longPress);
            if (mode == MODE_HOLD) {
                command("rate", holdPrevRate);
                mode = MODE_NONE;
            }
            deckShown = false;
            deck.setVisibility(GONE);
            controls.setVisibility(GONE);
            hud.setVisibility(GONE);
            seekHud.setVisibility(GONE);
            seekThumbCard.setVisibility(GONE);
            holdChip.setVisibility(GONE);
            spinner.setVisibility(GONE);
            if (videoView != null) {
                applyFit(); // full-size page, scaled into the window
                setPageControlsHidden(true); // 1.2.0: a clean picture in the small window
            }
        } else {
            applyFit();
            if (videoView != null) {
                setPageControlsHidden(playerMode && !pageControls);
            }
        }
    }

    private void matchOrientationToVideo(long delayMs) {
        postDelayed(new Runnable() {
            @Override
            public void run() {
                final WebView wv = host.activeWebView();
                if (wv == null || videoView == null || userRotated) {
                    return;
                }
                wv.evaluateJavascript(Q_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        double[] info = parseInfo(value);
                        if (info == null || videoView == null || userRotated || info[3] <= 0 || info[4] <= 0) {
                            return;
                        }
                        int want = VideoFitMath.orientationForVideoSize((int) info[3], (int) info[4], false,
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                        int req = want == VideoFitMath.ORIENTATION_PORTRAIT
                                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
                        if (act.getRequestedOrientation() != req) {
                            act.setRequestedOrientation(req);
                        }
                    }
                });
            }
        }, delayMs);
    }

    // ------------------------------------------------------------------ video state (Velo player)

    private void queryState() {
        WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        wv.evaluateJavascript(Q_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                onState(parseState(value));
            }
        });
    }

    private void onState(double[] s) {
        if (videoView == null) {
            return;
        }
        if (s == null) {
            stateMisses++;
            return;
        }
        stateMisses = 0;
        boolean fresh = SystemClock.uptimeMillis() > holdStateUntil;
        if (fresh && !seekDragging && mode != MODE_SEEK) {
            curSec = s[0];
        }
        durSec = s[1];
        if (mode != MODE_HOLD && fresh) {
            rate = (float) s[2];
        }
        int w = (int) s[3];
        int h = (int) s[4];
        boolean dims = w > 0 && h > 0 && (w != videoW || h != videoH);
        videoW = w;
        videoH = h;
        boolean wasPaused = paused || ended;
        if (fresh) {
            paused = s[5] > 0;
            ended = s[6] > 0;
        }
        buffering = s[7] > 0;
        bufferedSec = s[8];
        if (fresh) {
            muted = s[9] > 0;
        }
        if (!playerMode && !pageControls && !locked && !pipMode) {
            enterPlayerMode();
        }
        if (dims) {
            applyFit();
            VeloVideoBridge.noteFullscreenVideoSize(act, host.activeWebView(), w, h);
        }
        if (!playerMode) {
            return;
        }
        probeSeekMetaIfNeeded();
        refreshTimes();
        refreshPlayButton();
        speedBtn.setText(formatSpeed(mode == MODE_HOLD ? holdPrevRate : rate));
        spinner.setVisibility(buffering && !deckShown && !pipMode && !readOutShown() ? VISIBLE : GONE);
        unmuteChip.setVisibility(muted ? VISIBLE : GONE);
        boolean nowPaused = paused || ended;
        if (nowPaused != wasPaused && act instanceof VeloBrowserActivity) {
            ((VeloBrowserActivity) act).syncKeepScreenOn();
        }
        if (nowPaused && !wasPaused && !locked && !pipMode) {
            showDeck(true); // stopped (by the page, a call, the end): controls stay up
        } else if (!nowPaused && wasPaused && deckShown) {
            bumpDeck();
        }
    }

    private void enterPlayerMode() {
        playerMode = true;
        if (act instanceof VeloBrowserActivity) {
            ((VeloBrowserActivity) act).syncKeepScreenOn();
        }
        setPageControlsHidden(true);
        controls.setVisibility(GONE);
        removeCallbacks(hideControls);
        refreshTitle();
        probeSeekMetaIfNeeded();
        showDeck(true);
    }

    /** {@code on}: hand taps back to the site's own player; off: Velo's player again. */
    private void usePageControls(boolean on) {
        pageControls = on;
        playerMode = !on && videoW >= 0 && stateMisses < 3;
        setPageControlsHidden(playerMode);
        if (on) {
            removeCallbacks(longPress);
            showDeck(false);
            spinner.setVisibility(GONE);
            playerChip.setVisibility(VISIBLE);
            showHud(VeloIcons.EXTERNAL, "Điều khiển của trang", -1f);
            removeCallbacks(hideHud);
            postDelayed(hideHud, 900L);
        } else {
            controls.setVisibility(GONE);
            playerChip.setVisibility(GONE);
            if (playerMode) {
                refreshTitle();
                showDeck(true);
            }
        }
    }

    private void setPageControlsHidden(boolean hide) {
        WebView wv = host.activeWebView();
        if (wv != null) {
            wv.evaluateJavascript(pageControlsJs(hide), null);
        }
    }

    private void command(String cmd, double arg) {
        WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        wv.evaluateJavascript(commandJs(cmd, arg), null);
    }

    private void togglePlay() {
        boolean willPlay = paused || ended;
        if (!willPlay) {
            cancelKeepPlayingAfterExit(host.activeWebView());
        }
        command(willPlay ? "play" : "pause", 0);
        if (ended) {
            curSec = 0;
        }
        paused = !willPlay;
        ended = false;
        holdStateUntil = SystemClock.uptimeMillis() + 700L;
        refreshPlayButton();
        if (act instanceof VeloBrowserActivity) {
            ((VeloBrowserActivity) act).syncKeepScreenOn();
        }
        if (willPlay) {
            removeCallbacks(poll);
            postDelayed(poll, 350L);
            bumpDeck();
        } else {
            removeCallbacks(autoHideDeck);
        }
    }

    private void seekTo(double target) {
        command("seek", target);
        curSec = target;
        ended = false;
        holdStateUntil = SystemClock.uptimeMillis() + 900L;
        refreshTimes();
        refreshPlayButton();
    }

    private void skip(int dir) {
        double target = clampTarget(curSec + dir * 10, durSec);
        seekRipple(dir);
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        seekTo(target);
        bumpDeck();
    }

    private void setSpeed(float s) {
        rate = s;
        command("rate", s);
        holdStateUntil = SystemClock.uptimeMillis() + 700L;
        speedBtn.setText(formatSpeed(s));
        showHud(VeloIcons.SPEED, "Tốc độ " + formatSpeed(s), -1f);
        removeCallbacks(hideHud);
        postDelayed(hideHud, 800L);
    }

    private void toggleSpeedPanel() {
        boolean show = speedPanel.getVisibility() != VISIBLE;
        if (show) {
            for (int i = 0; i < speedPanel.getChildCount(); i++) {
                View c = speedPanel.getChildAt(i);
                boolean sel = c.getTag() instanceof Float && Math.abs((Float) c.getTag() - rate) < 0.01f;
                ((TextView) c).setTextColor(sel ? 0xFF141517 : Color.WHITE);
                c.setBackground(sel ? VeloTheme.rounded(act, Color.WHITE, 18f, 0, 0)
                        : VeloTheme.ripple(act, Color.TRANSPARENT, 18f, true));
            }
            speedPanel.setAlpha(0f);
            speedPanel.setVisibility(VISIBLE);
            speedPanel.animate().withEndAction(null).setStartDelay(0L).alpha(1f)
                    .setDuration(VeloMotion.duration(act, 140L, false)).start();
            removeCallbacks(autoHideDeck);
        } else {
            speedPanel.setVisibility(GONE);
            bumpDeck();
        }
    }

    private void setFitMode(int m, boolean announce) {
        fitMode = m;
        applyFit();
        if (announce) {
            showHud(VeloIcons.ASPECT, fitLabel(m), -1f);
            removeCallbacks(hideHud);
            postDelayed(hideHud, 800L);
        }
    }

    /** Fit / fill / stretch by scaling the page's fullscreen view (works for every player, iframes too). */
    /**
     * 1.2.0: the fullscreen page is laid out at this (full screen) size during PiP and only scaled
     * down into the small window. Laid out at the PiP size the page was ~197x111 CSS px: YouTube's
     * player (and others) stop playing below ~200 px, so the video froze in PiP.
     */
    private int pipLayoutW;
    private int pipLayoutH;
    /** Left for the home screen: PiP may follow, the window can shrink before setPipMode(true). */
    private boolean pipPending;

    private void rememberPipLayout() {
        if (!pipMode && getWidth() > 0 && getHeight() > 0) {
            pipLayoutW = getWidth();
            pipLayoutH = getHeight();
        }
    }

    /**
     * Scale + offset that put the video picture of a {@code layoutW x layoutH} page (the video
     * centred and fitted in it, {@code vw:vh}; unknown = the whole page) into the PiP window, so the
     * window shows the picture without the page's black bars.
     */
    static float[] pipFitScale(int layoutW, int layoutH, int vw, int vh, int boxW, int boxH) {
        float lw = Math.max(1, layoutW);
        float lh = Math.max(1, layoutH);
        float cw = lw;
        float ch = lh;
        if (vw > 0 && vh > 0) {
            float k = Math.min(lw / vw, lh / (float) vh);
            cw = vw * k;
            ch = vh * k;
        }
        float sc = Math.min(boxW / cw, boxH / ch);
        // the picture's centre (= the page's centre) lands on the window's centre
        return new float[]{sc, boxW / 2f - lw / 2f * sc, boxH / 2f - lh / 2f * sc};
    }

    private void setVideoLayout(int w, int h) {
        ViewGroup.LayoutParams lp = videoView.getLayoutParams();
        if (lp == null || lp.width != w || lp.height != h) {
            videoView.setLayoutParams(new LayoutParams(w, h, Gravity.TOP | Gravity.START));
        }
    }

    private void applyFit() {
        if (videoView == null) {
            return;
        }
        if ((pipMode || pipPending) && pipLayoutW > 0 && pipLayoutH > 0 && getWidth() > 0 && getHeight() > 0) {
            setVideoLayout(pipLayoutW, pipLayoutH);
            float[] t = pipFitScale(pipLayoutW, pipLayoutH, videoW, videoH, getWidth(), getHeight());
            videoView.setPivotX(0f);
            videoView.setPivotY(0f);
            videoView.setScaleX(t[0]);
            videoView.setScaleY(t[0]);
            videoView.setTranslationX(t[1]);
            videoView.setTranslationY(t[2]);
            return;
        }
        setVideoLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        videoView.setTranslationX(0f);
        videoView.setTranslationY(0f);
        float[] s = pipMode ? new float[]{1f, 1f} : fitScale(getWidth(), getHeight(), videoW, videoH, fitMode);
        videoView.setPivotX(getWidth() / 2f);
        videoView.setPivotY(getHeight() / 2f);
        videoView.setScaleX(s[0]);
        videoView.setScaleY(s[1]);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if ((w > h) != (oldw > oldh)) {
            post(new Runnable() {
                @Override
                public void run() {
                    applySafeMargins(safeL, safeT, safeR, safeB); // portrait / landscape bottom spacing
                }
            });
        }
        if (videoView != null) {
            post(new Runnable() {
                @Override
                public void run() {
                    applyFit();
                }
            });
        }
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        int l = 0, t = 0, r = 0, b = 0;
        if (Build.VERSION.SDK_INT >= 28 && insets != null && insets.getDisplayCutout() != null) {
            android.view.DisplayCutout c = insets.getDisplayCutout();
            l = c.getSafeInsetLeft();
            t = c.getSafeInsetTop();
            r = c.getSafeInsetRight();
            b = c.getSafeInsetBottom();
        }
        applySafeMargins(l, t, r, b);
        return super.onApplyWindowInsets(insets);
    }

    private int safeL, safeT, safeR, safeB;

    /**
     * 1.2.0 / 1.3.2: deck stays edge-to-edge so topScrim/bottomScrim bleed smoothly across camera cutouts
     * without a hard dark seam; controls inside and outside deck pad/margin clear of cutouts & gesture strip.
     */
    private void applySafeMargins(int l, int t, int r, int b) {
        safeL = l;
        safeT = t;
        safeR = r;
        safeB = b;
        boolean portrait = getHeight() > getWidth();
        topBar.setPadding(dp(6) + l, dp(6) + t, dp(6) + r, dp(6));
        bottomBar.setPadding(dp(14) + l, 0, dp(14) + r, (portrait ? dp(18) : dp(6)) + b);
        ViewGroup.LayoutParams ulp = unmuteChip.getLayoutParams();
        if (ulp instanceof MarginLayoutParams) {
            MarginLayoutParams m = (MarginLayoutParams) ulp;
            int wt = dp(60) + t;
            int wr = dp(14) + r;
            if (m.topMargin != wt || m.rightMargin != wr) {
                m.topMargin = wt;
                m.rightMargin = wr;
                unmuteChip.setLayoutParams(m);
            }
        }
        setTopMargin(unlockChip, dp(24) + t);
        setTopMargin(holdChip, dp(28) + t);
        ViewGroup.LayoutParams clp = controls.getLayoutParams();
        if (clp instanceof MarginLayoutParams && ((MarginLayoutParams) clp).leftMargin != dp(28) + l) {
            ((MarginLayoutParams) clp).leftMargin = dp(28) + l;
            controls.setLayoutParams(clp);
        }
    }

    private static void setTopMargin(View v, int px) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof MarginLayoutParams && ((MarginLayoutParams) lp).topMargin != px) {
            ((MarginLayoutParams) lp).topMargin = px;
            v.setLayoutParams(lp);
        }
    }

    private void refreshTitle() {
        WebView wv = host.activeWebView();
        titleText.setText(cleanTitle(wv != null ? wv.getTitle() : ""));
    }

    private void refreshTimes() {
        boolean live = durSec <= 0;
        if (!seekDragging) {
            curText.setText(formatTime(curSec));
        }
        durText.setText(live ? "TRỰC TIẾP" : formatTime(durSec));
        seekBar.setVisibility(live ? INVISIBLE : VISIBLE);
        if (!seekDragging) {
            seekBar.setProgress(live ? 0f : (float) (curSec / durSec), live ? 0f : (float) (bufferedSec / durSec));
        }
    }

    private void refreshPlayButton() {
        if (ended) {
            playBtn.setImageDrawable(VeloIcons.stroke(act, VeloIcons.REFRESH, 34, Color.WHITE, 2.2f));
            playBtn.setContentDescription("Xem lại");
        } else if (paused) {
            playBtn.setImageDrawable(VeloIcons.fill(act, VeloIcons.PLAY, 38, Color.WHITE));
            playBtn.setContentDescription("Phát");
        } else {
            playBtn.setImageDrawable(VeloIcons.stroke(act, VeloIcons.PAUSE, 36, Color.WHITE, 2.8f));
            playBtn.setContentDescription("Tạm dừng");
        }
    }

    /** 1.3.0: switches for swipe-seek, swipe volume / brightness and hold-for-2x (per-gesture switches). */
    private void showGesturePanel() {
        removeCallbacks(autoHideDeck);
        removeCallbacks(hideControls);
        speedPanel.setVisibility(GONE);
        if (gesturePanel == null) {
            gesturePanel = VideoGestures.buildPanel(act, new Runnable() {
                @Override
                public void run() {
                    hideGesturePanel();
                    if (playerMode && !pageControls) {
                        bumpDeck();
                    } else if (controls.getVisibility() == VISIBLE) {
                        postDelayed(hideControls, CONTROLS_SHOW_MS);
                    }
                }
            });
            gesturePanel.setVisibility(GONE);
            addView(gesturePanel, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            gesturePanel.bringToFront();
        }
        fade(gesturePanel, true);
    }

    /** Back while the gesture panel is open closes only the panel. */
    boolean closeGesturePanel() {
        if (gesturePanel == null) {
            return false;
        }
        hideGesturePanel();
        bumpDeck();
        return true;
    }

    private void hideGesturePanel() {
        if (gesturePanel != null) {
            removeView(gesturePanel); // rebuilt next time so the switches show the saved values
            gesturePanel = null;
        }
    }

    private void showDeck(boolean show) {
        removeCallbacks(autoHideDeck);
        if (show && (pipMode || locked || !playerMode)) {
            return;
        }
        deckShown = show;
        if (show) {
            refreshTitle();
            refreshTimes();
            refreshDspBadge();
            refreshPlayButton();
            spinner.setVisibility(GONE);
            fade(deck, true);
            bumpDeck();
        } else {
            speedPanel.setVisibility(GONE);
            fade(deck, false);
            if (buffering && playerMode && !pipMode && !readOutShown()) {
                spinner.setVisibility(VISIBLE);
            }
        }
    }

    /** Restarts the auto-hide countdown (only while the video plays). */
    private void bumpDeck() {
        removeCallbacks(autoHideDeck);
        if (deckShown && !paused && !ended) {
            postDelayed(autoHideDeck, PLAYER_HIDE_MS);
        }
    }

    private boolean hitsDeckControl(MotionEvent ev) {
        if (!deckShown || deck.getVisibility() != VISIBLE) {
            return false;
        }
        float x = ev.getX() - deck.getLeft();
        float y = ev.getY() - deck.getTop();
        View[] hits = {topBar, centerRow, bottomBar, speedPanel, unmuteChip};
        for (View v : hits) {
            if (v.getVisibility() == VISIBLE && x >= v.getLeft() && x < v.getRight() && y >= v.getTop()
                    && y < v.getBottom()) {
                if (v == centerRow) {
                    // only the buttons, not the gaps between them
                    for (int i = 0; i < centerRow.getChildCount(); i++) {
                        View c = centerRow.getChildAt(i);
                        float cx = x - centerRow.getLeft();
                        if (cx >= c.getLeft() && cx < c.getRight()) {
                            return true;
                        }
                    }
                    return false;
                }
                return true;
            }
        }
        return false;
    }

    /** 1.2.0: the loading ring sits at the same centre as the read-outs: never both at once. */
    private boolean readOutShown() {
        return seekDragging || mode == MODE_SEEK || seekHud.getVisibility() == VISIBLE
                || hud.getVisibility() == VISIBLE;
    }

    private void showSeekHud(double target, double delta, double dur) {
        spinner.setVisibility(GONE);
        seekHudMain.setText(formatTime(target));
        seekHudDur.setText(dur > 0 ? " / " + formatTime(dur) : "");
        seekHudDur.setVisibility(dur > 0 ? VISIBLE : GONE);
        seekHudSub.setText(deltaLabel(delta));
        removeCallbacks(hideHud);
        hud.setVisibility(GONE);
        if (seekHud.getVisibility() != VISIBLE) {
            fade(seekHud, true);
        }
        seekHud.bringToFront();
        updateSeekPreview(target, dur);
    }

    // ------------------------------------------------------------------ 1.2.1 F1 seek preview & heatmap

    private void probeSeekMetaIfNeeded() {
        WebView wv = host.activeWebView();
        if (wv == null || pipMode) {
            return;
        }
        String u = wv.getUrl() != null ? wv.getUrl() : "";
        if (u.equals(metaProbedUrl)) {
            return;
        }
        metaProbedUrl = u;
        storyboard = null;
        directThumbUnsupported = false;
        seekBar.setHeatmap(null);
        final int seq = ++seekPreviewSeq;
        wv.evaluateJavascript(META_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String raw) {
                if (seq != seekPreviewSeq || videoView == null) {
                    return;
                }
                Object parsed = MiniJson.parse(raw);
                String s = parsed instanceof String ? (String) parsed : "";
                int nl = s.indexOf('\n');
                String sbSpec = nl >= 0 ? s.substring(0, nl) : s;
                String hmCsv = nl >= 0 ? s.substring(nl + 1) : "";
                storyboard = parseYoutubeStoryboard(sbSpec);
                seekBar.setHeatmap(parseHeatmap(hmCsv));
            }
        });
    }

    private void updateSeekPreview(final double targetSec, double durSec) {
        if (pipMode || durSec <= 0) {
            seekThumbCard.setVisibility(GONE);
            return;
        }
        boolean portraitVid = videoH > videoW && videoW > 0;
        int wantW = dp(portraitVid ? 92 : 152);
        int wantH = dp(portraitVid ? 138 : 86);
        int desiredBottom = dp(portraitVid ? 104 : 76);
        int viewH = getHeight();
        if (viewH > 0) {
            int maxShiftUp = Math.max(dp(40), (viewH - wantH) / 2 - (safeT + dp(56)));
            desiredBottom = Math.min(desiredBottom, maxShiftUp);
        }
        ViewGroup.LayoutParams lp = seekThumbCard.getLayoutParams();
        if (lp instanceof LayoutParams && (lp.width != wantW || lp.height != wantH
                || ((LayoutParams) lp).bottomMargin != desiredBottom)) {
            lp.width = wantW;
            lp.height = wantH;
            ((LayoutParams) lp).bottomMargin = desiredBottom;
            seekThumbCard.setLayoutParams(lp);
        }
        final Storyboard sb = storyboard;
        if (sb != null) {
            final StoryboardTile tile = sb.tileAt(targetSec, durSec);
            if (tile == null) {
                seekThumbCard.setVisibility(GONE);
                return;
            }
            Bitmap sheet = storyboardSheets.get(tile.url);
            if (sheet != null && !sheet.isRecycled()) {
                showCroppedTile(sheet, tile);
                return;
            }
            final int seq = seekPreviewSeq;
            if (loadingSheets.add(tile.url)) {
                VeloExecutors.net(new Runnable() {
                    @Override
                    public void run() {
                        final Bitmap fetched = fetchStoryboardSheet(tile.url);
                        loadingSheets.remove(tile.url);
                        if (fetched == null) {
                            return;
                        }
                        storyboardSheets.put(tile.url, fetched);
                        post(new Runnable() {
                            @Override
                            public void run() {
                                if (seq == seekPreviewSeq && (seekDragging || mode == MODE_SEEK) && videoView != null) {
                                    showCroppedTile(fetched, tile);
                                }
                            }
                        });
                    }
                });
            }
            return;
        }
        if (directThumbUnsupported) {
            seekThumbCard.setVisibility(GONE);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastDirectThumbReqMs < 210L) {
            return;
        }
        lastDirectThumbReqMs = now;
        WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        final int seq = seekPreviewSeq;
        wv.evaluateJavascript(directThumbJs(targetSec), new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String raw) {
                if (seq != seekPreviewSeq || videoView == null || (!seekDragging && mode != MODE_SEEK)) {
                    return;
                }
                Object parsed = MiniJson.parse(raw);
                String dataUrl = parsed instanceof String ? (String) parsed : "";
                if ("NO".equals(dataUrl)) {
                    directThumbUnsupported = true;
                    seekThumbCard.setVisibility(GONE);
                    return;
                }
                if (!dataUrl.startsWith("data:image/")) {
                    return;
                }
                int comma = dataUrl.indexOf(',');
                if (comma < 0) {
                    return;
                }
                final String b64Payload = dataUrl.substring(comma + 1);
                final int decodeSeq = seq;
                VeloExecutors.io(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            byte[] bytes = android.util.Base64.decode(b64Payload, android.util.Base64.DEFAULT);
                            final Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                            if (bmp != null) {
                                post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (decodeSeq != seekPreviewSeq || (!seekDragging && mode != MODE_SEEK)) {
                                            return;
                                        }
                                        seekThumbView.setImageBitmap(bmp);
                                        showThumbCard();
                                    }
                                });
                            }
                        } catch (IllegalArgumentException e) {
                            VeloLog.w("FullscreenVideo", "bad seek thumb data", e);
                        }
                    }
                });
            }
        });
    }

    private TileCropDrawable tileCropDrawable;

    private static final class TileCropDrawable extends android.graphics.drawable.Drawable {
        private Bitmap sheet;
        private final android.graphics.Rect srcRect = new android.graphics.Rect();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

        void bind(Bitmap bitmap, int x, int y, int w, int h) {
            this.sheet = bitmap;
            this.srcRect.set(x, y, x + w, y + h);
            invalidateSelf();
        }

        @Override
        public int getIntrinsicWidth() {
            return srcRect.width();
        }

        @Override
        public int getIntrinsicHeight() {
            return srcRect.height();
        }

        @Override
        public void draw(Canvas canvas) {
            if (sheet != null && !sheet.isRecycled()) {
                canvas.drawBitmap(sheet, srcRect, getBounds(), paint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    private void showCroppedTile(Bitmap sheet, StoryboardTile tile) {
        int x = tile.col * tile.tileW;
        int y = tile.row * tile.tileH;
        if (x + tile.tileW > sheet.getWidth() || y + tile.tileH > sheet.getHeight() || tile.tileW <= 0 || tile.tileH <= 0) {
            return;
        }
        if (tileCropDrawable == null) {
            tileCropDrawable = new TileCropDrawable();
        }
        tileCropDrawable.bind(sheet, x, y, tile.tileW, tile.tileH);
        if (seekThumbView.getDrawable() != tileCropDrawable) {
            seekThumbView.setImageDrawable(tileCropDrawable);
        }
        showThumbCard();
    }

    private void showThumbCard() {
        if (seekThumbCard.getVisibility() != VISIBLE) {
            fade(seekThumbCard, true);
        }
        seekThumbCard.bringToFront();
    }

    private static Bitmap fetchStoryboardSheet(String url) {
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "image/webp,image/jpeg,image/*,*/*;q=0.5");
            if (conn.getResponseCode() != 200) {
                return null;
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(24576);
            try (java.io.InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 2 * 1024 * 1024) {
                        return null;
                    }
                }
            }
            byte[] data = bos.toByteArray();
            return BitmapFactory.decodeByteArray(data, 0, data.length);
        } catch (java.io.IOException | RuntimeException e) {
            VeloLog.w("FullscreenVideo", "storyboard sheet fetch failed", e);
            return null;
        } catch (OutOfMemoryError e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** One frame location inside a YouTube storyboard sprite sheet. */
    static final class StoryboardTile {
        final String url;
        final int sheetIndex;
        final int col;
        final int row;
        final int tileW;
        final int tileH;

        StoryboardTile(String url, int sheetIndex, int col, int row, int tileW, int tileH) {
            this.url = url;
            this.sheetIndex = sheetIndex;
            this.col = col;
            this.row = row;
            this.tileW = tileW;
            this.tileH = tileH;
        }
    }

    /** Parsed YouTube {@code playerStoryboardSpecRenderer.spec} level (~160x90 preferred). */
    static final class Storyboard {
        final String baseUrl;
        final int levelIndex;
        final int tileW;
        final int tileH;
        final int count;
        final int cols;
        final int rows;
        final int intervalMs;
        final String namePattern;
        final String sigh;

        Storyboard(String baseUrl, int levelIndex, int tileW, int tileH, int count,
                   int cols, int rows, int intervalMs, String namePattern, String sigh) {
            this.baseUrl = baseUrl;
            this.levelIndex = levelIndex;
            this.tileW = tileW;
            this.tileH = tileH;
            this.count = count;
            this.cols = cols;
            this.rows = rows;
            this.intervalMs = intervalMs;
            this.namePattern = namePattern;
            this.sigh = sigh;
        }

        StoryboardTile tileAt(double targetSec, double durationSec) {
            int total = count > 0 ? count : (durationSec > 0 && intervalMs > 0
                    ? Math.max(1, (int) Math.ceil(durationSec * 1000.0 / intervalMs)) : 1);
            int frame;
            if (intervalMs > 0) {
                frame = (int) Math.floor(Math.max(0.0, targetSec) * 1000.0 / intervalMs);
            } else if (durationSec > 0) {
                frame = (int) Math.floor(Math.max(0.0, targetSec / durationSec) * total);
            } else {
                frame = 0;
            }
            frame = Math.max(0, Math.min(total - 1, frame));
            int perSheet = Math.max(1, cols * rows);
            int sheet = frame / perSheet;
            int idx = frame % perSheet;
            int row = idx / Math.max(1, cols);
            int col = idx % Math.max(1, cols);
            String name = namePattern.replace("$M", Integer.toString(sheet));
            String u = baseUrl.replace("$L", Integer.toString(levelIndex));
            if (name.endsWith(".jpg") && u.contains("$N.jpg")) {
                u = u.replace("$N.jpg", name);
            } else {
                u = u.replace("$N", name);
            }
            if (!sigh.isEmpty() && !u.contains("sigh=")) {
                u = u + (u.contains("?") ? "&" : "?") + "sigh=" + sigh;
            }
            return new StoryboardTile(u, sheet, col, row, tileW, tileH);
        }
    }

    static Storyboard parseYoutubeStoryboard(String spec) {
        if (spec == null || spec.isEmpty() || spec.indexOf('|') < 0) {
            return null;
        }
        String[] parts = spec.split("\\|");
        if (parts.length < 2 || !parts[0].startsWith("http")) {
            return null;
        }
        String base = parts[0];
        Storyboard best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 1; i < parts.length; i++) {
            String[] f = parts[i].split("#", -1);
            if (f.length < 8) {
                continue;
            }
            try {
                int w = Integer.parseInt(f[0]);
                int h = Integer.parseInt(f[1]);
                int cnt = Integer.parseInt(f[2]);
                int cols = Integer.parseInt(f[3]);
                int rows = Integer.parseInt(f[4]);
                int iv = Integer.parseInt(f[5]);
                String name = f[6];
                String sigh = f[7];
                if (w <= 0 || h <= 0 || cols <= 0 || rows <= 0 || name.isEmpty()) {
                    continue;
                }
                // Prefer ~160-200 px wide tiles: sharp in a 152dp box, ~20 KB per 25-frame sheet
                int diff = Math.abs(w - 160);
                if (diff <= bestDiff) {
                    bestDiff = diff;
                    best = new Storyboard(base, i - 1, w, h, cnt, cols, rows, iv, name, sigh);
                }
            } catch (NumberFormatException e) {
                VeloLog.w("FullscreenVideo", "bad storyboard level", e);
            }
        }
        return best;
    }

    /** Parses comma-separated Most Replayed intensities into normalized 0..1 values, or null. */
    static float[] parseHeatmap(String csv) {
        if (csv == null || csv.isEmpty()) {
            return null;
        }
        String[] parts = csv.trim().split(",");
        if (parts.length < 6) {
            return null;
        }
        float[] vals = new float[parts.length];
        float max = 0f;
        for (int i = 0; i < parts.length; i++) {
            try {
                float v = Float.parseFloat(parts[i].trim());
                if (Float.isNaN(v) || Float.isInfinite(v)) {
                    v = 0f;
                }
                vals[i] = Math.max(0f, v);
                if (vals[i] > max) {
                    max = vals[i];
                }
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (max <= 0f) {
            return null;
        }
        float scale = max > 1f ? 1f / max : 1f;
        for (int i = 0; i < vals.length; i++) {
            vals[i] = Math.min(1f, vals[i] * scale);
        }
        return vals;
    }

    private void showTapLabel(int side, int totalSec) {
        TextView t = side < 0 ? tapLabelLeft : tapLabelRight;
        (side < 0 ? tapLabelRight : tapLabelLeft).setVisibility(GONE);
        t.setText(side < 0 ? "◂◂  " + Math.abs(totalSec) + " giây" : Math.abs(totalSec) + " giây  ▸▸");
        fade(t, true);
        removeCallbacks(hideTapLabels);
        postDelayed(hideTapLabels, 750L);
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev == null || videoView == null) {
            return super.dispatchTouchEvent(ev);
        }
        int a = ev.getActionMasked();
        if (gesturePanel != null && gesturePanel.getVisibility() == VISIBLE) {
            return super.dispatchTouchEvent(ev); // the gesture panel owns every touch while open
        }
        if (locked) {
            if (isInside(unlockChip, ev) && unlockChip.getVisibility() == VISIBLE) {
                return super.dispatchTouchEvent(ev);
            }
            if (a == MotionEvent.ACTION_DOWN) {
                showUnlockChip();
            }
            return true; // the page gets nothing while locked
        }
        if (playerMode && !pageControls && !pipMode) {
            return playerTouch(ev, a);
        }
        if (a == MotionEvent.ACTION_DOWN && controls.getVisibility() == VISIBLE && isInside(controls, ev)) {
            candidate = false;
            mode = MODE_PASS;
            removeCallbacks(hideControls);
            postDelayed(hideControls, CONTROLS_SHOW_MS);
            return super.dispatchTouchEvent(ev);
        }
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                return onDown(ev);
            case MotionEvent.ACTION_POINTER_DOWN:
                if (mode == MODE_BRIGHTNESS || mode == MODE_VOLUME || mode == MODE_SEEK) {
                    endGesture(false);
                }
                mode = MODE_PASS;
                candidate = false;
                return super.dispatchTouchEvent(ev);
            case MotionEvent.ACTION_MOVE:
                return onMove(ev);
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return onUp(ev, a == MotionEvent.ACTION_UP);
            default:
                return mode == MODE_DOUBLE_TAP || mode == MODE_BRIGHTNESS || mode == MODE_VOLUME
                        || mode == MODE_SEEK || super.dispatchTouchEvent(ev);
        }
    }

    /** Velo player: every touch is ours (the page's own controls never show up under ours). */
    private boolean playerTouch(MotionEvent ev, int a) {
        if (a == MotionEvent.ACTION_DOWN) {
            routeToDeck = hitsDeckControl(ev);
        }
        if (routeToDeck) {
            deck.dispatchTouchEvent(ev);
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                routeToDeck = false;
                if (!seekDragging) {
                    bumpDeck();
                }
            } else {
                removeCallbacks(autoHideDeck);
            }
            return true;
        }
        switch (a) {
            case MotionEvent.ACTION_DOWN: {
                downX = ev.getX();
                downY = ev.getY();
                downTime = SystemClock.uptimeMillis();
                mode = MODE_NONE;
                candidate = inGestureArea(downX, downY, getWidth(), getHeight(), dp(28), dp(40), dp(24));
                int side = sideOf(downX, getWidth());
                boolean quickSecondTap = downTime - lastTapUpTime < DOUBLE_TAP_MS
                        && Math.hypot(downX - lastTapX, downY - lastTapY) < dp(90);
                boolean continuing = doubleTapCount > 0 && downTime - lastTapUpTime < DOUBLE_TAP_MS * 2
                        && side == doubleTapSide && side != 0;
                if (candidate && speedPanel.getVisibility() != VISIBLE && (quickSecondTap || continuing)) {
                    mode = MODE_DOUBLE_TAP;
                    doubleTapSide = side;
                    return true;
                }
                doubleTapCount = 0;
                if (candidate && VideoGestures.hold(act)) {
                    postDelayed(longPress, LONG_PRESS_MS);
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(longPress);
                if (mode == MODE_BRIGHTNESS || mode == MODE_VOLUME || mode == MODE_SEEK) {
                    endGesture(false);
                }
                if (mode == MODE_HOLD) {
                    endHold();
                }
                if (ev.getPointerCount() == 2 && videoView != null) {
                    mode = MODE_PINCH;
                    pinchStartSpan = span(ev);
                    pinchBaseScale = videoView.getScaleY();
                } else {
                    mode = MODE_PASS;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == MODE_PINCH) {
                    if (ev.getPointerCount() >= 2 && pinchStartSpan > 0 && videoView != null) {
                        float cover = fitScale(getWidth(), getHeight(), videoW, videoH, FIT_COVER)[0];
                        float s = Math.max(1f, Math.min(Math.max(1f, cover) * 1.05f,
                                pinchBaseScale * span(ev) / pinchStartSpan));
                        videoView.setScaleX(s);
                        videoView.setScaleY(s);
                    }
                    return true;
                }
                if (mode == MODE_HOLD || mode == MODE_DOUBLE_TAP || mode == MODE_PASS || !candidate) {
                    return true;
                }
                return onMove(ev);
            case MotionEvent.ACTION_POINTER_UP:
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return playerUp(ev, a == MotionEvent.ACTION_UP);
            default:
                return true;
        }
    }

    private boolean playerUp(MotionEvent ev, boolean up) {
        removeCallbacks(longPress);
        int m = mode;
        mode = MODE_NONE;
        if (m == MODE_HOLD) {
            endHold();
            return true;
        }
        if (m == MODE_PINCH) {
            if (videoView != null && pinchStartSpan > 0) {
                float now = videoView.getScaleY();
                int next = now > pinchBaseScale * 1.08f ? FIT_COVER : now < pinchBaseScale * 0.93f ? FIT_CONTAIN : fitMode;
                setFitMode(next, next != fitMode || now != pinchBaseScale);
            }
            return true;
        }
        if (m == MODE_DOUBLE_TAP) {
            if (up) {
                lastTapUpTime = SystemClock.uptimeMillis();
                lastTapX = ev.getX();
                lastTapY = ev.getY();
                if (doubleTapCount == 0 && deckShown != deckBeforeTap) {
                    showDeck(deckBeforeTap); // the first tap of the pair only toggled the controls
                }
                if (doubleTapSide == 0) {
                    doubleTapCount = 0;
                    togglePlay();
                    showHud(paused ? VeloIcons.PAUSE : VeloIcons.PLAY, paused ? "Tạm dừng" : "Phát", -1f);
                    removeCallbacks(hideHud);
                    postDelayed(hideHud, 600L);
                } else {
                    doubleTapCount++;
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    seekRipple(doubleTapSide);
                    showTapLabel(doubleTapSide, doubleTapCount * 10);
                    double target = clampTarget(curSec + doubleTapSide * 10, durSec);
                    seekTo(target);
                }
            }
            return true;
        }
        if (m == MODE_BRIGHTNESS || m == MODE_VOLUME || m == MODE_SEEK) {
            mode = m;
            endGesture(up);
            mode = MODE_NONE;
            return true;
        }
        if (up && m == MODE_NONE && SystemClock.uptimeMillis() - downTime < 350L) {
            lastTapUpTime = SystemClock.uptimeMillis();
            lastTapX = ev.getX();
            lastTapY = ev.getY();
            deckBeforeTap = deckShown;
            if (speedPanel.getVisibility() == VISIBLE) {
                speedPanel.setVisibility(GONE);
                bumpDeck();
            } else {
                showDeck(!deckShown);
            }
        }
        return true;
    }

    private void endHold() {
        mode = MODE_NONE;
        command("rate", holdPrevRate);
        rate = holdPrevRate;
        holdStateUntil = SystemClock.uptimeMillis() + 500L;
        fade(holdChip, false);
    }

    private static float span(MotionEvent ev) {
        if (ev.getPointerCount() < 2) {
            return 0f;
        }
        return (float) Math.hypot(ev.getX(0) - ev.getX(1), ev.getY(0) - ev.getY(1));
    }

    private boolean onDown(MotionEvent ev) {
        downX = ev.getX();
        downY = ev.getY();
        downTime = SystemClock.uptimeMillis();
        mode = MODE_NONE;
        int w = getWidth();
        int h = getHeight();
        candidate = inGestureArea(downX, downY, w, h, dp(28), dp(56), dp(24));
        int side = sideOf(downX, w);
        boolean quickSecondTap = downTime - lastTapUpTime < DOUBLE_TAP_MS
                && Math.hypot(downX - lastTapX, downY - lastTapY) < dp(90);
        boolean continuing = doubleTapCount > 0 && downTime - lastTapUpTime < DOUBLE_TAP_MS * 2
                && side == doubleTapSide;
        if (candidate && side != 0 && !isYoutube() && (quickSecondTap || continuing)) {
            // second tap of a double tap (or a follow-up tap): ours, the page never sees it
            mode = MODE_DOUBLE_TAP;
            doubleTapSide = side;
            return true;
        }
        doubleTapCount = 0;
        return super.dispatchTouchEvent(ev);
    }

    private boolean onMove(MotionEvent ev) {
        boolean player = playerMode && !pageControls;
        if (mode == MODE_DOUBLE_TAP) {
            return true;
        }
        if (mode == MODE_PASS || !candidate) {
            return super.dispatchTouchEvent(ev);
        }
        float dx = ev.getX() - downX;
        float dy = ev.getY() - downY;
        if (mode == MODE_NONE) {
            int slop = dp(16);
            if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                removeCallbacks(longPress);
                if (!VideoGestures.vertical(act)) {
                    mode = MODE_PASS; // switched off in "Tùy chỉnh các cử chỉ": the page keeps the swipe
                    return player || super.dispatchTouchEvent(ev);
                }
                mode = downX < getWidth() / 2f ? MODE_BRIGHTNESS : MODE_VOLUME;
                if (!player) {
                    cancelPage(ev);
                }
                startVertical();
            } else if (Math.abs(dx) > dp(22) && Math.abs(dx) > Math.abs(dy) * 1.35f) {
                removeCallbacks(longPress);
                if (!VideoGestures.seek(act)) {
                    mode = MODE_PASS;
                    return player || super.dispatchTouchEvent(ev);
                }
                if (!player) {
                    VeloVideoBridge.TabMediaState st = VeloVideoBridge.stateFor(host.activeWebView());
                    if (st != null && st.jsSeekClaimed) {
                        mode = MODE_PASS; // the page script already seeks this video
                        return super.dispatchTouchEvent(ev);
                    }
                }
                mode = MODE_SEEK;
                if (player) {
                    startPlayerSeek();
                } else {
                    cancelPage(ev);
                    startSeek();
                }
            } else {
                if (Math.hypot(dx, dy) > dp(10)) {
                    removeCallbacks(longPress);
                }
                return player || super.dispatchTouchEvent(ev);
            }
        }
        int h = Math.max(1, getHeight());
        int w = Math.max(1, getWidth());
        if (mode == MODE_BRIGHTNESS) {
            float b = brightnessAfterDrag(startBrightness, dy, h);
            WindowManager.LayoutParams lp = act.getWindow().getAttributes();
            lp.screenBrightness = b;
            act.getWindow().setAttributes(lp);
            showHud(VeloIcons.SUN, "Độ sáng " + Math.round(b * 100) + "%", b);
            edgeColumn(-1, b, BRIGHTNESS_LIGHT);
        } else if (mode == MODE_VOLUME) {
            int v = volumeAfterDrag(startVolume, maxVolume, dy, h);
            try {
                if (audio != null && v != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
                }
            } catch (SecurityException e) {
                VeloLog.w("FullscreenVideo", "volume change refused (Do Not Disturb)", e);
            }
            boolean atEdge = v == 0 || v == maxVolume;
            if (atEdge && !volumeEdgeBuzzed) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
            volumeEdgeBuzzed = atEdge;
            showHud(VeloIcons.VOLUME, v == 0 ? "Tắt tiếng" : "Âm lượng " + Math.round(100f * v / maxVolume) + "%",
                    v / (float) maxVolume);
            edgeColumn(1, v / (float) maxVolume, VOLUME_LIGHT);
        } else if (mode == MODE_SEEK) {
            if (seekBaseSec >= 0) {
                pendingSeekSec = seekDeltaSec(dx, w, durationSec);
                double target = clampTarget(seekBaseSec + pendingSeekSec, durationSec);
                if (player) {
                    showSeekHud(target, target - seekBaseSec, durationSec);
                    curText.setText(formatTime(target));
                    if (durationSec > 0) {
                        seekBar.setProgress((float) (target / durationSec), (float) (bufferedSec / durationSec));
                    }
                } else {
                    showHud(pendingSeekSec >= 0 ? VeloIcons.FORWARD_10 : VeloIcons.REWIND,
                            seekLabel(target - seekBaseSec, target, durationSec),
                            durationSec > 0 ? (float) (target / durationSec) : -1f);
                }
            } else {
                // position unknown (cross-origin player): arrow-key steps of 5 s
                pendingSteps = Math.max(-24, Math.min(24, Math.round((dx / Math.max(dp(240), w)) * 12f)));
                int sec = pendingSteps * 5;
                showHud(sec >= 0 ? VeloIcons.FORWARD_10 : VeloIcons.REWIND, (sec >= 0 ? "Tua +" : "Tua ") + sec + "s", -1f);
            }
        }
        return true;
    }

    private boolean onUp(MotionEvent ev, boolean up) {
        if (mode == MODE_DOUBLE_TAP) {
            if (up) {
                doubleTapCount++;
                lastTapUpTime = SystemClock.uptimeMillis();
                lastTapX = ev.getX();
                lastTapY = ev.getY();
                seekBy(doubleTapSide * 10, doubleTapCount * 10 * doubleTapSide);
            }
            mode = MODE_NONE;
            return true;
        }
        if (mode == MODE_BRIGHTNESS || mode == MODE_VOLUME || mode == MODE_SEEK) {
            endGesture(up);
            mode = MODE_NONE;
            return true;
        }
        boolean handled = super.dispatchTouchEvent(ev);
        if (up && mode == MODE_NONE && SystemClock.uptimeMillis() - downTime < 350L) {
            lastTapUpTime = SystemClock.uptimeMillis();
            lastTapX = ev.getX();
            lastTapY = ev.getY();
            showControls();
        }
        mode = MODE_NONE;
        return handled;
    }

    private void endGesture(boolean commit) {
        boolean player = playerMode && !pageControls;
        if (mode == MODE_SEEK && commit) {
            if (seekBaseSec >= 0 && Math.abs(pendingSeekSec) >= 1) {
                seekRipple(pendingSeekSec > 0 ? 1 : -1);
                if (player) {
                    seekTo(clampTarget(seekBaseSec + pendingSeekSec, durationSec));
                } else {
                    setTime(clampTarget(seekBaseSec + pendingSeekSec, durationSec), pendingSteps);
                }
            } else if (seekBaseSec < 0 && pendingSteps != 0) {
                seekRipple(pendingSteps > 0 ? 1 : -1);
                VeloVideoBridge.dispatchIframeSeekKeys(host.activeWebView(), pendingSteps);
            }
        }
        if (mode == MODE_SEEK && player) {
            centerRow.setVisibility(VISIBLE);
            refreshTimes();
            if (!deckBeforeTap) {
                showDeck(false);
            } else {
                bumpDeck();
            }
        }
        pendingSeekSec = 0;
        pendingSteps = 0;
        removeCallbacks(hideHud);
        postDelayed(hideHud, 550L);
    }

    private void startVertical() {
        WindowManager.LayoutParams lp = act.getWindow().getAttributes();
        startBrightness = lp.screenBrightness >= 0 ? lp.screenBrightness : systemBrightness();
        if (audio != null) {
            maxVolume = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
        volumeEdgeBuzzed = false;
    }

    private float systemBrightness() {
        try {
            int v = android.provider.Settings.System.getInt(act.getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS);
            return Math.max(0.02f, Math.min(1f, v / 255f));
        } catch (android.provider.Settings.SettingNotFoundException | RuntimeException e) {
            return 0.5f;
        }
    }

    /** Velo player seek drag: the position is already known, the controls show the target on the bar. */
    private void startPlayerSeek() {
        seekBaseSec = curSec;
        durationSec = durSec;
        pendingSeekSec = 0;
        pendingSteps = 0;
        deckBeforeTap = deckShown;
        if (!deckShown) {
            showDeck(true);
        }
        removeCallbacks(autoHideDeck);
        centerRow.setVisibility(INVISIBLE);
        showSeekHud(curSec, 0, durSec);
    }

    private void startSeek() {
        seekBaseSec = -1;
        durationSec = 0;
        pendingSeekSec = 0;
        pendingSteps = 0;
        showHud(VeloIcons.FORWARD_10, "Tua", -1f);
        WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        wv.evaluateJavascript(Q_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                double[] info = parseInfo(value);
                if (info != null && mode == MODE_SEEK) {
                    seekBaseSec = info[0];
                    durationSec = info[1];
                }
            }
        });
    }

    /** Double-tap seek: moves by {@code deltaSec}; the label shows the running total of this tap series. */
    private void seekBy(final int deltaSec, final int totalSec) {
        final WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        seekRipple(deltaSec >= 0 ? 1 : -1);
        showHud(deltaSec >= 0 ? VeloIcons.FORWARD_10 : VeloIcons.REWIND, (totalSec >= 0 ? "+" : "") + totalSec + "s", -1f);
        removeCallbacks(hideHud);
        postDelayed(hideHud, 700L);
        wv.evaluateJavascript(PICK_VIDEO_JS + ";(function(){var v=window.__veloFsV&&window.__veloFsV();"
                + "if(!v)return 0;var d=isFinite(v.duration)?v.duration:1e9;"
                + "v.currentTime=Math.max(0,Math.min(d-0.3,(v.currentTime||0)+(" + deltaSec + ")));"
                + "if(v.paused&&window.__veloFsPauseAt&&Date.now()-window.__veloFsPauseAt<900){try{v.play();}catch(e){}}"
                + "return 1;})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (!"1".equals(value)) {
                            VeloVideoBridge.dispatchIframeSeekKeys(wv, deltaSec / 5);
                        }
                    }
                });
    }

    private void setTime(double targetSec, final int fallbackSteps) {
        final WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        wv.evaluateJavascript("(function(){var v=window.__veloFsV&&window.__veloFsV();if(!v)return 0;"
                + "v.currentTime=" + String.format(Locale.ROOT, "%.2f", targetSec) + ";return 1;})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (!"1".equals(value) && fallbackSteps != 0) {
                            VeloVideoBridge.dispatchIframeSeekKeys(wv, fallbackSteps);
                        }
                    }
                });
    }

    private void cancelPage(MotionEvent ev) {
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    // ------------------------------------------------------------------ quick controls

    private void showControls() {
        removeCallbacks(hideControls);
        fade(controls, true);
        postDelayed(hideControls, CONTROLS_SHOW_MS);
    }

    private void showUnlockChip() {
        removeCallbacks(hideControls);
        fade(unlockChip, true);
        postDelayed(hideControls, 2500L);
    }

    private void setLocked(boolean on) {
        locked = on;
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        controls.setVisibility(GONE);
        if (on) {
            removeCallbacks(longPress);
            deckShown = false;
            removeCallbacks(autoHideDeck);
            deck.setVisibility(GONE);
            speedPanel.setVisibility(GONE);
        }
        VeloActionLight.Shockwave w = waves();
        if (w != null) {
            w.fire(getWidth() / 2f, getHeight() / 2f, on ? LOCK_LIGHT : 0xFFFFFFFF,
                    Math.min(getWidth(), getHeight()) * 0.42f);
        }
        if (on) {
            showUnlockChip();
            showHud(VeloIcons.LOCK, "Đã khóa màn hình", -1f);
        } else {
            unlockChip.setVisibility(GONE);
            showHud(VeloIcons.UNLOCK, "Đã mở khóa", -1f);
            if (playerMode && !pageControls) {
                showDeck(true);
            }
        }
        removeCallbacks(hideHud);
        postDelayed(hideHud, 900L);
    }

    private void refreshDspBadge() {
        boolean on = VeloAudioDsp.isEnabled(act);
        int fg = on ? 0xFF00E0C8 : Color.WHITE;
        dspBtnIcon.setImageDrawable(VeloIcons.stroke(act, VeloIcons.EQ, 16, fg));
        dspBtnText.setText(VeloAudioDsp.shortBadgeLabel(act));
        dspBtnText.setTextColor(fg);
        dspBtn.setBackground(VeloTheme.rounded(act, on ? 0x3D7C5CFF : 0x33000000,
                17f, 1, on ? 0x8800D4C8 : 0x2EFFFFFF));
    }

    private void rotate() {
        userRotated = true;
        int toggled = VideoFitMath.toggledOrientation(getResources().getConfiguration().orientation, getWidth(), getHeight());
        act.setRequestedOrientation(toggled == VideoFitMath.ORIENTATION_PORTRAIT
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        if (playerMode && !pageControls) {
            bumpDeck();
        } else {
            showControls();
        }
    }

    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.length;
        final float r = SPEEDS[speedIndex];
        String label = formatSpeed(r);
        speedChip.setText(label);
        showHud(VeloIcons.SPEED, "Tốc độ " + label, -1f);
        removeCallbacks(hideHud);
        postDelayed(hideHud, 800L);
        showControls();
        WebView wv = host.activeWebView();
        if (wv != null) {
            wv.evaluateJavascript(PICK_VIDEO_JS + ";(function(){var v=window.__veloFsV&&window.__veloFsV();"
                    + "if(v)v.playbackRate=" + String.format(Locale.ROOT, "%.2f", r) + ";})()", null);
        }
    }

    // ------------------------------------------------------------------ views

    private View chip(String icon, String description, OnClickListener click) {
        ImageView iv = new ImageView(act);
        int p = dp(10);
        iv.setPadding(p, p, p, p);
        iv.setImageDrawable(VeloIcons.stroke(act, icon, 20, Color.WHITE));
        iv.setContentDescription(description);
        iv.setBackground(VeloTheme.ripple(act, Color.TRANSPARENT, 20f, true));
        iv.setOnClickListener(click);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return iv;
    }

    private ImageView iconBtn(String icon, String description, int boxDp, int iconDp, OnClickListener click) {
        ImageView iv = new ImageView(act);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageDrawable(VeloIcons.stroke(act, icon, iconDp, Color.WHITE));
        iv.setContentDescription(description);
        iv.setBackground(VeloTheme.ripple(act, Color.TRANSPARENT, boxDp / 2f, true));
        iv.setOnClickListener(click);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)));
        return iv;
    }

    /** Circular-arrow button with "10" inside: back (dir -1) or forward (dir 1) 10 seconds. */
    private View skipBtn(final int dir) {
        FrameLayout f = new FrameLayout(act);
        f.setBackground(VeloTheme.ripple(act, Color.TRANSPARENT, 28f, true));
        f.setContentDescription(dir < 0 ? "Lùi 10 giây" : "Tới 10 giây");
        ImageView iv = new ImageView(act);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageDrawable(VeloIcons.stroke(act, dir < 0 ? VeloIcons.REWIND : VeloIcons.FORWARD_10, 36, Color.WHITE, 1.7f));
        f.addView(iv, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView t = new TextView(act);
        t.setText("10");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        t.setTypeface(android.graphics.Typeface.create(VeloTheme.medium(), android.graphics.Typeface.BOLD));
        f.addView(t, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        f.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                skip(dir);
            }
        });
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
        return f;
    }

    private TextView timeText() {
        TextView t = new TextView(act);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        t.setTypeface(VeloTheme.medium());
        t.setFontFeatureSettings("tnum");
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(44));
        return t;
    }

    /** Seek capsule colours, shared with the inline (page) read-out. */
    static final int SEEK_PILL_BG = 0xE014161B;
    static final int SEEK_PILL_STROKE = 0x24FFFFFF;

    private TextView pillText(float sp, int color, boolean medium) {
        TextView t = new TextView(act);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(medium ? VeloTheme.medium() : VeloTheme.regular());
        t.setFontFeatureSettings("tnum");
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        return t;
    }

    private TextView tapLabel() {
        TextView t = new TextView(act);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setTypeface(VeloTheme.medium());
        t.setFontFeatureSettings("tnum");
        t.setIncludeFontPadding(false);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setBackground(VeloTheme.rounded(act, 0xB014161B, 999f, 1, SEEK_PILL_STROKE));
        t.setVisibility(GONE);
        return t;
    }

    private void showHud(String icon, String text, float fraction) {
        spinner.setVisibility(GONE);
        Drawable d = VeloIcons.stroke(act, icon, 20, Color.WHITE);
        hudIcon.setImageDrawable(d);
        hudText.setText(text);
        if (fraction >= 0f) {
            hudBar.setVisibility(VISIBLE);
            hudBar.setProgress(Math.round(Math.max(0f, Math.min(1f, fraction)) * 1000));
        } else {
            hudBar.setVisibility(GONE);
        }
        removeCallbacks(hideHud);
        seekHud.setVisibility(GONE);
        seekThumbCard.setVisibility(GONE);
        if (hud.getVisibility() != VISIBLE) {
            fade(hud, true);
        }
        hud.bringToFront();
    }

    private void fade(final View v, boolean show) {
        v.animate().cancel();
        if (show) {
            if (v.getVisibility() != VISIBLE) {
                v.setAlpha(0f);
                v.setVisibility(VISIBLE);
            }
            v.animate().withEndAction(null).setStartDelay(0L).alpha(1f)
                    .setDuration(VeloMotion.duration(act, 140L, false)).start();
            v.bringToFront();
        } else if (v.getVisibility() == VISIBLE) {
            v.animate().setStartDelay(0L).alpha(0f).setDuration(VeloMotion.duration(act, 180L, true))
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (v == deck && deckShown) {
                                return;
                            }
                            if (v.getAlpha() <= 0.05f) {
                                v.setVisibility(GONE);
                            }
                        }
                    }).start();
        }
    }

    private boolean isYoutube() {
        WebView wv = host.activeWebView();
        String url = wv != null ? wv.getUrl() : null;
        return url != null && VeloBrowserActivity.isYoutubeAppHost(url);
    }

    private static boolean isInside(View v, MotionEvent ev) {
        if (v.getVisibility() != VISIBLE) {
            return false;
        }
        float x = ev.getX();
        float y = ev.getY();
        return x >= v.getLeft() && x < v.getRight() && y >= v.getTop() && y < v.getBottom();
    }

    private int dp(float v) {
        return VeloTheme.dp(act, v);
    }

    /** Thin seek bar: track, buffered part, played part and a thumb that grows while dragged. */
    static final class SeekBarView extends View {
        interface Listener {
            void onSeekStart();

            void onSeekMove(float fraction);

            void onSeekEnd(float fraction, boolean commit);
        }

        Listener listener;
        private float played;
        private float buffered;
        private boolean dragging;
        private float dragFraction;
        private float[] heatmap;
        private final Path heatPath = new Path();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;

        SeekBarView(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            setContentDescription("Thanh tua video");
        }

        void setHeatmap(float[] values) {
            heatmap = values;
            rebuildHeatPath(getWidth(), getHeight());
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            rebuildHeatPath(w, h);
        }

        private void rebuildHeatPath(int w, int h) {
            heatPath.reset();
            if (heatmap == null || heatmap.length < 2 || w <= 0 || h <= 0) {
                return;
            }
            float l = pad();
            float r = w - pad();
            if (r - l <= 4f) {
                return;
            }
            float base = h / 2f - 2.5f * density;
            float maxAmp = Math.min(base - density, 12.5f * density);
            if (maxAmp <= 2f) {
                return;
            }
            int n = heatmap.length;
            float span = r - l;
            heatPath.moveTo(l, base);
            float prevX = l;
            float prevY = base - Math.max(0.08f, heatmap[0]) * maxAmp;
            heatPath.lineTo(prevX, prevY);
            for (int i = 1; i < n; i++) {
                float x = l + span * (i / (float) (n - 1));
                float y = base - Math.max(0.08f, heatmap[i]) * maxAmp;
                float mx = (prevX + x) * 0.5f;
                float my = (prevY + y) * 0.5f;
                heatPath.quadTo(prevX, prevY, mx, my);
                prevX = x;
                prevY = y;
            }
            heatPath.lineTo(r, prevY);
            heatPath.lineTo(r, base);
            heatPath.close();
        }

        void setProgress(float playedFraction, float bufferedFraction) {
            played = clamp01(playedFraction);
            buffered = Math.max(played, clamp01(bufferedFraction));
            invalidate();
        }

        private static float clamp01(float f) {
            return Float.isNaN(f) ? 0f : Math.max(0f, Math.min(1f, f));
        }

        private float pad() {
            return 10f * density;
        }

        private float fractionAt(float x) {
            float w = getWidth() - 2 * pad();
            return w <= 0 ? 0f : clamp01((x - pad()) / w);
        }

        @Override
        protected void onDraw(Canvas c) {
            float l = pad();
            float r = getWidth() - pad();
            float cy = getHeight() / 2f;
            float th = (dragging ? 5f : 3f) * density;
            float pf = dragging ? dragFraction : played;
            float px = l + (r - l) * pf;
            if (heatmap != null && !heatPath.isEmpty()) {
                paint.setColor(dragging ? 0x3AFFFFFF : 0x26FFFFFF);
                c.drawPath(heatPath, paint);
                if (px > l) {
                    c.save();
                    c.clipRect(l, 0f, px, getHeight());
                    paint.setColor(0x6693A9FF);
                    c.drawPath(heatPath, paint);
                    c.restore();
                }
            }
            paint.setColor(0x40FFFFFF);
            c.drawRoundRect(l, cy - th / 2, r, cy + th / 2, th, th, paint);
            paint.setColor(0x80FFFFFF);
            c.drawRoundRect(l, cy - th / 2, l + (r - l) * buffered, cy + th / 2, th, th, paint);
            paint.setColor(Color.WHITE);
            c.drawRoundRect(l, cy - th / 2, px, cy + th / 2, th, th, paint);
            c.drawCircle(px, cy, (dragging ? 9f : 6.5f) * density, paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    dragging = true;
                    dragFraction = fractionAt(ev.getX());
                    if (listener != null) {
                        listener.onSeekStart();
                        listener.onSeekMove(dragFraction);
                    }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (dragging) {
                        dragFraction = fractionAt(ev.getX());
                        if (listener != null) {
                            listener.onSeekMove(dragFraction);
                        }
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) {
                        dragging = false;
                        boolean commit = ev.getActionMasked() == MotionEvent.ACTION_UP;
                        if (commit) {
                            played = dragFraction;
                        }
                        if (listener != null) {
                            listener.onSeekEnd(dragFraction, commit);
                        }
                        invalidate();
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    // ------------------------------------------------------------------ pure math (unit tested)

    /** Gestures start only away from the system gesture edges. */
    static boolean inGestureArea(float x, float y, int w, int h, int sideEdge, int bottomEdge, int topEdge) {
        return w > sideEdge * 4 && h > topEdge + bottomEdge + 40
                && x > sideEdge && x < w - sideEdge && y > topEdge && y < h - bottomEdge;
    }

    /** -1 = left third, 1 = right third, 0 = middle (double tap does nothing there). */
    static int sideOf(float x, int w) {
        if (w <= 0) {
            return 0;
        }
        if (x < w / 3f) {
            return -1;
        }
        return x > w * 2f / 3f ? 1 : 0;
    }

    /** Dragging up by 70 % of the height goes from dark to full brightness. */
    static float brightnessAfterDrag(float start, float dy, int height) {
        float b = start - dy / (Math.max(1, height) * 0.7f);
        return Math.max(0.02f, Math.min(1f, b));
    }

    static int volumeAfterDrag(int start, int max, float dy, int height) {
        int v = start + Math.round(-dy / (Math.max(1, height) * 0.7f) * max);
        return Math.max(0, Math.min(max, v));
    }

    /**
     * Seconds to seek for a horizontal drag: a full-width drag covers half the video, at least 90 s and
     * at most 10 min (unknown length: 90 s). Short drags stay fine-grained.
     */
    static double seekDeltaSec(float dx, int width, double durationSec) {
        double span = durationSec > 0 ? Math.max(90, Math.min(600, durationSec * 0.5)) : 90;
        return Math.round(dx / Math.max(1, width) * span);
    }

    static double clampTarget(double t, double durationSec) {
        double max = durationSec > 0 ? durationSec - 0.5 : Double.MAX_VALUE;
        return Math.max(0, Math.min(max, t));
    }

    static String formatTime(double sec) {
        long s = Math.max(0, Math.round(sec));
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long r = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, r) : String.format(Locale.ROOT, "%02d:%02d", m, r);
    }

    static String seekLabel(double deltaSec, double targetSec, double durationSec) {
        long d = Math.round(deltaSec);
        String delta = (d >= 0 ? "+" : "-") + formatTime(Math.abs(d)).replaceFirst("^00:", "") + (Math.abs(d) < 60 ? "s" : "");
        return delta + "  " + formatTime(targetSec) + (durationSec > 0 ? " / " + formatTime(durationSec) : "");
    }

    /** "+30 giây", "-1:15", "+1:02:05" — how far the seek moves. */
    static String deltaLabel(double deltaSec) {
        long d = Math.round(deltaSec);
        long a = Math.abs(d);
        String sign = d < 0 ? "-" : "+";
        if (a < 60) {
            return sign + a + " giây";
        }
        long h = a / 3600;
        long m = (a % 3600) / 60;
        long s = a % 60;
        return sign + (h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
                : String.format(Locale.ROOT, "%d:%02d", m, s));
    }

    static String formatSpeed(float rate) {
        if (rate == Math.round(rate)) {
            return Math.round(rate) + "x";
        }
        return String.format(Locale.ROOT, "%s", Float.toString(rate)).replaceAll("0+$", "") + "x";
    }

    static int nextFitMode(int m) {
        return m == FIT_CONTAIN ? FIT_COVER : m == FIT_COVER ? FIT_STRETCH : FIT_CONTAIN;
    }

    static String fitLabel(int m) {
        return m == FIT_COVER ? "Lấp đầy màn hình" : m == FIT_STRETCH ? "Kéo giãn" : "Vừa màn hình";
    }

    /**
     * Scale for the page's fullscreen view (which shows the video letterboxed, "contain") so the
     * picture covers the screen (cropping) or stretches to it. {x, y}; 1 when the size is unknown.
     */
    static float[] fitScale(int sw, int sh, int vw, int vh, int mode) {
        if (sw <= 0 || sh <= 0 || vw <= 0 || vh <= 0 || mode == FIT_CONTAIN) {
            return new float[]{1f, 1f};
        }
        float ar = vw / (float) vh;
        float fw = Math.min(sw, sh * ar);
        float fh = fw / ar;
        float sx = sw / fw;
        float sy = sh / fh;
        if (mode == FIT_STRETCH) {
            return new float[]{sx, sy};
        }
        float s = Math.max(sx, sy);
        return new float[]{s, s};
    }

    /** Page title without the site suffix, for the player's top bar. */
    static String cleanTitle(String title) {
        if (title == null) {
            return "";
        }
        String t = title.trim();
        if (t.endsWith(" - YouTube")) {
            t = t.substring(0, t.length() - " - YouTube".length()).trim();
        }
        if (t.startsWith("(") && t.indexOf(") ") > 0 && t.indexOf(") ") < 6) {
            t = t.substring(t.indexOf(") ") + 2).trim(); // "(3) title": notification count
        }
        return t;
    }

    /** "cur,dur,rate,w,h" (possibly JSON-quoted) to numbers, or null. */
    static double[] parseInfo(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
            v = v.substring(1, v.length() - 1);
        }
        String[] p = v.split(",");
        if (p.length < 5) {
            return null;
        }
        try {
            double[] out = new double[5];
            for (int i = 0; i < 5; i++) {
                out[i] = Double.parseDouble(p[i]);
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Full player state from {@link #Q_JS}: cur, dur, rate, w, h, paused, ended, buffering, bufferedEnd, muted.
     * The older 5-field form is accepted (playing assumed). Null when nothing usable came back.
     */
    static double[] parseState(String value) {
        double[] five = parseInfo(value);
        if (five == null) {
            return null;
        }
        double[] out = new double[]{five[0], five[1], five[2], five[3], five[4], 0, 0, 0, 0, 0};
        String v = value.trim();
        if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
            v = v.substring(1, v.length() - 1);
        }
        String[] p = v.split(",");
        for (int i = 5; i < Math.min(10, p.length); i++) {
            try {
                out[i] = Double.parseDouble(p[i]);
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        if (Double.isNaN(out[0]) || Double.isNaN(out[1]) || out[0] < 0) {
            return null;
        }
        if (Double.isInfinite(out[1]) || Double.isNaN(out[1])) {
            out[1] = 0;
        }
        if (out[2] <= 0 || Double.isNaN(out[2])) {
            out[2] = 1;
        }
        return out;
    }
}

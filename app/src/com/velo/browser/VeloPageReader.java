package com.velo.browser;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 1.1.8 "Đọc to trang": reads the page in the tab aloud without leaving it. A small floating bar
 * (play/pause, paragraph counter, speed, voice, close) sits above the bottom bar; reading stops when the
 * tab changes page or another tab is shown. Incognito tabs and banking/login pages use the phone's own
 * voice, so their text never leaves the phone.
 */
final class VeloPageReader {

    interface Host {
        /** URL of the page in {@code tabKey} (even when in the background), or null when that tab was closed. */
        String currentUrlOf(Object tabKey);

        /** 1.2.1 F2: true while {@code tabKey} is the front tab; false when switched away to another tab. */
        default boolean isFrontTab(Object tabKey) {
            return true;
        }

        /** 1.2.1 F3: WebView of {@code tabKey} for live karaoke highlight & smooth scroll. */
        default WebView webViewOf(Object tabKey) {
            return null;
        }

        /** 1.2.1 F2: notifies the browser so the dynamic background-media island stays in step. */
        default void onReaderStateChanged() {
        }

        /** 1.3.2: clearance in px needed above visible bottom toolbar + system navigation bar. */
        default int bottomClearancePx() {
            return 0;
        }
    }

    static final float[] RATES = {1f, 1.25f, 1.5f, 0.8f};

    private final Activity act;
    private final FrameLayout parent;
    private final Host host;
    private VeloSpeech speech;
    private LinearLayout bar;
    private ImageView playBtn;
    private TextView headingTv;
    private TextView sub;
    private TextView voiceChip;
    private TextView speedChip;
    private boolean barIncognito;

    private List<String> items = new ArrayList<String>();
    private String lang = "";
    private Object tabKey;
    private String pageUrl = "";
    private String pageKey = "";
    private boolean neuralAllowed;
    private int current;
    private int rateIdx;
    private boolean active;
    private long playStartedElapsedMs;
    private long accumulatedPlayMs;
    private int lastScrollSentStart = -1;
    private int lastScrollItem = -1;

    VeloPageReader(Activity act, FrameLayout parent, Host host) {
        this.act = act;
        this.parent = parent;
        this.host = host;
    }

    boolean isActive() {
        return active;
    }

    boolean isPlaying() {
        return active && speech != null && !speech.isPaused();
    }

    Object tabKey() {
        return tabKey;
    }

    String pageUrl() {
        return pageUrl;
    }

    String currentRateLabel() {
        return rateLabel(RATES[rateIdx]);
    }

    float progressFraction() {
        if (!active || items.isEmpty()) {
            return -1f;
        }
        return Math.max(0f, Math.min(1f, (current + 1f) / items.size()));
    }

    int elapsedSeconds() {
        if (!active) {
            return 0;
        }
        long ms = accumulatedPlayMs;
        if (playStartedElapsedMs > 0L && (speech == null || !speech.isPaused())) {
            ms += Math.max(0L, SystemClock.elapsedRealtime() - playStartedElapsedMs);
        }
        return (int) (ms / 1000L);
    }

    // ------------------------------------------------------------------ pure helpers (tested)

    /** Paragraphs to read from an article: title, lead, then text blocks (headings and list items too). */
    static List<String> paragraphs(VeloReader.Article a) {
        List<String> out = new ArrayList<String>();
        if (a == null) {
            return out;
        }
        addClean(out, a.title);
        addClean(out, a.lead);
        for (VeloReader.Block b : a.blocks) {
            if (b.isText()) {
                addClean(out, b.text);
            }
        }
        return out;
    }

    /** Paragraphs from plain page text (no article found): lines, very short lines joined, capped. */
    static List<String> paragraphs(String text, int maxChars) {
        List<String> out = new ArrayList<String>();
        if (text == null) {
            return out;
        }
        StringBuilder pending = new StringBuilder();
        int total = 0;
        for (String line : text.split("\n")) {
            String t = line.replaceAll("\\s+", " ").trim();
            if (t.isEmpty()) {
                continue;
            }
            boolean shortLine = t.length() < 40;
            if (pending.length() > 0 && (!shortLine || pending.length() >= 120)) {
                out.add(pending.toString());
                total += pending.length();
                pending.setLength(0);
                if (total >= maxChars) {
                    return out;
                }
            }
            if (pending.length() > 0) {
                char last = pending.charAt(pending.length() - 1);
                pending.append(".!?:;,".indexOf(last) >= 0 ? " " : ". ");
            }
            pending.append(t);
        }
        if (pending.length() > 0 && total < maxChars) {
            out.add(pending.toString());
        }
        return out;
    }

    private static void addClean(List<String> out, String s) {
        if (s == null) {
            return;
        }
        String t = s.replaceAll("\\s+", " ").trim();
        if (!t.isEmpty() && (out.isEmpty() || !out.get(out.size() - 1).equals(t))) {
            out.add(t);
        }
    }

    /** Page identity for "still the same page": no fragment. */
    static String pageKey(String url) {
        if (url == null) {
            return "";
        }
        int h = url.indexOf('#');
        return h >= 0 ? url.substring(0, h) : url;
    }

    static String rateLabel(float r) {
        String s = String.format(Locale.US, "%.2f", r);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s.replace('.', ',') + "×";
    }

    static final class ExtractedPage {
        final String lang;
        final List<String> items;

        ExtractedPage(String lang, List<String> items) {
            this.lang = lang != null ? lang : "";
            this.items = items != null ? items : new ArrayList<String>();
        }
    }

    /** Parses the result of {@link #EXTRACT_PAGE_JS} using {@link MiniJson} (works on JVM and Android). */
    static ExtractedPage parseExtractedPage(String rawJson) {
        Object parsed = MiniJson.parse(rawJson);
        if (parsed instanceof String) {
            parsed = MiniJson.parse((String) parsed);
        }
        if (!(parsed instanceof java.util.Map)) {
            return null;
        }
        java.util.Map<?, ?> m = (java.util.Map<?, ?>) parsed;
        Object ok = m.get("ok");
        if (!(ok instanceof Number) || ((Number) ok).intValue() != 1) {
            return null;
        }
        String lg = m.get("lang") instanceof String ? ((String) m.get("lang")).trim() : "";
        List<String> list = new ArrayList<String>();
        Object arr = m.get("items");
        if (arr instanceof List) {
            for (Object item : (List<?>) arr) {
                if (item instanceof String) {
                    String s = ((String) item).trim();
                    if (!s.isEmpty()) {
                        list.add(s);
                    }
                }
            }
        }
        return list.isEmpty() ? null : new ExtractedPage(lg, list);
    }

    /**
     * 1.2.1 F3: shared pure-JS whitespace-collapsing character-to-(TextNode, offset) mapper. Collapses all
     * HTML newlines, indentation and NBSPs identically during extraction and karaoke highlighting so every
     * character index {@code 0..L} maps to the exact DOM TextNode & raw character offset with zero drift.
     */
    static final String NORM_MAP_CORE_JS = "function __veloNormNodes(list){"
            + "var chars=[],ns=[],os=[],inWs=true,lastNonWs=-1;"
            + "for(var i=0;i<list.length;i++){var nd=list[i],v=nd&&nd.nodeValue||'';"
            + "for(var j=0;j<v.length;j++){var ch=v.charAt(j);"
            + "if(ch==='\\u200b'||ch==='\\ufeff')continue;"
            + "var ws=(ch<=' '||ch==='\\u00a0'||/\\s/.test(ch));"
            + "if(ws){if(!inWs){chars.push(' ');ns.push(nd);os.push(j);inWs=true;}}"
            + "else{chars.push(ch);ns.push(nd);os.push(j);inWs=false;lastNonWs=chars.length;}}}"
            + "if(lastNonWs>=0&&lastNonWs<chars.length){chars.length=lastNonWs;ns.length=lastNonWs;os.length=lastNonWs;}"
            + "else if(lastNonWs<0){chars.length=0;ns.length=0;os.length=0;}"
            + "return {text:chars.join(''),ns:ns,os:os};}"
            + "function __veloMapPos(m,idx,isEnd){"
            + "var L=m.ns.length;if(!L)return null;"
            + "if(!isEnd){var i=Math.max(0,Math.min(idx,L-1));return {n:m.ns[i],o:m.os[i]};}"
            + "if(idx<=0)return {n:m.ns[0],o:m.os[0]};"
            + "var k=Math.min(idx,L)-1;return {n:m.ns[k],o:m.os[k]+1};}";

    private static final String COLLECT_NODES_JS = "var __VELO_SKIP='nav,aside,footer,button,script,style,noscript,iframe,svg,select,textarea,input,[aria-hidden=\"true\"],[role=\"navigation\"],[role=\"complementary\"],.related,.share,.social,.comment,.comments,.ads,.advertisement,.banner,.breadcrumb,.tags,.box-tinlienquan,.list-news-subfolder,#__velo_vbar,#__velo_mini,#__velo_read_box,#__velo_read_wbox';"
            + "function __veloCollectNodes(rootEl){var out=[],tw=document.createTreeWalker(rootEl,4,null),nd;"
            + "while((nd=tw.nextNode())){var p=nd.parentElement;if(!p)continue;"
            + "try{if(p.closest&&p.closest(__VELO_SKIP))continue;}catch(e){}"
            + "out.push(nd);}return out;}";

    /**
     * 1.2.1 F3: extracts visible readable blocks directly from the live DOM and tags each block with
     * {@code data-velo-ri="0..N-1"} so paragraph index {@code idx} maps 1:1 to its exact live DOM element.
     * Never includes invisible {@code <meta>} tags.
     */
    static final String EXTRACT_PAGE_JS = "(function(){try{"
            + NORM_MAP_CORE_JS + COLLECT_NODES_JS
            + "var old=document.querySelectorAll('[data-velo-ri]');"
            + "for(var z=0;z<old.length;z++)old[z].removeAttribute('data-velo-ri');"
            + "function hidden(el){if(!el)return true;if(el.offsetParent!==null)return false;"
            + "try{var cs=getComputedStyle(el);if(cs.display==='none'||cs.visibility==='hidden'||+cs.opacity===0)return true;"
            + "var r=el.getBoundingClientRect();return r.width<4||r.height<4;}catch(e){return false;}}"
            + "function bad(el){try{return el.matches(__VELO_SKIP);}catch(e){return false;}}"
            + "function normTxt(el){return __veloNormNodes(__veloCollectNodes(el)).text;}"
            + "var KNOWN=['[itemprop=\"articleBody\"]','.fck_detail','.detail-content','.detail__content','.article-body','.article__body','.article-content','.content-detail','#main-detail','.singular-content','.post-content','.entry-content','.story-body','article','main'];"
            + "var root=null;for(var i=0;i<KNOWN.length&&!root;i++){var c=document.querySelectorAll(KNOWN[i]);"
            + "for(var j=0;j<c.length;j++){if(!hidden(c[j])&&normTxt(c[j]).length>=260){root=c[j];break;}}}"
            + "if(!root){var ps=document.getElementsByTagName('p'),sc=[],best=null,bs=0;"
            + "for(var k=0;k<ps.length;k++){if(hidden(ps[k]))continue;var L=normTxt(ps[k]).length;if(L<35)continue;"
            + "var a=ps[k].parentElement;for(var lv=0;a&&lv<2;lv++){var f=null;"
            + "for(var q=0;q<sc.length;q++){if(sc[q][0]===a){f=sc[q];break;}}"
            + "if(!f){f=[a,0];sc.push(f);}f[1]+=lv?L/2:L;if(f[1]>bs){bs=f[1];best=a;}a=a.parentElement;}}"
            + "root=best;}"
            + "var out=[],total=0,MAXC=120000,MAXB=900;"
            + "function accept(el,minLen){if(!el||out.length>=MAXB||total>=MAXC||bad(el)||hidden(el))return;"
            + "if(el.hasAttribute('data-velo-ri'))return;"
            + "var t=normTxt(el);if(!t||t.length<(minLen||1))return;"
            + "if(out.length&&out[out.length-1]===t)return;"
            + "el.setAttribute('data-velo-ri',String(out.length));out.push(t);total+=t.length;}"
            + "var h1=(root&&root.querySelector('h1'))||document.querySelector('h1');"
            + "if(h1&&!hidden(h1)&&(!root||!root.contains(h1)))accept(h1,4);"
            + "var SAPOS='.sapo,.detail-sapo,.singular-sapo,.article-sapo,.lead,.description,[data-role=\"sapo\"]';"
            + "var spEl=document.querySelector(SAPOS);"
            + "if(spEl&&!hidden(spEl)&&(!root||!root.contains(spEl)))accept(spEl,12);"
            + "var BLK=/^(P|DIV|H[1-6]|UL|OL|LI|BLOCKQUOTE|FIGURE|FIGCAPTION|TABLE|TBODY|TR|TD|SECTION|ARTICLE|PRE|HEADER|DL|DD|DT)$/;"
            + "function walk(n,allowShort){if(!n)return;var ch=n.children;"
            + "for(var w=0;w<ch.length;w++){if(out.length>=MAXB||total>=MAXC)return;"
            + "var el=ch[w],tg=el.tagName;if(bad(el)||hidden(el))continue;"
            + "if(/^H[1-6]$/.test(tg)){var ht=normTxt(el);if(ht&&ht.length<320)accept(el,2);continue;}"
            + "if(tg==='PICTURE'||tg==='FIGURE'){var fc=el.querySelector('figcaption');if(fc)accept(fc,6);continue;}"
            + "if(tg==='P'||tg==='BLOCKQUOTE'||tg==='PRE'||tg==='LI'||tg==='DD'||tg==='DT'||tg==='FIGCAPTION'){"
            + "accept(el,allowShort?2:4);continue;}"
            + "if(tg==='UL'||tg==='OL'||tg==='DL'||tg==='TABLE'||tg==='TBODY'||tg==='TR'){walk(el,allowShort);continue;}"
            + "var hasBlk=false,cc=el.children;for(var u=0;u<cc.length;u++){if(BLK.test(cc[u].tagName)){hasBlk=true;break;}}"
            + "if(hasBlk){walk(el,allowShort);continue;}"
            + "var t2=normTxt(el);if(allowShort?(t2.length>=12):(t2.length>=32||(t2.length>=14&&/[.!?:\\u2026]$/.test(t2))))accept(el,2);}}"
            + "if(root)walk(root,false);"
            + "if(out.length<2&&document.body){walk(document.body,true);}"
            + "return {ok:out.length>0?1:0,lang:(document.documentElement.getAttribute('lang')||''),items:out};"
            + "}catch(e){return {ok:0};}})()";

    static final String CLEAR_KARAOKE_JS = "(function(){if(window.__veloReadClear)window.__veloReadClear();"
            + "var old=document.querySelectorAll('[data-velo-ri]');"
            + "for(var i=0;i<old.length;i++)old[i].removeAttribute('data-velo-ri');})()";

    /**
     * 1.2.1 F3: installs the CSP-safe (zero innerHTML, zero DOM text mutation) karaoke engine on the webpage:
     * 1) CSS Custom Highlight API ({@code velo-read-sent} + {@code velo-read-word}),
     * 2) GPU-composited gliding active-word highlight pill {@code #__velo_read_wbox} synced at 60/120fps on scroll
     *    so the spoken word stands out crisply on every Android WebView and dark/light page,
     * 3) Smart line-aware auto-scroll that keeps the spoken word clear of the floating bottom bar.
     */
    static final String INSTALL_KARAOKE_JS = "(function(){try{var W=window,D=document;"
            + "if(W.__veloReadStep)return;"
            + NORM_MAP_CORE_JS + COLLECT_NODES_JS
            + "W.__veloReadUsrAt=0;W.__veloReadScrAt=0;W.__veloReadCurIdx=-1;W.__veloReadCurEl=null;W.__veloReadCurMap=null;"
            + "W.__veloReadSR=null;W.__veloReadWR=null;W.__veloReadRaf=0;"
            + "var onU=function(){W.__veloReadUsrAt=Date.now();};"
            + "W.addEventListener('touchstart',onU,{passive:true,capture:true});"
            + "W.addEventListener('wheel',onU,{passive:true,capture:true});"
            + "function paintBoxes(){"
            + "W.__veloReadRaf=0;"
            + "var wb=D.getElementById('__velo_read_wbox'),sb=D.getElementById('__velo_read_box');"
            + "var wr=W.__veloReadWR,sr=W.__veloReadSR;"
            + "if(wr){var rcs=wr.getClientRects(),rc=rcs&&rcs.length?rcs[0]:wr.getBoundingClientRect();"
            + "if(rc&&rc.width>0&&rc.height>0){if(!wb){wb=D.createElement('div');wb.id='__velo_read_wbox';"
            + "wb.style.cssText='position:fixed;left:0;top:0;pointer-events:none;z-index:2147483641;border-radius:4px;background:rgba(255,196,46,0.28);border-bottom:2.5px solid #FFB300;box-sizing:border-box;will-change:transform,width,height;transition:transform 45ms linear,width 45ms linear;';"
            + "(D.body||D.documentElement).appendChild(wb);}"
            + "wb.style.display='block';wb.style.width=Math.ceil(rc.width+4)+'px';wb.style.height=Math.ceil(rc.height+2)+'px';"
            + "wb.style.transform='translate3d('+Math.round(rc.left-2)+'px,'+Math.round(rc.top-1)+'px,0)';}"
            + "else if(wb)wb.style.display='none';}"
            + "else if(wb)wb.style.display='none';"
            + "if(sr&&!W.__veloHasCssHi){var srect=sr.getBoundingClientRect();"
            + "if(srect&&srect.width>0&&srect.height>0){if(!sb){sb=D.createElement('div');sb.id='__velo_read_box';"
            + "sb.style.cssText='position:fixed;left:0;top:0;pointer-events:none;z-index:2147483640;background:rgba(108,140,255,0.18);border-radius:5px;';"
            + "(D.body||D.documentElement).appendChild(sb);}"
            + "sb.style.display='block';sb.style.width=Math.ceil(srect.width+4)+'px';sb.style.height=Math.ceil(srect.height+2)+'px';"
            + "sb.style.transform='translate3d('+Math.round(srect.left-2)+'px,'+Math.round(srect.top-1)+'px,0)';}}"
            + "else if(sb)sb.style.display='none';}"
            + "W.addEventListener('scroll',function(){if((W.__veloReadWR||W.__veloReadSR)&&!W.__veloReadRaf){"
            + "W.__veloReadRaf=W.requestAnimationFrame(paintBoxes);}},{passive:true,capture:true});"
            + "W.__veloReadClear=function(){"
            + "W.__veloReadSR=null;W.__veloReadWR=null;W.__veloReadCurIdx=-1;W.__veloReadCurEl=null;W.__veloReadCurMap=null;"
            + "try{if(W.CSS&&CSS.highlights){CSS.highlights.delete('velo-read-sent');CSS.highlights.delete('velo-read-word');}}catch(e){}"
            + "var b1=D.getElementById('__velo_read_box');if(b1&&b1.parentNode)b1.parentNode.removeChild(b1);"
            + "var b2=D.getElementById('__velo_read_wbox');if(b2&&b2.parentNode)b2.parentNode.removeChild(b2);};"
            + "function mkR(m,a,b){if(!m||b<=a)return null;var p0=__veloMapPos(m,a,false),p1=__veloMapPos(m,b,true);"
            + "if(!p0||!p1)return null;try{var r=D.createRange();r.setStart(p0.n,p0.o);r.setEnd(p1.n,p1.o);return r;}catch(e){return null;}}"
            + "W.__veloReadStep=function(idx,s0,s1,w0,w1,wOn,sm,pr){"
            + "if(!D.getElementById('__velo_karaoke_css')){var st=D.createElement('style');st.id='__velo_karaoke_css';"
            + "st.textContent='::highlight(velo-read-sent){background-color:rgba(108,140,255,0.22);}'+"
            + "'::highlight(velo-read-word){background-color:rgba(255,196,46,0.48);}';(D.head||D.documentElement).appendChild(st);}"
            + "var el=(W.__veloReadCurIdx===idx&&W.__veloReadCurEl&&W.__veloReadCurEl.isConnected)?W.__veloReadCurEl:null;"
            + "var mp=el?W.__veloReadCurMap:null;"
            + "if(!el||!mp){el=D.querySelector('[data-velo-ri=\"'+idx+'\"]');"
            + "if(!el&&pr){var cs=D.querySelectorAll('h1,h2,h3,h4,h5,h6,p,blockquote,li,figcaption,td,dd,dt,pre,div');"
            + "for(var ci=0;ci<cs.length;ci++){var ce=cs[ci];if(!ce||!ce.offsetParent)continue;"
            + "var cm=__veloNormNodes(__veloCollectNodes(ce));if(cm.text.indexOf(pr)>=0){el=ce;mp=cm;ce.setAttribute('data-velo-ri',String(idx));break;}}}"
            + "if(el&&!mp)mp=__veloNormNodes(__veloCollectNodes(el));"
            + "if(el&&mp){W.__veloReadCurIdx=idx;W.__veloReadCurEl=el;W.__veloReadCurMap=mp;}}"
            + "if(!el||!mp||!mp.ns.length)return;"
            + "var sr=mkR(mp,s0,s1);if(!sr)return;"
            + "var wr=(wOn&&w1>w0)?mkR(mp,w0,w1):null;"
            + "W.__veloReadSR=sr;W.__veloReadWR=wr;"
            + "var hiOk=false;try{if(W.CSS&&CSS.highlights&&W.Highlight){"
            + "CSS.highlights.set('velo-read-sent',new Highlight(sr));"
            + "if(wr)CSS.highlights.set('velo-read-word',new Highlight(wr));else CSS.highlights.delete('velo-read-word');"
            + "hiOk=true;}}catch(e){}"
            + "W.__veloHasCssHi=hiOk;"
            + "paintBoxes();"
            + "var focusR=wr||sr,rcs=focusR.getClientRects(),rct=rcs&&rcs.length?rcs[0]:focusR.getBoundingClientRect();"
            + "var now=Date.now();"
            + "if(rct&&rct.height>0&&now-W.__veloReadUsrAt>2800&&now-W.__veloReadScrAt>360){"
            + "var vh=W.innerHeight||600;"
            + "if(rct.top<vh*0.16||rct.bottom>Math.max(vh*0.56,vh-168)){"
            + "W.__veloReadScrAt=now;W.scrollBy({top:rct.top-vh*0.30,behavior:sm?'smooth':'auto'});}}"
            + "};}catch(e){}})()";

    /** 1.2.1 F3: compact ~45-byte per-word step call evaluated on the live WebView. */
    static String stepKaraokeJs(int itemIndex, int sentStart, int sentEnd, int wordStart, int wordEnd,
                                boolean showWord, boolean smoothScroll) {
        return stepKaraokeJs(itemIndex, sentStart, sentEnd, wordStart, wordEnd, showWord, smoothScroll, null);
    }

    static String stepKaraokeJs(int itemIndex, int sentStart, int sentEnd, int wordStart, int wordEnd,
                                boolean showWord, boolean smoothScroll, String fallbackProbe) {
        String prArg = "";
        if (fallbackProbe != null && !fallbackProbe.isEmpty()) {
            String esc = fallbackProbe.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ").replace("\r", " ");
            prArg = ",'" + esc + "'";
        }
        return "if(window.__veloReadStep)window.__veloReadStep(" + itemIndex + "," + sentStart + "," + sentEnd
                + "," + wordStart + "," + wordEnd + "," + (showWord ? "true" : "false") + ","
                + (smoothScroll ? "true" : "false") + prArg + ");";
    }

    private void installKaraokeOnPage() {
        WebView wv = tabKey != null ? host.webViewOf(tabKey) : null;
        if (wv != null) {
            wv.evaluateJavascript(INSTALL_KARAOKE_JS, null);
        }
    }

    private void evalKaraokeOnPage(int index, int sentStart, int sentEnd, int wordStart, int wordEnd) {
        if (index < 0 || index >= items.size()) {
            return;
        }
        String para = items.get(index);
        int s0 = Math.max(0, Math.min(sentStart, para.length()));
        int s1 = Math.max(s0, Math.min(sentEnd, para.length()));
        if (s1 <= s0) {
            return;
        }
        int w0 = Math.max(s0, Math.min(wordStart, s1));
        int w1 = Math.max(w0, Math.min(wordEnd, s1));
        int mode = VeloMotion.mode(act);
        boolean showWord = mode == VeloMotion.MODE_FULL;
        updateBarKaraoke(para, s0, s1, w0, w1, showWord);
        if (!active || !host.isFrontTab(tabKey)) {
            return;
        }
        WebView wv = host.webViewOf(tabKey);
        if (wv == null) {
            return;
        }
        if (index != lastScrollItem) {
            lastScrollItem = index;
            String probe = para.length() > 28 ? para.substring(0, 28) : para;
            // Ensure engine is present even if page scripts refreshed window state
            wv.evaluateJavascript(INSTALL_KARAOKE_JS + ";" + stepKaraokeJs(
                    index, s0, s1, w0, w1, showWord, mode != VeloMotion.MODE_OFF, probe), null);
        } else {
            wv.evaluateJavascript(stepKaraokeJs(
                    index, s0, s1, w0, w1, showWord, mode != VeloMotion.MODE_OFF), null);
        }
    }

    private void updateBarKaraoke(String para, int s0, int s1, int w0, int w1, boolean showWord) {
        if (bar == null || sub == null) {
            return;
        }
        if (headingTv != null) {
            headingTv.setText("Đọc to trang · " + (current + 1) + "/" + items.size());
        }
        // Keep a sliding window around the spoken word so the floating bar also mirrors the exact word live
        int winHalf = 22;
        int center = w1 > w0 ? (w0 + w1) / 2 : s0;
        int v0 = Math.max(s0, center - winHalf);
        while (v0 > s0 && !Character.isWhitespace(para.charAt(v0))) {
            v0--;
        }
        if (v0 > s0) {
            v0++;
        }
        int v1 = Math.min(s1, v0 + 52);
        String prefix = v0 > s0 ? "\u2026" : "";
        String slice = prefix + para.substring(v0, v1);
        if (showWord && w1 > w0 && w0 >= v0 && w0 < v1) {
            int hs = prefix.length() + (w0 - v0);
            int he = Math.min(slice.length(), prefix.length() + (w1 - v0));
            SpannableString sp = new SpannableString(slice);
            int accent = VeloTheme.accent(act, barIncognito);
            sp.setSpan(new BackgroundColorSpan(VeloTheme.accentSoft(act, barIncognito)),
                    hs, he, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sp.setSpan(new ForegroundColorSpan(accent), hs, he, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sub.setText(sp);
        } else {
            sub.setText(slice);
        }
    }

    private void clearPageKaraoke() {
        WebView wv = tabKey != null ? host.webViewOf(tabKey) : null;
        if (wv != null) {
            wv.evaluateJavascript(CLEAR_KARAOKE_JS, null);
        }
    }

    // ------------------------------------------------------------------ control

    /** Starts reading {@code paragraphs} of the page {@code url} in tab {@code key}. */
    void start(Object key, String url, List<String> paragraphs, String pageLang, boolean incognito,
               boolean sensitive) {
        if (paragraphs == null || paragraphs.isEmpty()) {
            Toast.makeText(act, "Trang này không có nội dung để đọc", Toast.LENGTH_SHORT).show();
            return;
        }
        stop();
        items = paragraphs;
        lang = pageLang == null ? "" : pageLang;
        tabKey = key;
        pageUrl = url != null ? url : "";
        pageKey = pageKey(url);
        neuralAllowed = !incognito && !sensitive;
        current = 0;
        accumulatedPlayMs = 0L;
        playStartedElapsedMs = SystemClock.elapsedRealtime();
        lastScrollItem = -1;
        lastScrollSentStart = -1;
        barIncognito = incognito;
        active = true;
        installKaraokeOnPage();
        showBar(incognito);
        speakFrom(0);
        syncTabVisibility();
    }

    private void speakFrom(int idx) {
        current = Math.max(0, Math.min(idx, items.size() - 1));
        int voice = VeloConfig.getSpeechVoice(act);
        boolean neural = neuralAllowed && voice != VeloConfig.SPEECH_VOICE_SYSTEM;
        updateBar();
        act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        speech().speak(items, current, lang, voice == VeloConfig.SPEECH_VOICE_MALE, RATES[rateIdx],
                neural, neuralAllowed);
        if (playStartedElapsedMs == 0L) {
            playStartedElapsedMs = SystemClock.elapsedRealtime();
        }
        setPlayIcon(true);
        host.onReaderStateChanged();
    }

    /**
     * 1.2.1 F2: called when tabs switch or a page loads. Stops ONLY when the reading tab was closed or
     * navigated to a different page; switching to another tab hides the full bar and hands control to the
     * dynamic background-media island while keeping the voice playing.
     */
    void checkStillOnPage() {
        if (!active) {
            return;
        }
        String now = host.currentUrlOf(tabKey);
        if (now == null || !pageKey.equals(pageKey(now))) {
            stop();
            return;
        }
        syncTabVisibility();
    }

    void syncTabVisibility() {
        if (!active) {
            return;
        }
        boolean front = host.isFrontTab(tabKey);
        if (bar != null) {
            bar.setVisibility(front ? View.VISIBLE : View.GONE);
        }
        if (speech != null) {
            speech.setKaraokeEnabled(front);
        }
        host.onReaderStateChanged();
    }

    void stepParagraph(int delta) {
        if (!active || items.isEmpty()) {
            return;
        }
        int next = Math.max(0, Math.min(items.size() - 1, current + delta));
        speakFrom(next);
    }

    void cycleRate() {
        if (!active) {
            return;
        }
        rateIdx = (rateIdx + 1) % RATES.length;
        speakFrom(current);
    }

    void stop() {
        clearPageKaraoke();
        if (speech != null) {
            speech.stop();
        }
        boolean wasActive = active;
        active = false;
        playStartedElapsedMs = 0L;
        accumulatedPlayMs = 0L;
        act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (bar != null) {
            parent.removeView(bar);
            bar = null;
        }
        if (wasActive) {
            host.onReaderStateChanged();
        }
    }

    void release() {
        stop();
        if (speech != null) {
            speech.release();
            speech = null;
        }
    }

    private VeloSpeech speech() {
        if (speech == null) {
            speech = new VeloSpeech(act, new VeloSpeech.Listener() {
                @Override
                public void onItemStart(int index) {
                    if (!active) {
                        return;
                    }
                    current = index;
                    updateBar();
                    checkStillOnPage();
                }

                @Override
                public void onProgress(int index, int sentStart, int sentEnd, int wordStart, int wordEnd) {
                    if (!active) {
                        return;
                    }
                    current = index;
                    evalKaraokeOnPage(index, sentStart, sentEnd, wordStart, wordEnd);
                }

                @Override
                public void onFinished() {
                    if (active) {
                        stop();
                    }
                }

                @Override
                public void onNotice(String message) {
                    if (active && !act.isFinishing()) {
                        Toast.makeText(act, message, Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        return speech;
    }

    // ------------------------------------------------------------------ bar

    private void showBar(boolean incognito) {
        boolean dark = VeloTheme.isDark(act, incognito);
        int ink = VeloTheme.textPrimary(act, incognito);
        int ink2 = VeloTheme.textSecondary(act, incognito);
        int accent = VeloTheme.accent(act, incognito);

        bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(6), dp(6));
        GradientDrawable bg = VeloTheme.rounded(act, VeloTheme.surfaceElevated(act, incognito), 26f, dp(1),
                VeloTheme.divider(act, incognito));
        bar.setBackground(bg);
        bar.setElevation(dp(8));
        bar.setClickable(true); // touches on the bar never reach the page

        playBtn = new ImageView(act);
        playBtn.setScaleType(ImageView.ScaleType.CENTER);
        playBtn.setBackground(VeloTheme.rounded(act, accent, 20f, 0, 0));
        playBtn.setContentDescription("Tạm dừng hoặc đọc tiếp");
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePause();
            }
        });
        bar.addView(playBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(10), 0, dp(6), 0);
        headingTv = VeloTheme.text(act, "Đọc to trang", 13.5f, ink, true);
        headingTv.setSingleLine(true);
        headingTv.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(headingTv);
        sub = VeloTheme.text(act, "", 12f, ink2, false);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(sub);
        bar.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        speedChip = chip(accent, dark);
        speedChip.setContentDescription("Tốc độ đọc");
        speedChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rateIdx = (rateIdx + 1) % RATES.length;
                speakFrom(current);
            }
        });
        bar.addView(speedChip);

        voiceChip = chip(accent, dark);
        voiceChip.setContentDescription("Đổi giọng đọc");
        voiceChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = VeloConfig.getSpeechVoice(act);
                int next = cur == VeloConfig.SPEECH_VOICE_FEMALE ? VeloConfig.SPEECH_VOICE_MALE
                        : cur == VeloConfig.SPEECH_VOICE_MALE ? VeloConfig.SPEECH_VOICE_SYSTEM
                        : VeloConfig.SPEECH_VOICE_FEMALE;
                if (!neuralAllowed) {
                    Toast.makeText(act, "Trang này đọc bằng giọng Google ngoại tuyến để giữ riêng tư", Toast.LENGTH_SHORT).show();
                    return;
                }
                VeloConfig.setSpeechVoice(act, next);
                speakFrom(current);
            }
        });
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(6);
        bar.addView(voiceChip, vlp);

        ImageView close = new ImageView(act);
        close.setScaleType(ImageView.ScaleType.CENTER);
        close.setImageDrawable(VeloIcons.stroke(act, VeloIcons.CLOSE, 18, ink2));
        close.setContentDescription("Dừng đọc");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stop();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(38), dp(38));
        clp.leftMargin = dp(2);
        bar.addView(close, clp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = dp(12);
        lp.rightMargin = dp(12);
        int hostClear = host != null ? host.bottomClearancePx() : 0;
        lp.bottomMargin = Math.max(dp(72), hostClear + dp(12));
        parent.addView(bar, lp);
        bar.setAlpha(0f);
        bar.setTranslationY(dp(16));
        bar.animate().alpha(1f).translationY(0f).setDuration(180L).start();
    }

    void syncBottomClearance() {
        if (bar != null && bar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bar.getLayoutParams();
            int hostClear = host != null ? host.bottomClearancePx() : 0;
            int want = Math.max(dp(72), hostClear + dp(12));
            if (lp.bottomMargin != want) {
                lp.bottomMargin = want;
                bar.setLayoutParams(lp);
            }
        }
    }

    private TextView chip(int accent, boolean dark) {
        TextView c = VeloTheme.text(act, "", 12.5f, accent, true);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(10), dp(6), dp(10), dp(6));
        c.setBackground(VeloTheme.rounded(act, VeloTheme.accentSoft(act, barIncognito), 99f, 0, 0));
        return c;
    }

    void togglePause() {
        if (speech == null) {
            return;
        }
        if (speech.isPaused()) {
            speech.resume();
            playStartedElapsedMs = SystemClock.elapsedRealtime();
            act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setPlayIcon(true);
        } else {
            if (playStartedElapsedMs > 0L) {
                accumulatedPlayMs += Math.max(0L, SystemClock.elapsedRealtime() - playStartedElapsedMs);
                playStartedElapsedMs = 0L;
            }
            speech.pause();
            act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setPlayIcon(false);
        }
        host.onReaderStateChanged();
    }

    private void setPlayIcon(boolean playing) {
        if (playBtn != null) {
            int iconColor = VeloTheme.isDark(act, barIncognito) ? BarChip.HERO_ICON_DARK : 0xFFFFFFFF;
            playBtn.setImageDrawable(VeloIcons.stroke(act, playing ? VeloIcons.PAUSE : VeloIcons.PLAY, 20,
                    iconColor));
        }
    }

    private void updateBar() {
        if (bar == null) {
            return;
        }
        int voice = VeloConfig.getSpeechVoice(act);
        boolean neural = neuralAllowed && voice != VeloConfig.SPEECH_VOICE_SYSTEM;
        String who;
        if (!neuralAllowed || (speech != null && speech.isUsingSystemVoice())) {
            who = "giọng Google ngoại tuyến";
        } else if (neural && speech != null && speech.isUsingGemini()) {
            who = voice == VeloConfig.SPEECH_VOICE_MALE ? "giọng nam" : "giọng nữ";
        } else if (neural && VeloGeminiTts.available(act) && (speech == null || !speech.isUsingGoogleFree())) {
            who = voice == VeloConfig.SPEECH_VOICE_MALE ? "giọng nam" : "giọng nữ";
        } else {
            who = "Google TTS miễn phí";
        }
        if (headingTv != null) {
            headingTv.setText("Đọc to trang · " + (current + 1) + "/" + items.size());
        }
        sub.setText(who);
        speedChip.setText(rateLabel(RATES[rateIdx]));
        voiceChip.setText(!neural ? "Google" : voice == VeloConfig.SPEECH_VOICE_MALE ? "Giọng nam" : "Giọng nữ");
    }

    private int dp(float v) {
        return VeloTheme.dp(act, v);
    }
}

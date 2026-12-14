package com.netease.cloudmusic;

import android.app.Activity;
import android.content.Intent;
import android.text.TextUtils;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Reader view: a small read-only DOM pass (no innerHTML, nothing on the page is changed) finds the main
 * article, returns its headings / paragraphs / quotes / list items / images, and a native screen shows them
 * in a clean layout with text-to-speech.
 */
public final class VeloReader {

    /** Minimum readable characters for the page to count as an article. */
    public static final int MIN_CHARS = 300;

    public static final class Block {
        /** h = heading, p = paragraph, q = quote, l = list item, c = caption, i = image URL. */
        public final char type;
        public final String text;

        public Block(char type, String text) {
            this.type = type;
            this.text = text;
        }

        public boolean isText() {
            return type != 'i';
        }
    }

    public static final class Article {
        public String title = "";
        public String site = "";
        public String author = "";
        public String lead = "";
        public String url = "";
        public String lang = "";
        public String userAgent = "";
        public final List<Block> blocks = new ArrayList<Block>();

        public int textChars() {
            int n = lead.length();
            for (Block b : blocks) {
                if (b.isText()) {
                    n += b.text.length();
                }
            }
            return n;
        }
    }

    private static Article pending;

    private VeloReader() {
    }

    /** Hands the article to the reader screen of this process. */
    public static void open(Activity from, Article a, boolean incognito) {
        pending = a;
        Intent i = new Intent(from, incognito ? VeloIncognitoReaderActivity.class : VeloReaderActivity.class);
        VeloMotion.startActivity(from, i);
    }

    static Article takePending() {
        Article a = pending;
        pending = null;
        return a;
    }

    /** Parses the JSON the extraction script returns (null when it found nothing). */
    public static Article parse(String json) {
        if (TextUtils.isEmpty(json) || "null".equals(json)) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(json);
            if (o.optInt("ok", 0) != 1) {
                return null;
            }
            Article a = new Article();
            a.title = o.optString("t", "").trim();
            a.site = o.optString("s", "").trim();
            a.author = o.optString("a", "").trim();
            a.lead = o.optString("d", "").trim();
            a.url = o.optString("u", "");
            a.lang = o.optString("lang", "");
            JSONArray b = o.optJSONArray("b");
            if (b != null) {
                for (int i = 0; i < b.length(); i++) {
                    JSONArray e = b.optJSONArray(i);
                    if (e == null || e.length() < 2) {
                        continue;
                    }
                    String t = e.optString(0, "");
                    String v = e.optString(1, "").trim();
                    if (t.length() == 1 && !v.isEmpty()) {
                        a.blocks.add(new Block(t.charAt(0), v));
                    }
                }
            }
            return a;
        } catch (Exception e) {
            VeloLog.w("VeloReader", "bad article json", e);
            return null;
        }
    }

    private static final java.util.Set<String> DOT_ABBREVS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "pgs", "gs", "ts", "ths", "bs", "ks", "cn", "tp", "ths", "ths", "q", "p", "tx", "tt",
            "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "no", "fig", "vol", "al", "etc", "v"));

    private static final String[] CLAUSE_CONJUNCTIONS = {
            "tuy nhiên ", "nhưng ", "bởi vì ", "cho nên ", "do đó ", "đồng thời ", "cùng với ", "trong khi ",
            "mà ", "vì ", "nên ", "để ", "khi ", "nếu ", "hoặc ", "hay ", "và ",
            "however ", "because ", "although ", "while ", "which ", "that ", "but ", "and ", "or "
    };

    /** Splits long text for the speech engine at true sentence, clause, or conjunction boundaries (lossless). */
    public static List<String> speechChunks(String text, int max) {
        List<String> out = new ArrayList<String>();
        if (text == null) {
            return out;
        }
        String rest = text.trim();
        while (rest.length() > max) {
            int cut = findSpeechCut(rest, max);
            out.add(rest.substring(0, cut).trim());
            rest = rest.substring(cut).trim();
        }
        if (!rest.isEmpty()) {
            out.add(rest);
        }
        return out;
    }

    private static int findSpeechCut(String rest, int max) {
        int min = Math.max(1, max * 2 / 5);
        // 1. True sentence end (. ! ? … or newline), skipping abbreviations & numbers like PGS.TS. / TP.HCM / 1.500.000
        for (int i = max; i > min; i--) {
            char c = rest.charAt(i - 1);
            if (c == '\n') {
                return i;
            }
            if ((c == '!' || c == '?' || c == '\u2026') && isSpaceOrQuoteBeforeSpace(rest, i)) {
                return i;
            }
            if (c == '.' && isTrueSentencePeriod(rest, i - 1)) {
                return i;
            }
        }
        // 2. Clause punctuation (; : , spaced dash, closing paren) so speech pauses at natural breath points
        for (int i = max; i > min; i--) {
            char c = rest.charAt(i - 1);
            if ((c == ';' || c == ':' || c == ',') && isSpaceOrQuoteBeforeSpace(rest, i)) {
                return i;
            }
            if (c == ')' && i < rest.length() && Character.isWhitespace(rest.charAt(i))) {
                return i;
            }
            if ((c == '-' || c == '\u2013' || c == '\u2014') && i >= 2
                    && Character.isWhitespace(rest.charAt(i - 2))
                    && i < rest.length() && Character.isWhitespace(rest.charAt(i))) {
                return i;
            }
        }
        // 3. Before a clause conjunction ("nhưng", "đồng thời", "vì", "để", "because", ...)
        int conjMin = Math.max(1, max / 2);
        String lower = rest.substring(0, Math.min(rest.length(), max + 16)).toLowerCase(java.util.Locale.ROOT);
        for (int i = max; i > conjMin; i--) {
            if (Character.isWhitespace(rest.charAt(i - 1)) && i < lower.length()) {
                for (String cj : CLAUSE_CONJUNCTIONS) {
                    if (lower.startsWith(cj, i)) {
                        return i - 1;
                    }
                }
            }
        }
        // 4. Word space fallback
        int cut = rest.lastIndexOf(' ', max);
        return cut <= max / 3 ? max : cut;
    }

    private static boolean isSpaceOrQuoteBeforeSpace(String s, int afterIdx) {
        int j = afterIdx;
        while (j < s.length()) {
            char ch = s.charAt(j);
            if (ch == '"' || ch == '\'' || ch == '\u201D' || ch == '\u2019' || ch == ')' || ch == ']') {
                j++;
            } else {
                break;
            }
        }
        return j >= s.length() || Character.isWhitespace(s.charAt(j));
    }

    static boolean isTrueSentencePeriod(String s, int dotIdx) {
        if (dotIdx <= 0 || dotIdx >= s.length() || s.charAt(dotIdx) != '.') {
            return false;
        }
        if (dotIdx + 1 < s.length() && s.charAt(dotIdx + 1) == '.') {
            return false; // inside "..."
        }
        if (!isSpaceOrQuoteBeforeSpace(s, dotIdx + 1)) {
            return false; // inside TP.HCM, 1.500.000, vnexpress.net, v.v.
        }
        int end = dotIdx;
        int start = end;
        while (start > 0 && Character.isLetter(s.charAt(start - 1))) {
            start--;
        }
        if (start == end) {
            return Character.isDigit(s.charAt(dotIdx - 1));
        }
        String word = s.substring(start, end);
        if (word.length() == 1 && Character.isUpperCase(word.charAt(0))) {
            return false; // middle initial "Nguyễn Văn A." or "Q."
        }
        if (start > 0 && s.charAt(start - 1) == '.') {
            return false; // compound title like "PGS.TS." or "GS.TS."
        }
        return !DOT_ABBREVS.contains(word.toLowerCase(java.util.Locale.ROOT));
    }

    static final String EXTRACT_JS = "(function(){try{"
            + "var MAXC=200000,MAXB=1500,out=[],total=0,seen={};"
            + "function txt(el){return (el.textContent||'').replace(/\\s+/g,' ').trim();}"
            + "function meta(sel){var m=document.querySelector(sel);return m?(m.getAttribute('content')||'').trim():'';}"
            + "var SKIP='nav,aside,footer,button,script,style,noscript,iframe,svg,select,textarea,input,[aria-hidden=\"true\"],[role=\"navigation\"],[role=\"complementary\"],"
            + ".related,.share,.social,.comment,.comments,.ads,.advertisement,.banner,.breadcrumb,.tags,.box-tinlienquan,.list-news-subfolder,#__velo_vbar,#__velo_mini';"
            + "function hidden(el){if(el.offsetParent!==null)return false;try{var cs=getComputedStyle(el);return cs.display==='none'||cs.visibility==='hidden';}catch(e){return false;}}"
            + "function bad(el){try{return el.matches(SKIP);}catch(e){return false;}}"
            + "function len(el){return txt(el).length;}"
            + "var KNOWN=['[itemprop=\"articleBody\"]','.fck_detail','.detail-content','.detail__content','.article-body','.article__body','.article-content','.content-detail',"
            + "'#main-detail','.singular-content','.post-content','.entry-content','.story-body','article','main'];"
            + "var root=null;for(var i=0;i<KNOWN.length&&!root;i++){var c=document.querySelectorAll(KNOWN[i]);"
            + "for(var j=0;j<c.length;j++){if(len(c[j])>=500&&!hidden(c[j])){root=c[j];break;}}}"
            + "if(!root){var ps=document.getElementsByTagName('p'),sc=[],best=null,bs=0;"
            + "for(var k=0;k<ps.length;k++){var L=len(ps[k]);if(L<40)continue;var a=ps[k].parentElement;"
            + "for(var lv=0;a&&lv<2;lv++){var f=null;for(var q=0;q<sc.length;q++){if(sc[q][0]===a){f=sc[q];break;}}"
            + "if(!f){f=[a,0];sc.push(f);}f[1]+=lv?L/2:L;if(f[1]>bs){bs=f[1];best=a;}a=a.parentElement;}}"
            + "root=best;}"
            + "if(!root)return {ok:0};"
            + "var h1=root.querySelector('h1')||document.querySelector('h1');"
            + "var title=(h1&&txt(h1))||meta('meta[property=\"og:title\"]')||document.title||'';"
            + "function push(t,v){if(out.length>=MAXB||total>=MAXC||!v)return;if(t==='h'&&v===title)return;"
            + "if(out.length&&out[out.length-1][1]===v)return;total+=v.length;out.push([t,v]);}"
            + "function img(el){var s=el.getAttribute('data-src')||el.getAttribute('data-original')||el.getAttribute('data-lazy-src')||el.currentSrc||el.src||'';"
            + "if(!s||/^data:/i.test(s)){var ss=el.getAttribute('data-srcset')||el.getAttribute('srcset')||'';if(ss){s=ss.split(',').pop().trim().split(' ')[0];}}"
            + "if(!s||/^data:/i.test(s))return;try{s=new URL(s,location.href).href;}catch(e){return;}if(!/^https?:/i.test(s)||seen[s])return;"
            + "var w=el.naturalWidth||parseInt(el.getAttribute('width')||'0',10)||0;if(w&&w<120)return;"
            + "var r=el.getBoundingClientRect();if(r.width&&r.width<100)return;seen[s]=1;push('i',s);}"
            + "var BLK=/^(P|DIV|H[1-6]|UL|OL|BLOCKQUOTE|FIGURE|TABLE|TBODY|TR|TD|SECTION|ARTICLE|IMG|PICTURE|PRE|HEADER|DL)$/;"
            + "function walk(n){var ch=n.children;for(var i=0;i<ch.length;i++){if(out.length>=MAXB||total>=MAXC)return;"
            + "var el=ch[i],tg=el.tagName;if(bad(el)||hidden(el))continue;"
            + "if(/^H[1-6]$/.test(tg)){var t=txt(el);if(t&&t.length<300)push('h',t);continue;}"
            + "if(tg==='IMG'){img(el);continue;}"
            + "if(tg==='PICTURE'||tg==='FIGURE'){var im=el.querySelector('img');if(im)img(im);var fc=el.querySelector('figcaption');if(fc)push('c',txt(fc));continue;}"
            + "if(tg==='P'||tg==='BLOCKQUOTE'||tg==='PRE'||tg==='LI'||tg==='DD'||tg==='DT'){"
            + "var ims=el.getElementsByTagName('img');for(var k=0;k<ims.length;k++)img(ims[k]);"
            + "push(tg==='BLOCKQUOTE'?'q':(tg==='LI'?'l':'p'),txt(el));continue;}"
            + "if(tg==='UL'||tg==='OL'||tg==='DL'){walk(el);continue;}"
            + "var hasBlock=false,cc=el.children;for(var j=0;j<cc.length;j++){if(BLK.test(cc[j].tagName)){hasBlock=true;break;}}"
            + "if(hasBlock){walk(el);continue;}"
            + "var ims2=el.getElementsByTagName('img');for(var m=0;m<ims2.length;m++)img(ims2[m]);"
            + "var t2=txt(el);if(t2.length>=60||(t2.length>=20&&/[.!?:…]$/.test(t2)))push('p',t2);}}"
            + "walk(root);"
            + "var desc=meta('meta[property=\"og:description\"]')||meta('meta[name=\"description\"]');"
            + "var body=txt(root);if(desc&&body.indexOf(desc.slice(0,40))>=0)desc='';"
            + "var au=meta('meta[name=\"author\"]')||meta('meta[property=\"article:author\"]');if(/^https?:/i.test(au))au='';"
            + "return {ok:1,t:title,s:meta('meta[property=\"og:site_name\"]')||location.hostname,a:au,d:desc,u:location.href,"
            + "lang:(document.documentElement.getAttribute('lang')||''),b:out};"
            + "}catch(e){return {ok:0};}})();";
}

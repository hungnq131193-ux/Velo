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

    /** Splits long text for the speech engine (limit ~4000 chars) at sentence or word boundaries. */
    public static List<String> speechChunks(String text, int max) {
        List<String> out = new ArrayList<String>();
        if (text == null) {
            return out;
        }
        String rest = text.trim();
        while (rest.length() > max) {
            int cut = -1;
            for (int i = max; i > max / 2; i--) {
                char c = rest.charAt(i - 1);
                if (c == '.' || c == '!' || c == '?' || c == ';' || c == '…') {
                    cut = i;
                    break;
                }
            }
            if (cut < 0) {
                cut = rest.lastIndexOf(' ', max);
                if (cut <= max / 2) {
                    cut = max;
                }
            }
            out.add(rest.substring(0, cut).trim());
            rest = rest.substring(cut).trim();
        }
        if (!rest.isEmpty()) {
            out.add(rest);
        }
        return out;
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

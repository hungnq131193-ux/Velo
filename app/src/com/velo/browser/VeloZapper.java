package com.velo.browser;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Element zapper: the user taps an annoying box on the page, widens/narrows the pick, and hides it. The
 * pick is turned into a CSS selector and stored as a site cosmetic rule ({@code host##selector}) in the
 * Shields custom rules, so it is hidden from the first frame on later visits and can be edited or removed
 * under Chặn quảng cáo › Quy tắc riêng. In incognito the rule is not stored.
 *
 * (1.4.1) While the picker is on, taps are taken by the app and never reach the page: an advert above a tap
 * catcher inside the page, or a script listening on the whole window, used to get the tap and open its link.
 * Drags still scroll the page. The page side only draws the highlight (no innerHTML); the controls are native.
 */
public final class VeloZapper {

    public interface Listener {
        /** A rule was stored; {@code undo} removes it again. */
        void onRuleSaved(String rule, Runnable undo);

        void onZapperClosed();
    }

    private final Activity act;
    private final FrameLayout host;
    private final WebView webView;
    private final String pageUrl;
    private final boolean incognito;
    private final Listener listener;
    private LinearLayout bar;
    private boolean active;

    private VeloZapper(Activity act, FrameLayout host, WebView wv, String pageUrl, boolean incognito, Listener l) {
        this.act = act;
        this.host = host;
        this.webView = wv;
        this.pageUrl = pageUrl;
        this.incognito = incognito;
        this.listener = l;
    }

    public static VeloZapper start(Activity act, FrameLayout host, WebView wv, String pageUrl,
                                   boolean incognito, Listener l) {
        VeloZapper z = new VeloZapper(act, host, wv, pageUrl, incognito, l);
        z.begin();
        return z;
    }

    public boolean isActive() {
        return active;
    }

    public WebView webView() {
        return webView;
    }

    // ---------------------------------------------------------------- pure helpers (unit-tested)

    /** Host the rule is stored for: the page host without a leading "www.", or "" when there is none. */
    public static String ruleHost(String pageUrl) {
        String h = UrlClassifier.extractHost(pageUrl);
        if (h == null) {
            return "";
        }
        h = h.toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("www.")) {
            h = h.substring(4);
        }
        return h.indexOf('.') > 0 ? h : "";
    }

    /** The cosmetic rule line, or null when the selector would be rejected by the rule parser. */
    public static String buildRule(String host, String selector) {
        if (host == null || host.isEmpty() || selector == null) {
            return null;
        }
        String sel = selector.trim();
        if (sel.isEmpty() || sel.indexOf('\n') >= 0 || sel.indexOf('\r') >= 0
                || !ShieldsMatcher.isStandardCssSelector(sel)) {
            return null;
        }
        return host + "##" + sel;
    }

    /** Custom rules text with {@code rule} appended once (keeps the user's own lines untouched). */
    public static String appendRule(String rules, String rule) {
        String base = rules != null ? rules : "";
        for (String line : base.split("\n")) {
            if (line.trim().equals(rule)) {
                return base;
            }
        }
        if (!base.isEmpty() && !base.endsWith("\n")) {
            base += "\n";
        }
        return base + rule + "\n";
    }

    /** Custom rules text without the first line equal to {@code rule}. */
    public static String removeRule(String rules, String rule) {
        if (rules == null) {
            return "";
        }
        String[] lines = rules.split("\n", -1);
        StringBuilder sb = new StringBuilder(rules.length());
        boolean removed = false;
        for (int i = 0; i < lines.length; i++) {
            if (!removed && lines[i].trim().equals(rule)) {
                removed = true;
                continue;
            }
            sb.append(lines[i]);
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    static final String PICKER_JS = "(function(){if(window.__veloZap)return 'on';var Z={el:null,stack:[]};"
            + "var FX=window.__veloZapFx!==0;"
            + "var root=document.body||document.documentElement;if(!root)return '';"
            + "var hl=document.createElement('div');hl.id='__velo_zap_hl';"
            // cyan targeting frame with a red outer edge and four red corner marks
            + "hl.style.cssText='position:fixed;z-index:2147483647;pointer-events:none;border:2px solid #22D3EE;background:rgba(34,211,238,0.10);"
            + "box-shadow:0 0 0 1px rgba(232,69,60,0.55),0 0 16px rgba(34,211,238,0.55),inset 0 0 14px rgba(34,211,238,0.22);border-radius:4px;display:none;box-sizing:border-box;';"
            // the top layer: nothing the page adds later can cover the frame
            + "hl.style.margin='0';hl.style.padding='0';hl.style.overflow='visible';hl.style.inset='auto';try{hl.setAttribute('popover','manual');}catch(e){}"
            + "function raise(){try{if(hl.showPopover){if(hl.matches(':popover-open'))hl.hidePopover();hl.showPopover();}}catch(e){}}"
            + "function corner(t,l){var c=document.createElement('div');c.style.cssText='position:absolute;width:12px;height:12px;border:0 solid #E8453C;'"
            + "+(t?'top:-6px;border-top-width:3px;':'bottom:-6px;border-bottom-width:3px;')"
            + "+(l?'left:-6px;border-left-width:3px;':'right:-6px;border-right-width:3px;');hl.appendChild(c);}"
            + "corner(1,1);corner(1,0);corner(0,1);corner(0,0);"
            // plasma: a white-hot copy of the frame collapses into a line and fades (180 ms)
            + "function plasma(r){var g=document.createElement('div');g.style.cssText='position:fixed;z-index:2147483647;pointer-events:none;box-sizing:border-box;"
            + "border:2px solid #FFFFFF;border-radius:6px;background:rgba(34,211,238,0.28);box-shadow:0 0 22px rgba(34,211,238,0.9),0 0 6px rgba(232,69,60,0.9);"
            + "transition:transform 180ms cubic-bezier(.4,0,1,1),opacity 220ms ease-in;transform-origin:50% 50%;';"
            + "g.style.left=r.left+'px';g.style.top=r.top+'px';g.style.width=Math.max(4,r.width)+'px';g.style.height=Math.max(4,r.height)+'px';"
            + "root.appendChild(g);void g.offsetWidth;g.style.transform='scaleX(0.02) scaleY(0.6)';g.style.opacity='0';"
            + "setTimeout(function(){if(g.parentNode)g.parentNode.removeChild(g);},260);}"
            + "root.appendChild(hl);"
            + "function show(el){Z.el=el;if(!el||!el.isConnected){Z.el=null;hl.style.display='none';return;}var r=el.getBoundingClientRect();"
            + "hl.style.display='block';hl.style.left=r.left+'px';hl.style.top=r.top+'px';hl.style.width=Math.max(4,r.width)+'px';hl.style.height=Math.max(4,r.height)+'px';}"
            + "function bad(el){return !el||el===document.documentElement||el===document.body||el===hl||hl.contains(el);}"
            + "function same(a,b){a=a.getBoundingClientRect();b=b.getBoundingClientRect();"
            + "return Math.abs(a.left-b.left)<3&&Math.abs(a.top-b.top)<3&&Math.abs(a.width-b.width)<3&&Math.abs(a.height-b.height)<3;}"
            // px, py: where the finger was, in pixels of the WebView. Boxes that only wrap the pick go with it.
            + "Z.pick=function(px,py){var vv=window.visualViewport,d=(window.devicePixelRatio||1)*(vv?vv.scale:1),el=null;"
            + "try{el=document.elementFromPoint(px/d+(vv?vv.offsetLeft:0),py/d+(vv?vv.offsetTop:0));}catch(e){}"
            + "if(bad(el))return 0;Z.stack=[];while(!bad(el.parentElement)&&same(el,el.parentElement)){Z.stack.push(el);el=el.parentElement;}"
            + "raise();show(el);return 1;};"
            + "function onScroll(){if(Z.el)show(Z.el);}window.addEventListener('scroll',onScroll,{passive:true});window.addEventListener('resize',onScroll,{passive:true});"
            + "function esc(s){try{if(window.CSS&&CSS.escape)return CSS.escape(s);}catch(e){}return s.replace(/([^a-zA-Z0-9_-])/g,'\\\\$1');}"
            + "function goodId(id){return !!id&&id.length<=40&&/^[A-Za-z][\\w-]*$/.test(id)&&!/\\d{4,}/.test(id);}"
            + "function goodCls(c){return !!c&&c.length<=32&&/^[A-Za-z_-][\\w-]*$/.test(c)&&!/\\d{3,}/.test(c)"
            + "&&!/^(active|show|shown|open|opened|visible|hidden|selected|hover|focus|fixed|sticky|is-|has-|js-)/i.test(c);}"
            + "function part(el,forceNth){var t=el.tagName.toLowerCase();if(goodId(el.id))return t+'#'+esc(el.id);"
            + "var cs=[],cl=el.classList||[];for(var i=0;i<cl.length&&cs.length<2;i++){if(goodCls(cl[i]))cs.push('.'+esc(cl[i]));}"
            + "var s=t+cs.join(''),p=el.parentElement;if(p){var same=0,idx=0;for(var k=0;k<p.children.length;k++){var c=p.children[k];"
            + "if(c.tagName===el.tagName){same++;if(c===el)idx=same;}}"
            + "if(same>1&&(forceNth||!cs.length)){s+=':nth-of-type('+idx+')';}}return s;}"
            + "function build(el,forceNth){var parts=[],cur=el,d=0,s='';"
            + "while(cur&&cur.nodeType===1&&cur!==document.body&&cur!==document.documentElement&&d<8){var pt=part(cur,forceNth);parts.unshift(pt);s=parts.join(' > ');"
            + "if(pt.indexOf('#')>=0)break;try{if(d>=1&&document.querySelectorAll(s).length===1)break;}catch(e){}cur=cur.parentElement;d++;}"
            + "return s;}"
            + "function ok(s,el){try{var l=document.querySelectorAll(s);return l.length===1&&l[0]===el;}catch(e){}return false;}"
            + "function sel(el){var s=build(el,false);if(s.length<=200&&ok(s,el))return s;s=build(el,true);if(s.length<=200&&ok(s,el))return s;"
            + "var ps=s.split(' > ');while(ps.length>1&&ps.join(' > ').length>200)ps.shift();s=ps.join(' > ');return ok(s,el)?s:'';}"
            + "Z.widen=function(){if(!Z.el)return 0;var p=Z.el.parentElement;if(bad(p))return 0;Z.stack.push(Z.el);show(p);return 1;};"
            + "Z.narrow=function(){var c=Z.stack.pop();if(c){show(c);return 1;}return 0;};"
            + "Z.hide=function(){var el=Z.el;if(!el)return '';var s=sel(el);var r=null;try{r=el.getBoundingClientRect();}catch(e){}"
            + "function gone(){try{el.style.setProperty('display','none','important');}catch(e){}"
            + "if(s){try{var st=document.getElementById('__velo_zap_css');if(!st){st=document.createElement('style');st.id='__velo_zap_css';(document.head||document.documentElement).appendChild(st);}"
            + "st.textContent+=s+'{display:none!important}\\n';}catch(e){}}}"
            + "if(FX&&r&&r.width>0&&r.height>0){plasma(r);"
            + "try{el.style.setProperty('transition','transform 180ms cubic-bezier(.4,0,1,1),opacity 180ms','important');"
            + "el.style.setProperty('transform-origin','50% 50%','important');el.style.setProperty('transform','scale(0.55)','important');"
            + "el.style.setProperty('opacity','0','important');}catch(e){}setTimeout(gone,180);}else{gone();}"
            + "Z.stack=[];show(null);return s||'-';};"
            + "Z.exit=function(){try{window.removeEventListener('scroll',onScroll);window.removeEventListener('resize',onScroll);}catch(e){}"
            + "if(hl.parentNode)hl.parentNode.removeChild(hl);window.__veloZap=null;};"
            + "window.__veloZap=Z;return 'on';})();";

    // ---------------------------------------------------------------- native controls

    /** Taps pick, drags and pinches go on to the page. The page never sees a tap, so no link can open. */
    private final class Picker implements View.OnTouchListener {
        private final int slop = android.view.ViewConfiguration.get(act).getScaledTouchSlop();
        private android.view.MotionEvent down;

        @Override
        public boolean onTouch(View v, android.view.MotionEvent e) {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                drop();
                down = android.view.MotionEvent.obtain(e);
                return true;
            }
            if (down != null) {
                if (a == android.view.MotionEvent.ACTION_UP) {
                    js("window.__veloZap&&window.__veloZap.pick(" + e.getX() + "," + e.getY() + ")", null);
                    drop();
                    return true;
                }
                if (a == android.view.MotionEvent.ACTION_CANCEL) {
                    drop();
                    return true;
                }
                if (e.getPointerCount() < 2 && Math.hypot(e.getX() - down.getX(), e.getY() - down.getY()) <= slop) {
                    return true;
                }
                webView.onTouchEvent(down);
                drop();
            }
            webView.onTouchEvent(e);
            return true;
        }

        private void drop() {
            if (down != null) {
                down.recycle();
                down = null;
            }
        }
    }

    private void begin() {
        active = true;
        VeloVideoBridge.setTouchGate(webView, new Picker());
        String fx = VeloActionLight.enabled(act) ? "window.__veloZapFx=1;" : "window.__veloZapFx=0;";
        webView.evaluateJavascript(fx + PICKER_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                if (v == null || !v.contains("on")) {
                    Toast.makeText(act, "Không thể chọn phần tử trên trang này", Toast.LENGTH_SHORT).show();
                    stop();
                }
            }
        });
        buildBar();
        Toast.makeText(act, "Chạm vào phần tử muốn ẩn", Toast.LENGTH_SHORT).show();
    }

    private void buildBar() {
        bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClickable(true);
        bar.setElevation(VeloTheme.dp(act, 10));
        int p = VeloTheme.dp(act, 6);
        bar.setPadding(p, p, p, p);
        bar.setBackground(VeloTheme.panel(act, VeloTheme.surfaceElevated(act, incognito), 22f,
                1, VeloTheme.divider(act, incognito)));
        bar.addView(button("Rộng hơn", false, new Runnable() {
            @Override
            public void run() {
                js("window.__veloZap&&window.__veloZap.widen()", null);
            }
        }));
        bar.addView(button("Hẹp hơn", false, new Runnable() {
            @Override
            public void run() {
                js("window.__veloZap&&window.__veloZap.narrow()", null);
            }
        }));
        bar.addView(button("Ẩn", true, new Runnable() {
            @Override
            public void run() {
                hideSelected();
            }
        }));
        bar.addView(button("Xong", false, new Runnable() {
            @Override
            public void run() {
                stop();
            }
        }));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        // 1.4.1: at the top of the page: at the bottom it lay over sticky adverts and "Đã ẩn … Hoàn tác"
        int[] page = new int[2];
        int[] box = new int[2];
        webView.getLocationInWindow(page);
        host.getLocationInWindow(box);
        lp.topMargin = Math.max(0, page[1] - box[1]) + VeloTheme.dp(act, 12);
        host.addView(bar, lp);
        VeloMotion.show(bar, VeloMotion.SMALL_MS, 0.94f, 0f, null);
    }

    private TextView button(String label, boolean primary, final Runnable r) {
        boolean dark = VeloTheme.isDark(act, incognito);
        int accent = VeloTheme.accent(act, incognito);
        TextView b = VeloTheme.text(act, label, 14f,
                primary ? (dark ? 0xFF0B1A33 : 0xFFFFFFFF) : VeloTheme.textPrimary(act, incognito), true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(VeloTheme.dp(act, 14), 0, VeloTheme.dp(act, 14), 0);
        b.setBackground(primary ? VeloTheme.panel(act, accent, 18f, 0, 0)
                : VeloTheme.ripple(act, VeloTheme.surfaceElevated(act, incognito), 18f, dark));
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                VeloTheme.dp(act, 40));
        lp.leftMargin = VeloTheme.dp(act, 2);
        lp.rightMargin = VeloTheme.dp(act, 2);
        b.setLayoutParams(lp);
        return b;
    }

    private void js(String code, ValueCallback<String> cb) {
        try {
            webView.evaluateJavascript(code, cb);
        } catch (RuntimeException e) {
            VeloLog.w("VeloZapper", "script failed", e);
        }
    }

    private void hideSelected() {
        js("window.__veloZap?window.__veloZap.hide():''", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                String selector = unquote(v);
                if (TextUtils.isEmpty(selector)) {
                    Toast.makeText(act, "Chạm vào một phần tử trước", Toast.LENGTH_SHORT).show();
                    return;
                }
                final String rule = buildRule(ruleHost(pageUrl), "-".equals(selector) ? null : selector);
                if (rule == null) {
                    Toast.makeText(act, "Đã ẩn tạm thời (phần tử này không lưu thành quy tắc được)",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (incognito) {
                    Toast.makeText(act, "Đã ẩn (tab ẩn danh không lưu quy tắc)", Toast.LENGTH_SHORT).show();
                    return;
                }
                saveRuleAsync(rule);
            }
        });
    }

    private void saveRuleAsync(final String rule) {
        final android.content.Context app = act.getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                synchronized (VeloZapper.class) {
                    ShieldsEngine.saveCustomRules(app, appendRule(ShieldsEngine.readCustomRules(app), rule));
                }
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (listener != null) {
                            listener.onRuleSaved(rule, new Runnable() {
                                @Override
                                public void run() {
                                    removeRuleAsync(app, rule);
                                }
                            });
                        }
                    }
                });
            }
        });
    }

    static void removeRuleAsync(final android.content.Context app, final String rule) {
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                synchronized (VeloZapper.class) {
                    ShieldsEngine.saveCustomRules(app, removeRule(ShieldsEngine.readCustomRules(app), rule));
                }
            }
        });
    }

    static String unquote(String v) {
        if (v == null || "null".equals(v)) {
            return "";
        }
        String s = v.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        // evaluateJavascript returns a JSON string literal
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'u':
                        if (i + 4 < s.length()) {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException e) {
                                sb.append(n);
                            }
                        }
                        break;
                    default: sb.append(n); break;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public void stop() {
        if (!active) {
            return;
        }
        active = false;
        VeloVideoBridge.setTouchGate(webView, null);
        js("window.__veloZap&&window.__veloZap.exit()", null);
        if (bar != null && bar.getParent() == host) {
            host.removeView(bar);
        }
        bar = null;
        if (listener != null) {
            listener.onZapperClosed();
        }
    }
}

package com.velo.browser;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 1.1.2 "Thẻ trang web": the ⋮ menu as a bottom sheet. 1.3.0 layout: one compact site line (monogram,
 * host, connection, ads blocked, star, share), one context hint when useful, five round quick buttons,
 * the "Cho trang này" card (three per-site switches + text size, acting in place), the colour-coded tool
 * grid the user can reorder / hide ("Sắp xếp") and a footer with Lá chắn · DNS · Cài đặt.
 * Actions that open another screen close the sheet first.
 */
public final class SiteCardMenu {

    private static final int STAR_WAVE_TAG = 0x7f0b1113;

    /** Everything the sheet shows, captured when it opens. */
    public static final class State {
        public boolean incognito;
        public boolean onWebPage;
        public String url = "";
        public String title = "";
        public int tint;
        public boolean canGoForward;
        public boolean loading;
        public boolean bookmarked;
        public boolean shieldsOn = true;
        public int blockedHere;
        public long blockedTotal;
        public boolean desktop;
        public boolean desktopRemembered;
        public boolean translated;
        public boolean autoTranslate;
        public boolean webDark;
        /** (1.1.6) The site has its own dark choice (differs from "Làm tối trang web"). */
        public boolean webDarkSite;
        /** (1.1.6) Text size of the site in %. */
        public int textZoom = 100;
        public boolean certAccepted;
        public String translateTarget = "vi";
        /** Title of a tab closed in the last minutes (offered as "Mở lại"), or null. */
        public String closedTitle;
        /** (1.1.8) Gemini key saved and this is a normal tab: long articles offer a summary. */
        public boolean geminiReady;
        /** (1.1.8) A video or YouTube watch page is active in the tab. */
        public boolean videoAvailable;
        /** (1.2.1) Name of an installed app that opens this page, or null. */
        public String appName;
    }

    public interface Host {
        /** Runs a menu action (the sheet is already closed). */
        void onMenuAction(int actionId);

        /** Each toggle applies its change and returns the new state. */
        boolean toggleBookmark();

        boolean toggleSiteShields();

        boolean toggleSiteDesktop();

        boolean toggleSiteTranslate();

        boolean toggleWebDark();

        /** (1.1.6) Text size one step bigger (+1), smaller (-1) or back to 100 % (0); returns the new %. */
        int changeTextZoom(int dir);

        /** Runs {@link #PROBE_JS} in the page; {@code cb} gets the raw result or null. */
        void probePage(ValueCallback<String> cb);

        void reopenClosedTab();
    }

    static final int HINT_NONE = 0;
    static final int HINT_MEDIA = 1;
    static final int HINT_TRANSLATE = 2;
    static final int HINT_READER = 3;
    static final int HINT_REOPEN = 4;
    static final int HINT_SUMMARY = 5;

    /** Reading speed used for the "N phút đọc" estimate (words per minute). */
    static final int WORDS_PER_MINUTE = 220;
    static final int READER_MIN_WORDS = 700;

    static final class Hint {
        final int kind;
        final String text;
        final String action;

        Hint(int kind, String text, String action) {
            this.kind = kind;
            this.text = text;
            this.action = action;
        }
    }

    /**
     * Page probe: "lang|words|media". lang = html lang (or "vi" when the text is visibly Vietnamese, "" when
     * unknown); words = words in the article/main paragraphs; media = 1 when audio/video is playing.
     */
    public static final String PROBE_JS = "(function(){try{"
            + "var m=0,ms=document.querySelectorAll('video,audio');"
            + "for(var i=0;i<ms.length&&i<40;i++){var e=ms[i];if(!e.paused&&!e.ended&&e.readyState>2){m=1;break;}}"
            + "var root=document.querySelector('article')||document.querySelector('main')||document.body;"
            + "var ps=root?root.querySelectorAll('p'):[],t='',n=0;"
            + "for(var j=0;j<ps.length&&j<400;j++){var s=(ps[j].textContent||'').trim();if(s.length>40){t+=s+' ';n++;}}"
            + "if(t.length>300000)t=t.substring(0,300000);"
            + "var w=n>=3?(t.match(/\\S+/g)||[]).length:0;"
            + "var lang=((document.documentElement.getAttribute('lang')||'').trim().toLowerCase());"
            + "var smp=t.substring(0,3000);if(smp.length<200&&document.body)smp=(document.body.innerText||'').substring(0,3000);"
            + "var vi=(smp.match(/[\\u0103\\u00e2\\u0111\\u00ea\\u00f4\\u01a1\\u01b0\\u1ea0-\\u1ef9]/gi)||[]).length;"
            + "if(smp.length>=200&&vi/smp.length>0.02)lang='vi';"
            + "return lang.replace(/[|]/g,'')+'|'+w+'|'+m;}catch(x){return '';}})()";

    private SiteCardMenu() {
    }

    // ------------------------------------------------------------------ pure logic (unit tested)

    /** Strips the JSON quoting evaluateJavascript adds around a string result. */
    static String unquote(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            s = s.substring(1, s.length() - 1);
        }
        return "null".equals(s) ? "" : s;
    }

    static int readingMinutes(int words) {
        if (words <= 0) {
            return 0;
        }
        return Math.max(1, Math.round(words / (float) WORDS_PER_MINUTE));
    }

    /**
     * The one hint to show: playing media, then a foreign-language page, then a long article, then a tab
     * closed a moment ago. Unknown or same-language pages never get a translate hint.
     */
    static Hint chooseHint(String probeRaw, boolean onWebPage, boolean translated, String target,
                           String closedTitle) {
        return chooseHint(probeRaw, onWebPage, translated, target, closedTitle, false);
    }

    /** (1.1.8) With Gemini connected a long article offers a summary instead of the reader. */
    static Hint chooseHint(String probeRaw, boolean onWebPage, boolean translated, String target,
                           String closedTitle, boolean geminiReady) {
        if (onWebPage) {
            String probe = unquote(probeRaw);
            String[] p = probe.split("\\|", -1);
            if (p.length == 3) {
                String lang = p[0].trim();
                int words = parseIntSafe(p[1]);
                boolean media = "1".equals(p[2].trim());
                if (media) {
                    return new Hint(HINT_MEDIA, "Đang phát âm thanh: hẹn giờ tắt, tốc độ, tăng âm lượng",
                            "Mở");
                }
                if (!translated && !lang.isEmpty() && target != null
                        && !VeloTranslator.sameLanguage(lang, target)
                        && !(lang.startsWith("zh") && target.toLowerCase(Locale.ROOT).startsWith("zh"))) {
                    String label = VeloTranslator.labelFor(lang);
                    if (!isBlank(label) && !label.equalsIgnoreCase(lang)) {
                        return new Hint(HINT_TRANSLATE, "Trang " + lowerFirst(label) + ". Dịch sang "
                                + lowerFirst(VeloTranslator.labelFor(target)) + "?", "Dịch");
                    }
                }
                if (words >= READER_MIN_WORDS && geminiReady) {
                    return new Hint(HINT_SUMMARY, "Bài viết khoảng " + readingMinutes(words)
                            + " phút đọc. Tóm tắt bằng Gemini?", "Tóm tắt");
                }
                if (words >= READER_MIN_WORDS) {
                    return new Hint(HINT_READER, "Bài viết khoảng " + readingMinutes(words)
                            + " phút đọc. Xem dạng đọc gọn?", "Đọc gọn");
                }
            }
        }
        if (!isBlank(closedTitle)) {
            return new Hint(HINT_REOPEN, "Vừa đóng: " + closedTitle, "Mở lại");
        }
        return new Hint(HINT_NONE, "", "");
    }

    /** Monogram for the card: first letter of the host without www./m., upper-case; "V" when none. */
    static String monogram(String host) {
        if (host == null) {
            return "V";
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("www.")) {
            h = h.substring(4);
        } else if (h.startsWith("m.")) {
            h = h.substring(2);
        }
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                return String.valueOf(c).toUpperCase(Locale.ROOT);
            }
        }
        return "V";
    }

    /** Stable colour for a host that has no page colour yet. */
    static int fallbackTint(String host) {
        int[] palette = {0xFF3557E8, 0xFF0F9D7A, 0xFFE0662B, 0xFFB43BB0, 0xFF2B8FD8, 0xFFD23F57, 0xFF6B5BD6,
                0xFF3E8E41};
        if (host == null || host.isEmpty()) {
            return palette[0];
        }
        return palette[(host.hashCode() & 0x7fffffff) % palette.length];
    }

    static String shieldsState(boolean on, int blockedHere) {
        if (!on) {
            return "Tắt ở trang này";
        }
        return blockedHere > 0 ? "Đã chặn " + blockedHere : "Đang bật";
    }

    static String desktopState(boolean on, boolean remembered) {
        if (!on) {
            return "Tắt";
        }
        return remembered ? "Luôn bật" : "Đang bật";
    }

    static String translateState(boolean translated, boolean auto) {
        if (auto) {
            return "Luôn dịch";
        }
        return translated ? "Đang dịch" : "Tắt";
    }

    static String darkState(boolean on) {
        return on ? "Mọi trang web" : "Tắt";
    }

    /** (1.1.6) "Tối trang" is per site now: says whether it follows the global setting. */
    static String darkSiteState(boolean on, boolean ownChoice) {
        if (ownChoice) {
            return on ? "Bật cho trang này" : "Tắt cho trang này";
        }
        return on ? "Theo cài đặt chung" : "Tắt";
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String lowerFirst(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    // ------------------------------------------------------------------ sheet

    public static VeloSheet show(Context ctx, final State st, final Host host) {
        final VeloSheet sheet = new VeloSheet(ctx, st.incognito).flowing();
        new Builder(ctx, sheet, st, host).build();
        sheet.show();
        return sheet;
    }

    private static final class Builder {
        final Context ctx;
        final VeloSheet sheet;
        final State st;
        final Host host;
        final boolean dark;
        final int textPri;
        final int textSec;
        final int accent;
        final int accentSoft;
        final int tileBg;

        Builder(Context ctx, VeloSheet sheet, State st, Host host) {
            this.ctx = ctx;
            this.sheet = sheet;
            this.st = st;
            this.host = host;
            this.dark = VeloTheme.isDark(ctx, st.incognito);
            this.textPri = VeloTheme.textPrimary(ctx, st.incognito);
            this.textSec = VeloTheme.textSecondary(ctx, st.incognito);
            this.accent = VeloTheme.accent(ctx, st.incognito);
            this.accentSoft = VeloTheme.accentSoft(ctx, st.incognito);
            this.tileBg = VeloGlass.pick(ctx, VeloTheme.omniboxBg(ctx, st.incognito), dark ? 0x1AFFFFFF : 0x0D17191F);
        }

        int dp(float v) {
            return VeloTheme.dp(ctx, v);
        }

        void act(final int action) {
            sheet.dismissThen(new Runnable() {
                @Override
                public void run() {
                    host.onMenuAction(action);
                }
            });
        }

        void build() {
            LinearLayout body = sheet.body();
            body.addView(siteRow(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout content = new LinearLayout(ctx);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(0, 0, 0, dp(4));

            FrameLayout hintSlot = new FrameLayout(ctx);
            content.addView(hintSlot, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            content.addView(quickRow());
            if (st.onWebPage) {
                content.addView(toggles());
            }
            content.addView(toolsHeader());
            tools = new ToolGrid();
            content.addView(tools.root, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            content.addView(footer());

            int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
            int maxH = Math.max(dp(240), Math.min(Math.round(screenH * 0.78f), screenH - dp(150)));
            MaxHeightScroll scroll = new MaxHeightScroll(ctx, maxH);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.setClipToPadding(false);
            scroll.addView(content);
            body.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            loadHint(hintSlot);
        }

        ToolGrid tools;

        // ---- site row (1.3.0: one compact line)

        View siteRow() {
            String hostName = st.onWebPage ? UrlClassifier.formatDisplayHost(st.url) : "";
            int tint = st.onWebPage ? (st.tint != 0 ? st.tint : fallbackTint(hostName)) : accent;

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(2), 0, dp(4));
            row.setMinimumHeight(dp(52));

            LinearLayout info = new LinearLayout(ctx);
            info.setOrientation(LinearLayout.HORIZONTAL);
            info.setGravity(Gravity.CENTER_VERTICAL);
            info.setPadding(dp(2), dp(4), dp(6), dp(4));

            FrameLayout mono = new FrameLayout(ctx);
            mono.setBackground(VeloTheme.panel(ctx, tint, 13f, 0, 0));
            TextView letter = VeloTheme.text(ctx, st.onWebPage ? monogram(hostName) : "V", 18f,
                    PageTint.foregroundFor(tint), true);
            letter.setGravity(Gravity.CENTER);
            mono.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            info.addView(mono, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, 0, 0);
            String head = st.onWebPage ? hostName : (st.incognito ? "Tab ẩn danh" : "Trang chủ Velo");
            TextView t1 = VeloTheme.text(ctx, head, 15f, textPri, true);
            t1.setSingleLine(true);
            t1.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t1);

            LinearLayout line2 = new LinearLayout(ctx);
            line2.setOrientation(LinearLayout.HORIZONTAL);
            line2.setGravity(Gravity.CENTER_VERTICAL);
            line2.setPadding(0, dp(3), 0, 0);
            if (st.onWebPage) {
                boolean https = st.url.startsWith("https://");
                boolean warn = !https || st.certAccepted;
                line2.addView(smallIcon(warn ? VeloIcons.WARNING : VeloIcons.LOCK, warn ? 0xFFE0662B : 0xFF3FBF6F));
                String conn = !https ? "Không an toàn" : (st.certAccepted ? "Chứng chỉ lỗi" : "An toàn");
                line2.addView(subText(conn, warn ? 0xFFE0662B : textSec));
                if (st.shieldsOn && st.blockedHere > 0) {
                    line2.addView(subText("  ·  ", textSec));
                    line2.addView(smallIcon(VeloIcons.SHIELD, accent));
                    line2.addView(subText("Đã chặn " + st.blockedHere, textSec));
                }
            } else {
                line2.addView(smallIcon(VeloIcons.SHIELD, accent));
                line2.addView(subText(st.blockedTotal > 0
                        ? "Đã chặn " + st.blockedTotal + " quảng cáo và trình theo dõi"
                        : "Chặn quảng cáo đang bảo vệ bạn", textSec));
            }
            col.addView(line2);
            info.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (st.onWebPage) {
                info.setContentDescription("Thông tin trang " + hostName);
                info.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 16f, dark));
                info.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        act(OverflowMenu.ACTION_SITE_INFO);
                    }
                });

                final ImageView star = new ImageView(ctx);
                paintStar(star, st.bookmarked);
                star.setScaleType(ImageView.ScaleType.CENTER);
                star.setBackground(VeloTheme.ripple(ctx, tileBg, 22f, dark));
                star.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        st.bookmarked = host.toggleBookmark();
                        paintStar(star, st.bookmarked);
                        if (st.bookmarked && VeloActionLight.enabled(ctx) && star.getWidth() > 0) {
                            Object tag = star.getTag(STAR_WAVE_TAG);
                            VeloActionLight.Shockwave w = tag instanceof VeloActionLight.Shockwave
                                    ? (VeloActionLight.Shockwave) tag
                                    : VeloActionLight.attach(star, new VeloActionLight.Shockwave(ctx));
                            star.setTag(STAR_WAVE_TAG, w);
                            w.fire(star.getWidth() / 2f, star.getHeight() / 2f, accent, star.getWidth() * 0.5f);
                        }
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        if (VeloMotion.enabled(ctx)) {
                            star.setScaleX(0.7f);
                            star.setScaleY(0.7f);
                            star.animate().scaleX(1f).scaleY(1f).setDuration(VeloMotion.SMALL_MS)
                                    .setInterpolator(VeloMotion.EMPHASIZED).start();
                        }
                    }
                });
                row.addView(star, circleLp(0));

                ImageView share = new ImageView(ctx);
                share.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.SHARE, 19, textPri));
                share.setScaleType(ImageView.ScaleType.CENTER);
                share.setContentDescription("Chia sẻ trang");
                share.setBackground(VeloTheme.ripple(ctx, tileBg, 22f, dark));
                share.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        act(OverflowMenu.ACTION_SHARE);
                    }
                });
                VeloMotion.pressFeedback(share);
                row.addView(share, circleLp(8));
            }
            return row;
        }

        LinearLayout.LayoutParams circleLp(int leftMarginDp) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
            lp.leftMargin = dp(leftMarginDp);
            return lp;
        }

        View smallIcon(String path, int color) {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(VeloIcons.stroke(ctx, path, 13, color));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(13), dp(13));
            lp.rightMargin = dp(4);
            iv.setLayoutParams(lp);
            return iv;
        }

        TextView subText(String s, int color) {
            TextView t = VeloTheme.text(ctx, s, 12f, color, false);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            return t;
        }

        void paintStar(ImageView star, boolean on) {
            star.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.STAR, 20, on ? 0xFFF2A93B : textPri));
            star.setContentDescription(on ? "Bỏ đánh dấu trang" : "Đánh dấu trang");
        }

        // ---- context hint

        void loadHint(final FrameLayout slot) {
            if (!st.onWebPage) {
                showHint(slot, chooseHint(null, false, st.translated, st.translateTarget, st.closedTitle, st.geminiReady));
                return;
            }
            final boolean[] done = new boolean[1];
            final Runnable fallback = new Runnable() {
                @Override
                public void run() {
                    if (!done[0]) {
                        done[0] = true;
                        showHint(slot, chooseHint(null, true, st.translated, st.translateTarget, st.closedTitle, st.geminiReady));
                    }
                }
            };
            slot.postDelayed(fallback, 700);
            host.probePage(new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    if (done[0]) {
                        return;
                    }
                    done[0] = true;
                    slot.removeCallbacks(fallback);
                    showHint(slot, chooseHint(value, true, st.translated, st.translateTarget, st.closedTitle, st.geminiReady));
                }
            });
        }

        void showHint(FrameLayout slot, final Hint h) {
            if (h == null || h.kind == HINT_NONE || !slot.isAttachedToWindow() && slot.getParent() == null) {
                return;
            }
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(6), dp(6), dp(6));
            if (VeloGlass.on(ctx)) {
                row.setBackground(VeloTheme.panel(ctx, accentSoft, 22f, 0, 0));
            } else {
                GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{accentSoft, cardBg()});
                bg.setCornerRadius(dp(14));
                row.setBackground(bg);
            }
            row.setMinimumHeight(dp(44));
            String icon = h.kind == HINT_MEDIA ? VeloIcons.VOLUME
                    : h.kind == HINT_TRANSLATE ? VeloIcons.TRANSLATE
                    : h.kind == HINT_READER ? VeloIcons.BOOK
                    : h.kind == HINT_SUMMARY ? VeloIcons.SPARK : VeloIcons.REFRESH;
            ImageView ic = new ImageView(ctx);
            ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 17, accent));
            row.addView(ic, new LinearLayout.LayoutParams(dp(17), dp(17)));
            TextView tv = VeloTheme.text(ctx, h.text, 12.5f, textPri, false);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(dp(10), 0, dp(8), 0);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView go = VeloTheme.text(ctx, h.action, 12.5f, dark ? 0xFF0D1330 : Color.WHITE, true);
            go.setGravity(Gravity.CENTER);
            go.setPadding(dp(14), 0, dp(14), 0);
            go.setBackground(VeloTheme.panel(ctx, accent, 999f, 0, 0));
            row.addView(go, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
            row.setContentDescription(h.text + ". " + h.action);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    sheet.dismissThen(new Runnable() {
                        @Override
                        public void run() {
                            switch (h.kind) {
                                case HINT_MEDIA:
                                    host.onMenuAction(OverflowMenu.ACTION_MEDIA);
                                    break;
                                case HINT_TRANSLATE:
                                    host.onMenuAction(OverflowMenu.ACTION_TRANSLATE);
                                    break;
                                case HINT_READER:
                                    host.onMenuAction(OverflowMenu.ACTION_READER);
                                    break;
                                case HINT_SUMMARY:
                                    host.onMenuAction(OverflowMenu.ACTION_GEMINI);
                                    break;
                                case HINT_REOPEN:
                                    host.reopenClosedTab();
                                    break;
                                default:
                                    break;
                            }
                        }
                    });
                }
            });
            VeloMotion.pressFeedback(row);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            slot.removeAllViews();
            slot.addView(row, lp);
            if (VeloMotion.enabled(ctx) && slot.isAttachedToWindow()) {
                row.setAlpha(0f);
                row.animate().alpha(1f).setDuration(VeloMotion.SMALL_MS).start();
            }
        }

        // ---- quick row: five round buttons

        View quickRow() {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setPadding(0, dp(10), 0, 0);
            row.addView(quick(VeloIcons.FORWARD, "Tiến tới", st.canGoForward, false, OverflowMenu.ACTION_FORWARD));
            row.addView(quick(st.loading ? VeloIcons.CLOSE : VeloIcons.REFRESH,
                    st.loading ? "Dừng tải" : "Tải lại", true, false, OverflowMenu.ACTION_RELOAD_OR_STOP));
            row.addView(quick(VeloIcons.FIND, "Tìm", st.onWebPage, false, OverflowMenu.ACTION_FIND_IN_PAGE));
            row.addView(quick(VeloIcons.DOWNLOAD, "Tải xuống", true, false, OverflowMenu.ACTION_DOWNLOADS));
            final View tr = quick(VeloIcons.TRANSLATE, st.autoTranslate ? "Luôn dịch" : "Dịch", st.onWebPage,
                    st.translated || st.autoTranslate, OverflowMenu.ACTION_TRANSLATE);
            if (st.onWebPage) {
                // touch and hold: always translate this site (was the "Tự dịch" switch)
                tr.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override
                    public boolean onLongClick(View v) {
                        boolean on = host.toggleSiteTranslate();
                        st.translated = on;
                        st.autoTranslate = on && !st.incognito;
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        android.widget.Toast.makeText(ctx, on
                                ? (st.incognito ? "Đang dịch trang này" : "Luôn dịch " + UrlClassifier.formatDisplayHost(st.url))
                                : "Đã tắt dịch tự động", android.widget.Toast.LENGTH_SHORT).show();
                        sheet.dismissThen(null);
                        return true;
                    }
                });
            }
            row.addView(tr);
            return row;
        }

        View quick(String icon, String label, boolean enabled, boolean on, final int action) {
            LinearLayout c = new LinearLayout(ctx);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(dp(2), dp(4), dp(2), dp(4));
            c.setContentDescription(label);
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(VeloIcons.stroke(ctx, icon, 20, on ? accent : textPri));
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setBackground(VeloTheme.panel(ctx, on ? accentSoft : tileBg, 23f, 0, 0));
            c.addView(iv, new LinearLayout.LayoutParams(dp(46), dp(46)));
            TextView tv = VeloTheme.text(ctx, label, 11f, on ? accent : textSec, false);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(5);
            c.addView(tv, tlp);
            c.setEnabled(enabled);
            c.setAlpha(enabled ? 1f : 0.38f);
            if (enabled) {
                c.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 16f, dark));
                c.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        act(action);
                    }
                });
                VeloMotion.pressFeedback(c);
            }
            return weighted(c);
        }

        /** Default look: the soft card behind the switches. */
        int cardBg() {
            return dark ? 0x12FFFFFF : 0x0A17191F;
        }

        View weighted(View v) {
            v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return v;
        }

        // ---- "Cho trang này": three per-site switches + text size, one card

        View toggles() {
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            if (!VeloGlass.on(ctx)) {
                box.setPadding(dp(10), dp(10), dp(10), dp(6));
                box.setBackground(VeloTheme.rounded(ctx, cardBg(), 20f, 0, 0));
            }

            final Toggle shields = new Toggle(VeloIcons.SHIELD, "Chặn QC");
            final Toggle desktop = new Toggle(VeloIcons.MONITOR, "Bản PC");
            final Toggle darkT = new Toggle(VeloIcons.MOON, "Tối trang");
            shields.set(st.shieldsOn, shieldsState(st.shieldsOn, st.blockedHere));
            desktop.set(st.desktop, desktopState(st.desktop, st.desktopRemembered));
            darkT.set(st.webDark, darkSiteState(st.webDark, st.webDarkSite));

            shields.view.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.shieldsOn = host.toggleSiteShields();
                    shields.set(st.shieldsOn, shieldsState(st.shieldsOn, st.shieldsOn ? 0 : st.blockedHere));
                    shields.confirm(st.shieldsOn);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            });
            desktop.view.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.desktop = host.toggleSiteDesktop();
                    st.desktopRemembered = st.desktop && !st.incognito;
                    desktop.set(st.desktop, st.desktop
                            ? (st.incognito ? "Đang bật" : desktopState(true, true))
                            : desktopState(false, false));
                    desktop.confirm(false);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            });
            darkT.view.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st.webDark = host.toggleWebDark();
                    st.webDarkSite = !st.webDarkSite;
                    darkT.set(st.webDark, darkSiteState(st.webDark, st.webDarkSite));
                    darkT.confirm(false);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            });

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            Toggle[] all = {shields, desktop, darkT};
            for (int i = 0; i < all.length; i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (i > 0) {
                    lp.leftMargin = dp(8);
                }
                row.addView(all[i].view, lp);
            }
            box.addView(row);
            box.addView(textSizeRow());
            if (st.incognito) {
                TextView note = VeloTheme.text(ctx, "Ẩn danh: lựa chọn chỉ dùng trong phiên này", 11f, textSec, false);
                note.setPadding(dp(4), dp(2), dp(4), dp(4));
                box.addView(note);
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(12);
            box.setLayoutParams(blp);
            return box;
        }

        /** (1.1.6) "Cỡ chữ": A−  [ 110% ]  A+ ; tapping the value goes back to 100 %. */
        View textSizeRow() {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(VeloGlass.pick(ctx, 12f, 8f)), 0, dp(2));
            TextView label = VeloTheme.text(ctx, "Cỡ chữ", 12.5f, textSec, false);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final TextView value = VeloTheme.text(ctx, st.textZoom + "%", 13.5f, st.textZoom == 100 ? textPri : accent, true);
            value.setGravity(Gravity.CENTER);
            value.setMinWidth(dp(62));
            value.setMinHeight(dp(44));
            value.setContentDescription("Cỡ chữ " + st.textZoom + " phần trăm, chạm để về mặc định");
            final View minus = zoomButton("A−", 13f, -1, value);
            final View plus = zoomButton("A+", 15f, 1, value);
            value.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyZoom(host.changeTextZoom(0), value);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            });
            row.addView(minus, new LinearLayout.LayoutParams(dp(48), dp(36)));
            row.addView(value);
            row.addView(plus, new LinearLayout.LayoutParams(dp(48), dp(36)));
            return row;
        }

        View zoomButton(String text, float size, final int dir, final TextView value) {
            TextView b = VeloTheme.text(ctx, text, size, textPri, true);
            b.setGravity(Gravity.CENTER);
            b.setContentDescription(dir > 0 ? "Chữ to hơn" : "Chữ nhỏ hơn");
            b.setBackground(VeloTheme.ripple(ctx, tileBg, 18f, dark));
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyZoom(host.changeTextZoom(dir), value);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            });
            VeloMotion.pressFeedback(b);
            return b;
        }

        void applyZoom(int z, TextView value) {
            st.textZoom = z;
            value.setText(z + "%");
            value.setTextColor(z == 100 ? textPri : accent);
            value.setContentDescription("Cỡ chữ " + z + " phần trăm, chạm để về mặc định");
        }

        final class Toggle {
            final LinearLayout view;
            final ImageView icon;
            final TextView label;
            final TextView state;
            final String iconPath;
            final String name;
            /** Action light: the tile's rim flashes once (320 ms) to confirm the change in place. */
            VeloActionLight.OrbitBorder light;
            VeloActionLight.Shockwave wave;

            /** Visual confirmation only; the setting itself was changed through the host. */
            void confirm(boolean ring) {
                if (!VeloActionLight.enabled(ctx)) {
                    return;
                }
                if (light == null) {
                    light = new VeloActionLight.OrbitBorder(ctx, 16f, accent, dark, false);
                    view.setForeground(light);
                }
                light.flash();
                if (ring && view.getWidth() > 0) {
                    // shield switched on: a ring of light opens from the shield icon
                    if (wave == null) {
                        wave = VeloActionLight.attach(view, new VeloActionLight.Shockwave(ctx));
                    }
                    VeloActionLight.fit(view, wave);
                    wave.fire(icon.getLeft() + icon.getWidth() / 2f, icon.getTop() + icon.getHeight() / 2f,
                            accent, view.getWidth() * 0.9f);
                }
            }

            Toggle(String iconPath, String name) {
                this.iconPath = iconPath;
                this.name = name;
                view = new LinearLayout(ctx);
                view.setOrientation(LinearLayout.VERTICAL);
                view.setPadding(dp(10), dp(9), dp(8), dp(9));
                view.setMinimumHeight(dp(58));
                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                icon = new ImageView(ctx);
                top.addView(icon, new LinearLayout.LayoutParams(dp(17), dp(17)));
                label = VeloTheme.text(ctx, name, 12.5f, textPri, true);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                label.setPadding(dp(6), 0, 0, 0);
                top.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                view.addView(top);
                state = VeloTheme.text(ctx, "", 10.5f, textSec, false);
                state.setSingleLine(true);
                state.setEllipsize(TextUtils.TruncateAt.END);
                state.setPadding(0, dp(5), 0, 0);
                view.addView(state);
                VeloMotion.pressFeedback(view);
            }

            void set(boolean on, String stateText) {
                view.setBackground(VeloTheme.ripple(ctx, on ? accentSoft : tileBg, 16f, dark));
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 17, on ? accent : textPri));
                label.setTextColor(on ? accent : textPri);
                state.setText(stateText);
                state.setTextColor(on ? accent : textSec);
                view.setContentDescription(name + ": " + stateText);
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    view.setStateDescription(on ? "Bật" : "Tắt");
                }
            }
        }

        // ---- tools: colour-coded grid the user can reorder / hide

        TextView editLink;
        TextView resetLink;

        View toolsHeader() {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(10), 0, 0);
            TextView sec = VeloTheme.text(ctx, "Công cụ", 12.5f, textSec, true);
            row.addView(sec, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            resetLink = VeloTheme.text(ctx, "Mặc định", 12.5f, textSec, true);
            resetLink.setGravity(Gravity.CENTER);
            resetLink.setPadding(dp(10), 0, dp(10), 0);
            resetLink.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 16f, dark));
            resetLink.setVisibility(View.GONE);
            resetLink.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    MenuTools.reset(ctx);
                    tools.load();
                    tools.render();
                }
            });
            row.addView(resetLink, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
            editLink = VeloTheme.text(ctx, "Sắp xếp", 12.5f, accent, true);
            editLink.setGravity(Gravity.CENTER);
            editLink.setPadding(dp(10), 0, dp(6), 0);
            editLink.setCompoundDrawablesRelativeWithIntrinsicBounds(VeloIcons.stroke(ctx, VeloIcons.EDIT, 13, accent),
                    null, null, null);
            editLink.setCompoundDrawablePadding(dp(5));
            editLink.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 16f, dark));
            editLink.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tools.setEditing(!tools.editing);
                }
            });
            row.addView(editLink, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
            return row;
        }

        final class ToolGrid {
            /** 4 tiles a row on a phone; 5 when the sheet is wider (unfolded foldable, tablet, landscape). */
            final int COLUMNS = VeloScreen.sheetWidthDp(VeloScreen.widthDp(ctx)) >= 480 ? 5 : 4;
            final EditGrid root = new EditGrid(ctx);
            List<String> order;
            Set<String> hidden;
            /** Keys of the cells now on screen, in cell order. */
            final List<String> shown = new ArrayList<>();
            final List<View> cells = new ArrayList<>();
            boolean editing;
            String dragKey;

            ToolGrid() {
                root.setOrientation(LinearLayout.VERTICAL);
                root.grid = this;
                load();
                render();
            }

            void load() {
                order = MenuTools.order(ctx);
                hidden = MenuTools.hidden(ctx);
            }

            void save() {
                MenuTools.save(ctx, order, hidden);
            }

            void setEditing(boolean on) {
                editing = on;
                dragKey = null;
                editLink.setText(on ? "Xong" : "Sắp xếp");
                editLink.setCompoundDrawablesRelativeWithIntrinsicBounds(on ? null
                        : VeloIcons.stroke(ctx, VeloIcons.EDIT, 13, accent), null, null, null);
                resetLink.setVisibility(on ? View.VISIBLE : View.GONE);
                render();
                if (on) {
                    android.widget.Toast.makeText(ctx, "Kéo để đổi chỗ · chạm để ẩn / hiện", android.widget.Toast.LENGTH_SHORT).show();
                }
            }

            boolean available(String k) {
                return MenuTools.available(k, st.onWebPage, st.incognito, st.appName != null);
            }

            void render() {
                root.removeAllViews();
                shown.clear();
                cells.clear();
                for (String k : order) {
                    if (editing ? available(k) : available(k) && !hidden.contains(k)) {
                        shown.add(k);
                    }
                }
                LinearLayout row = null;
                for (int i = 0; i < shown.size(); i++) {
                    if (i % COLUMNS == 0) {
                        row = new LinearLayout(ctx);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setBaselineAligned(false);
                        root.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
                    }
                    View c = cell(shown.get(i));
                    cells.add(c);
                    row.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
                if (row != null) {
                    for (int n = shown.size() % COLUMNS; n != 0 && n < COLUMNS; n++) {
                        row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                    }
                }
                if (shown.isEmpty()) {
                    TextView none = VeloTheme.text(ctx, "Đã ẩn hết công cụ · chạm Sắp xếp để hiện lại", 12f, textSec, false);
                    none.setPadding(dp(4), dp(10), dp(4), dp(6));
                    root.addView(none);
                }
            }

            View cell(final String key) {
                boolean isHidden = hidden.contains(key);
                int color = MenuTools.color(key);
                String label = MenuTools.label(key, st.incognito, st.appName);
                boolean on = (MenuTools.DESKTOP.equals(key) && st.desktop) || (MenuTools.WEB_DARK.equals(key) && st.webDark);

                LinearLayout c = new LinearLayout(ctx);
                c.setOrientation(LinearLayout.VERTICAL);
                c.setGravity(Gravity.CENTER_HORIZONTAL);
                c.setPadding(dp(2), dp(8), dp(2), dp(4));
                c.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 16f, dark));

                FrameLayout tile = new FrameLayout(ctx);
                // in glass a pale (or deep) shade of the tool's colour, so that the icon stands out from the picture
                boolean liquid = VeloGlass.on(ctx);
                int shade = !liquid ? color : PageTint.blend(color, dark ? 0xFF070B1A : 0xFFFFFFFF,
                        on ? (dark ? 0.45f : 0.55f) : (dark ? 0.72f : 0.80f));
                int alpha = liquid ? (dark ? 0x80 : 0x94) : on ? (dark ? 0x55 : 0x40) : (dark ? 0x2E : 0x22);
                tile.setBackground(VeloGlass.pane(ctx, VeloGlass.pick(ctx, 17f, 16f), (shade & 0x00FFFFFF) | (alpha << 24)).clear()
                        .outline(key.equals(dragKey) ? dp(2) : 0, accent));
                ImageView ic = new ImageView(ctx);
                ic.setImageDrawable(VeloIcons.stroke(ctx, MenuTools.icon(key, st.incognito), 22, color, 1.8f));
                tile.addView(ic, new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
                String badge = null;
                if (!editing && MenuTools.VIDEO.equals(key) && st.videoAvailable) {
                    badge = "1";
                }
                if (editing) {
                    badge = isHidden ? "+" : "−";
                }
                if (badge != null) {
                    TextView b = VeloTheme.text(ctx, badge, editing ? 12f : 10f, Color.WHITE, true);
                    b.setGravity(Gravity.CENTER);
                    b.setIncludeFontPadding(false);
                    b.setBackground(VeloTheme.panel(ctx, editing ? (isHidden ? 0xFF3FBF6F : 0xFF8A93A6) : color,
                            9f, dp(2), VeloTheme.surfaceElevated(ctx, st.incognito)));
                    FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.TOP | Gravity.END);
                    blp.topMargin = -dp(5);
                    blp.rightMargin = -dp(5);
                    tile.setClipChildren(false);
                    tile.addView(b, blp);
                }
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(dp(48), dp(48));
                c.addView(tile, tl);
                c.setClipChildren(false);
                c.setClipToPadding(false);

                TextView tv = VeloTheme.text(ctx, label, 11.5f, textPri, false);
                tv.setGravity(Gravity.CENTER_HORIZONTAL);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setLineSpacing(0f, 0.95f);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin = dp(6);
                c.addView(tv, tlp);
                c.setAlpha(editing && isHidden ? 0.4f : 1f);
                c.setContentDescription(editing ? label + (isHidden ? ", đang ẩn, chạm để hiện" : ", chạm để ẩn") : label);
                c.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (editing) {
                            if (!hidden.remove(key)) {
                                hidden.add(key);
                            }
                            save();
                            render();
                            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        } else {
                            act(MenuTools.action(key));
                        }
                    }
                });
                if (!editing) {
                    VeloMotion.pressFeedback(c);
                }
                return c;
            }

            /** Index of the cell under (x, y) in {@link #root} coordinates, or -1. */
            int cellAt(float x, float y) {
                for (int i = 0; i < cells.size(); i++) {
                    View c = cells.get(i);
                    View row = (View) c.getParent();
                    float l = row.getLeft() + c.getLeft();
                    float t = row.getTop() + c.getTop();
                    if (x >= l && x < l + c.getWidth() && y >= t && y < t + c.getHeight()) {
                        return i;
                    }
                }
                return -1;
            }

            void dragStart(int cellIndex) {
                if (cellIndex < 0 || cellIndex >= shown.size()) {
                    return;
                }
                dragKey = shown.get(cellIndex);
                render();
                root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }

            void dragOver(int cellIndex) {
                if (dragKey == null || cellIndex < 0 || cellIndex >= shown.size()) {
                    return;
                }
                String target = shown.get(cellIndex);
                if (target.equals(dragKey)) {
                    return;
                }
                MenuTools.move(order, order.indexOf(dragKey), order.indexOf(target));
                render(); // saved once on release

                root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }

            void dragEnd() {
                if (dragKey != null) {
                    dragKey = null;
                    save();
                    render();
                }
            }
        }

        // ---- footer: Lá chắn · DNS · Cài đặt

        View footer() {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(12), 0, 0);
            row.addView(pillButton(VeloIcons.SHIELD, "Chặn quảng cáo", "Lá chắn", OverflowMenu.ACTION_SHIELDS), pillLp(1f, 0));
            row.addView(pillButton(VeloIcons.DNS, "DNS bảo mật", "DNS", OverflowMenu.ACTION_SECURE_DNS), pillLp(1f, 8));
            row.addView(pillButton(VeloIcons.SETTINGS, "Cài đặt", "Cài đặt", OverflowMenu.ACTION_SETTINGS), pillLp(1.2f, 8));
            if (VeloGlass.on(ctx)) {
                return row;
            }
            LinearLayout wrap = new LinearLayout(ctx);
            wrap.setOrientation(LinearLayout.VERTICAL);
            VeloTheme.hairline(wrap, st.incognito);
            ((LinearLayout.LayoutParams) wrap.getChildAt(0).getLayoutParams()).topMargin = dp(10);
            wrap.addView(row);
            return wrap;
        }

        LinearLayout.LayoutParams pillLp(float weight, int leftDp) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), weight);
            lp.leftMargin = dp(leftDp);
            return lp;
        }

        View pillButton(String icon, String description, String label, final int action) {
            TextView b = VeloTheme.text(ctx, label, 12.5f, textPri, true);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(VeloIcons.stroke(ctx, icon, 16, textPri), null, null, null);
            b.setCompoundDrawablePadding(dp(7));
            b.setPadding(dp(12), 0, dp(12), 0);
            b.setContentDescription(description);
            b.setBackground(VeloTheme.ripple(ctx, tileBg, 22f, dark));
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    act(action);
                }
            });
            VeloMotion.pressFeedback(b);
            return b;
        }
    }

    /** Tool grid that, while "Sắp xếp" is on, takes a dragging finger to reorder the tiles. */
    static final class EditGrid extends LinearLayout {
        Builder.ToolGrid grid;
        private float downX;
        private float downY;
        private boolean dragging;

        EditGrid(Context ctx) {
            super(ctx);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (grid == null || !grid.editing) {
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    dragging = false;
                    getParent().requestDisallowInterceptTouchEvent(true); // no sheet drag / scroll in edit mode
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && Math.hypot(ev.getX() - downX, ev.getY() - downY)
                            > VeloTheme.dp(getContext(), 8)) {
                        dragging = true;
                        grid.dragStart(grid.cellAt(downX, downY));
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (grid == null || !grid.editing) {
                return super.onTouchEvent(ev);
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    grid.dragOver(grid.cellAt(ev.getX(), ev.getY()));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    grid.dragEnd();
                    return true;
                default:
                    return true;
            }
        }
    }

    /** ScrollView that never grows past the live screen budget; adapts dynamically on Portrait/Landscape rotation. */
    static final class MaxHeightScroll extends ScrollView {
        private final int fallbackMaxH;

        MaxHeightScroll(Context ctx, int maxH) {
            super(ctx);
            this.fallbackMaxH = maxH;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int screenH = getResources().getDisplayMetrics().heightPixels;
            int liveMaxH = screenH > 0
                    ? Math.max(VeloTheme.dp(getContext(), 132),
                    Math.min(Math.round(screenH * 0.78f), screenH - VeloTheme.dp(getContext(), 148)))
                    : fallbackMaxH;
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            int limit = mode == MeasureSpec.UNSPECIFIED ? liveMaxH : Math.min(size, liveMaxH);
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
        }
    }
}

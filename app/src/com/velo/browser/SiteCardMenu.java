package com.velo.browser;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * 1.1.2 "Thẻ trang web": the ⋮ menu as a bottom sheet. On top sits a card for the page being viewed
 * (page colour, monogram, host, connection, ads blocked, bookmark star); under it one context hint, a
 * quick row, four per-site switches that act in place (the sheet stays open) and the tool grid.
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
        final VeloSheet sheet = new VeloSheet(ctx, st.incognito);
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
            this.tileBg = dark ? 0x1AFFFFFF : 0x0D17191F;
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
            body.addView(siteCard(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout content = new LinearLayout(ctx);
            content.setOrientation(LinearLayout.VERTICAL);

            FrameLayout hintSlot = new FrameLayout(ctx);
            content.addView(hintSlot, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            content.addView(quickRow());
            if (st.onWebPage) {
                content.addView(toggles());
            }
            TextView sec = VeloTheme.text(ctx, "Công cụ", 12.5f, textSec, true);
            sec.setPadding(dp(4), dp(14), 0, dp(2));
            content.addView(sec);
            content.addView(toolGrid());

            int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
            int maxH = Math.max(dp(240), Math.min(Math.round(screenH * 0.70f), screenH - dp(220)));
            MaxHeightScroll scroll = new MaxHeightScroll(ctx, maxH);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.setClipToPadding(false);
            scroll.addView(content);
            body.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            loadHint(hintSlot);
        }

        // ---- site card

        View siteCard() {
            String hostName = st.onWebPage ? UrlClassifier.formatDisplayHost(st.url) : "";
            int tint = st.onWebPage ? (st.tint != 0 ? st.tint : fallbackTint(hostName)) : accent;
            int surface = VeloTheme.surface(ctx, st.incognito);
            int start = PageTint.blend(surface, tint, dark ? 0.30f : 0.16f);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{start, surface});
            bg.setCornerRadius(dp(18));
            if (dark) {
                bg.setStroke(1, VeloTheme.divider(ctx, st.incognito));
            }

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(12), dp(12), dp(6), dp(12));
            card.setBackground(bg);
            card.setMinimumHeight(dp(68));

            FrameLayout mono = new FrameLayout(ctx);
            mono.setBackground(VeloTheme.rounded(ctx, tint, 13f, 0, 0));
            TextView letter = VeloTheme.text(ctx, st.onWebPage ? monogram(hostName) : "V", 19f,
                    PageTint.foregroundFor(tint), true);
            letter.setGravity(Gravity.CENTER);
            mono.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            card.addView(mono, new LinearLayout.LayoutParams(dp(44), dp(44)));

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, dp(6), 0);
            String head = st.onWebPage
                    ? (TextUtils.isEmpty(st.title) ? hostName : st.title)
                    : (st.incognito ? "Tab ẩn danh" : "Trang chủ Velo");
            TextView t1 = VeloTheme.text(ctx, head, 15.5f, textPri, true);
            t1.setSingleLine(true);
            t1.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t1);

            LinearLayout line2 = new LinearLayout(ctx);
            line2.setOrientation(LinearLayout.HORIZONTAL);
            line2.setGravity(Gravity.CENTER_VERTICAL);
            line2.setPadding(0, dp(5), 0, 0);
            String sub;
            if (st.onWebPage) {
                boolean https = st.url.startsWith("https://");
                boolean warn = !https || st.certAccepted;
                ImageView lock = new ImageView(ctx);
                lock.setImageDrawable(VeloIcons.stroke(ctx, warn ? VeloIcons.WARNING : VeloIcons.LOCK, 13,
                        warn ? 0xFFE0662B : textSec));
                line2.addView(lock, new LinearLayout.LayoutParams(dp(13), dp(13)));
                String conn = !https ? "Không an toàn" : (st.certAccepted ? "Chứng chỉ lỗi" : "An toàn");
                sub = hostName + " • " + conn;
            } else {
                sub = st.blockedTotal > 0
                        ? "Đã chặn " + st.blockedTotal + " quảng cáo và trình theo dõi"
                        : "Chặn quảng cáo đang bảo vệ bạn";
            }
            TextView t2 = VeloTheme.text(ctx, sub, 12.5f, textSec, false);
            t2.setSingleLine(true);
            t2.setEllipsize(TextUtils.TruncateAt.END);
            t2.setPadding(st.onWebPage ? dp(5) : 0, 0, 0, 0);
            line2.addView(t2, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            col.addView(line2);
            card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (st.onWebPage) {
                final ImageView star = new ImageView(ctx);
                paintStar(star, st.bookmarked);
                int p = dp(11);
                star.setPadding(p, p, p, p);
                star.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 22f, dark));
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
                card.addView(star, new LinearLayout.LayoutParams(dp(44), dp(44)));

                card.setContentDescription("Thông tin trang " + hostName);
                card.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        act(OverflowMenu.ACTION_SITE_INFO);
                    }
                });
                card.setForeground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 18f, dark));
            }
            return card;
        }

        void paintStar(ImageView star, boolean on) {
            star.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.STAR, 22, on ? accent : textPri));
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
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(VeloTheme.ripple(ctx, accentSoft, 14f, dark));
            row.setMinimumHeight(dp(46));
            String icon = h.kind == HINT_MEDIA ? VeloIcons.VOLUME
                    : h.kind == HINT_TRANSLATE ? VeloIcons.TRANSLATE
                    : h.kind == HINT_READER ? VeloIcons.BOOK
                    : h.kind == HINT_SUMMARY ? VeloIcons.SPARK : VeloIcons.REFRESH;
            ImageView ic = new ImageView(ctx);
            ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 18, accent));
            row.addView(ic, new LinearLayout.LayoutParams(dp(18), dp(18)));
            TextView tv = VeloTheme.text(ctx, h.text, 13f, textPri, false);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(dp(10), 0, dp(8), 0);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView go = VeloTheme.text(ctx, h.action, 13.5f, accent, true);
            row.addView(go);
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
            lp.topMargin = dp(10);
            slot.removeAllViews();
            slot.addView(row, lp);
            if (VeloMotion.enabled(ctx) && slot.isAttachedToWindow()) {
                row.setAlpha(0f);
                row.animate().alpha(1f).setDuration(VeloMotion.SMALL_MS).start();
            }
        }

        // ---- quick row

        View quickRow() {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setPadding(0, dp(10), 0, 0);
            row.addView(quick(VeloIcons.FORWARD, "Tiến tới", st.canGoForward, OverflowMenu.ACTION_FORWARD));
            row.addView(quick(st.loading ? VeloIcons.CLOSE : VeloIcons.REFRESH,
                    st.loading ? "Dừng tải" : "Tải lại", true, OverflowMenu.ACTION_RELOAD_OR_STOP));
            row.addView(quick(VeloIcons.FIND, "Tìm trong trang", st.onWebPage, OverflowMenu.ACTION_FIND_IN_PAGE));
            row.addView(quick(VeloIcons.DOWNLOAD, "Tải xuống", true, OverflowMenu.ACTION_DOWNLOADS));
            return row;
        }

        View quick(String icon, String label, boolean enabled, final int action) {
            LinearLayout c = new LinearLayout(ctx);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(dp(2), dp(6), dp(2), dp(4));
            c.setContentDescription(label);
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(VeloIcons.stroke(ctx, icon, 20, textPri));
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setBackground(VeloTheme.rounded(ctx, tileBg, 22f, 0, 0));
            c.addView(iv, new LinearLayout.LayoutParams(dp(44), dp(44)));
            TextView tv = VeloTheme.text(ctx, label, 11.5f, textSec, false);
            tv.setMaxLines(2);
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

        View weighted(View v) {
            v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return v;
        }

        // ---- per-site switches

        View toggles() {
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(0, dp(12), 0, 0);

            final Toggle shields = new Toggle(VeloIcons.SHIELD, "Chặn quảng cáo");
            final Toggle desktop = new Toggle(VeloIcons.MONITOR, "Bản máy tính");
            final Toggle translate = new Toggle(VeloIcons.TRANSLATE, "Tự dịch");
            final Toggle darkT = new Toggle(VeloIcons.MOON, "Tối trang");
            shields.set(st.shieldsOn, shieldsState(st.shieldsOn, st.blockedHere));
            desktop.set(st.desktop, desktopState(st.desktop, st.desktopRemembered));
            boolean trOn = st.translated || st.autoTranslate;
            translate.set(trOn, translateState(st.translated, st.autoTranslate));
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
            translate.view.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean on = host.toggleSiteTranslate();
                    st.translated = on;
                    st.autoTranslate = on && !st.incognito;
                    translate.set(on, on
                            ? (st.incognito ? "Đang dịch" : translateState(true, true))
                            : translateState(false, false));
                    translate.confirm(false);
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

            box.addView(pair(shields.view, desktop.view));
            View second = pair(translate.view, darkT.view);
            ((LinearLayout.LayoutParams) second.getLayoutParams()).topMargin = dp(8);
            box.addView(second);

            box.addView(textSizeRow());

            String site = UrlClassifier.formatDisplayHost(st.url);
            TextView note = VeloTheme.text(ctx, st.incognito
                    ? "Ẩn danh: lựa chọn chỉ dùng trong phiên này"
                    : "Velo nhớ mọi lựa chọn ở đây cho " + site, 11.5f, textSec, false);
            note.setPadding(dp(4), dp(8), dp(4), 0);
            note.setMaxLines(2);
            note.setEllipsize(TextUtils.TruncateAt.END);
            box.addView(note);
            return box;
        }

        /** (1.1.6) "Cỡ chữ": A−  [ 110% ]  A+ ; tapping the value goes back to 100 %. */
        View textSizeRow() {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(4), dp(6), dp(4));
            row.setBackground(VeloTheme.rounded(ctx, tileBg, 16f, 0, 0));
            TextView label = VeloTheme.text(ctx, "Cỡ chữ", 14f, textPri, true);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final TextView value = VeloTheme.text(ctx, st.textZoom + "%", 14f, st.textZoom == 100 ? textSec : accent, true);
            value.setGravity(Gravity.CENTER);
            value.setMinWidth(dp(64));
            value.setContentDescription("Cỡ chữ " + st.textZoom + " phần trăm, chạm để về mặc định");
            final View minus = zoomButton("A", 13f, -1, value);
            final View plus = zoomButton("A", 18f, 1, value);
            value.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyZoom(host.changeTextZoom(0), value);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            });
            row.addView(minus, new LinearLayout.LayoutParams(dp(44), dp(40)));
            row.addView(value);
            row.addView(plus, new LinearLayout.LayoutParams(dp(44), dp(40)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            row.setLayoutParams(lp);
            return row;
        }

        View zoomButton(String text, float size, final int dir, final TextView value) {
            TextView b = VeloTheme.text(ctx, text, size, textPri, true);
            b.setGravity(Gravity.CENTER);
            b.setContentDescription(dir > 0 ? "Chữ to hơn" : "Chữ nhỏ hơn");
            b.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 14f, dark));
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
            value.setTextColor(z == 100 ? textSec : accent);
            value.setContentDescription("Cỡ chữ " + z + " phần trăm, chạm để về mặc định");
        }

        View pair(View a, View b) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            LinearLayout.LayoutParams la = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            la.rightMargin = dp(4);
            LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lb.leftMargin = dp(4);
            row.addView(a, la);
            row.addView(b, lb);
            row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return row;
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
                view.setOrientation(LinearLayout.HORIZONTAL);
                view.setGravity(Gravity.CENTER_VERTICAL);
                view.setPadding(dp(12), dp(10), dp(10), dp(10));
                view.setMinimumHeight(dp(58));
                icon = new ImageView(ctx);
                view.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setPadding(dp(10), 0, 0, 0);
                label = VeloTheme.text(ctx, name, 13f, textPri, true);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                state = VeloTheme.text(ctx, "", 11.5f, textSec, false);
                state.setSingleLine(true);
                state.setEllipsize(TextUtils.TruncateAt.END);
                state.setPadding(0, dp(3), 0, 0);
                col.addView(label);
                col.addView(state);
                view.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                VeloMotion.pressFeedback(view);
            }

            void set(boolean on, String stateText) {
                view.setBackground(VeloTheme.ripple(ctx, on ? accentSoft : tileBg, 16f, dark));
                icon.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 22, on ? accent : textPri));
                label.setTextColor(on ? accent : textPri);
                state.setText(stateText);
                view.setContentDescription(name + ": " + stateText);
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    view.setStateDescription(on ? "Bật" : "Tắt");
                }
            }
        }

        // ---- tools grid

        View toolGrid() {
            Grid g = new Grid();
            if (!st.incognito) {
                g.add(VeloIcons.ASSISTANT, "Trợ lý Velo", OverflowMenu.ACTION_ASSISTANT, false, null);
            }
            g.add(st.incognito ? VeloIcons.TABS : VeloIcons.PLUS, st.incognito ? "Tab thường" : "Tab mới",
                    OverflowMenu.ACTION_NEW_TAB, false, null);
            g.add(VeloIcons.INCOGNITO, st.incognito ? "Tab ẩn danh mới" : "Tab ẩn danh",
                    OverflowMenu.ACTION_NEW_INCOGNITO_TAB, false, null);
            g.add(VeloIcons.CLOCK, "Lịch sử", OverflowMenu.ACTION_HISTORY, false, null);
            g.add(VeloIcons.BOOKMARK, "Dấu trang", OverflowMenu.ACTION_BOOKMARKS, false, null);
            if (st.onWebPage) {
                g.add(VeloIcons.BOOK, "Chế độ đọc", OverflowMenu.ACTION_READER, false, null);
                g.add(VeloIcons.READ_ALOUD, "Đọc to trang", OverflowMenu.ACTION_READ_ALOUD, false, null);
            }
            if (st.onWebPage && !st.incognito) {
                g.add(VeloIcons.SPARK, "Hỏi về trang", OverflowMenu.ACTION_GEMINI, false, null);
            }
            if (st.onWebPage) {
                g.add(VeloIcons.VIDEO, "Tải video", OverflowMenu.ACTION_VIDEO_TOOLS, st.videoAvailable, null);
            }
            if (st.onWebPage && st.appName != null) {
                g.add(VeloIcons.EXTERNAL, "Mở trong " + st.appName, OverflowMenu.ACTION_OPEN_IN_APP, false, null);
            }
            g.add(VeloIcons.VOLUME, "Âm thanh & phát nhạc", OverflowMenu.ACTION_MEDIA, false, null);
            g.add(VeloIcons.PAGE, "Lưu trang & ngoại tuyến", OverflowMenu.ACTION_SAVE_PAGE, false, null);
            if (st.onWebPage) {
                g.add(VeloIcons.TARGET, "Ẩn phần tử trên trang", OverflowMenu.ACTION_ZAPPER, false, null);
            } else {
                g.add(VeloIcons.MONITOR, "Trang web cho máy tính", OverflowMenu.ACTION_TOGGLE_DESKTOP,
                        st.desktop, null);
                g.add(VeloIcons.MOON, "Làm tối trang web", OverflowMenu.ACTION_TOGGLE_WEB_DARK, st.webDark, null);
            }
            g.add(VeloIcons.SHIELD, "Chặn quảng cáo", OverflowMenu.ACTION_SHIELDS, false,
                    OverflowMenu.formatBadge(st.blockedTotal));
            g.add(VeloIcons.DNS, "DNS bảo mật", OverflowMenu.ACTION_SECURE_DNS, false, null);
            g.add(VeloIcons.SETTINGS, "Cài đặt", OverflowMenu.ACTION_SETTINGS, false, null);
            return g.finish();
        }

        final class Grid {
            static final int COLUMNS = 4;
            final LinearLayout root = new LinearLayout(ctx);
            LinearLayout row;
            int inRow;

            Grid() {
                root.setOrientation(LinearLayout.VERTICAL);
            }

            void add(String icon, String label, final int action, boolean on, String badge) {
                if (row == null || inRow == COLUMNS) {
                    row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setBaselineAligned(false);
                    root.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    inRow = 0;
                }
                LinearLayout c = new LinearLayout(ctx);
                c.setOrientation(LinearLayout.VERTICAL);
                c.setGravity(Gravity.CENTER_HORIZONTAL);
                c.setPadding(dp(2), dp(8), dp(2), dp(6));
                c.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 16f, dark));
                c.setContentDescription(badge != null ? label + ", " + badge : label);

                FrameLayout tile = new FrameLayout(ctx);
                tile.setBackground(VeloTheme.rounded(ctx, on ? accentSoft : tileBg, 16f, 0, 0));
                ImageView ic = new ImageView(ctx);
                ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 22, on ? accent : textPri));
                tile.addView(ic, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
                if (badge != null) {
                    TextView b = VeloTheme.text(ctx, badge, 9.5f, 0xFFFFFFFF, true);
                    b.setPadding(dp(5), dp(1), dp(5), dp(1));
                    b.setBackground(VeloTheme.rounded(ctx, accent, 8f, 0, 0));
                    tile.addView(b, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END));
                }
                c.addView(tile, new LinearLayout.LayoutParams(dp(50), dp(50)));

                TextView tv = VeloTheme.text(ctx, label, 11.5f, on ? accent : textPri, false);
                tv.setGravity(Gravity.CENTER_HORIZONTAL);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setLineSpacing(0f, 0.95f);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin = dp(6);
                c.addView(tv, tlp);
                c.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        act(action);
                    }
                });
                VeloMotion.pressFeedback(c);
                row.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                inRow++;
            }

            View finish() {
                if (row != null) {
                    while (inRow < COLUMNS) {
                        row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                        inRow++;
                    }
                }
                return root;
            }
        }
    }

    /** ScrollView that never grows past {@code maxH}; the sheet's drag-to-close respects its scroll. */
    static final class MaxHeightScroll extends ScrollView {
        private final int maxH;

        MaxHeightScroll(Context ctx, int maxH) {
            super(ctx);
            this.maxH = maxH;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            int limit = mode == MeasureSpec.UNSPECIFIED ? maxH : Math.min(size, maxH);
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
        }
    }
}

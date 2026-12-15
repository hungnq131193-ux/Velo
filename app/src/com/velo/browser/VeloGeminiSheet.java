package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 1.1.8 Gemini sheet: page summary (streamed), follow-up questions about the page, quick prompts,
 * read-aloud of the answer and, on YouTube, a video summary whose [mm:ss] marks seek the video.
 *
 * <p>1.2.3: the conversation itself moved to {@link VeloAssistantActivity} (same look as Trợ lý Velo, voice
 * questions); this class keeps the key connection flow, consent and the markdown renderer.
 */
public final class VeloGeminiSheet {

    private static final String TAG = "VeloGeminiSheet";
    static final String GEMINI_APP_PACKAGE = "com.google.android.apps.bard";

    /** What the browser hands to the sheet. */
    public static final class Page {
        public final String title;
        public final String url;
        public final String text;
        /** Watch URL when the page is a YouTube video, else null. */
        public final String youtubeUrl;

        public Page(String title, String url, String text, String youtubeUrl) {
            this.title = title == null ? "" : title;
            this.url = url == null ? "" : url;
            this.text = text == null ? "" : text;
            this.youtubeUrl = youtubeUrl;
        }
    }

    public interface Host {
        /** Seek the video on the current page (YouTube summary marks). */
        void seekVideoTo(int seconds);

        /** Open a URL in a new tab. */
        void openInNewTab(String url);
    }

    // ------------------------------------------------------------------ light markdown (pure, tested)

    /** Rendered answer: plain text plus [start,end) ranges for bold text and for [mm:ss] marks. */
    static final class Rendered {
        final String text;
        final List<int[]> bold = new ArrayList<int[]>();
        /** {start, end, seconds} */
        final List<int[]> marks = new ArrayList<int[]>();

        Rendered(String text) {
            this.text = text;
        }
    }

    /**
     * Turns Gemini's markdown into phone-friendly text: "* "/"- " bullets become "• ", "#" headings lose
     * their hashes, "**bold**" keeps its range, and [mm:ss] marks are recorded for tapping.
     */
    static Rendered render(String md) {
        StringBuilder out = new StringBuilder(md == null ? 0 : md.length());
        List<int[]> bold = new ArrayList<int[]>();
        String[] lines = (md == null ? "" : md.replace("\r", "").replaceAll("\n{3,}", "\n\n")).split("\n", -1);
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            String t = line.trim();
            String expanded = line.replace("\t", "    ");
            int indent = expanded.length() - expanded.replaceAll("^ +", "").length();
            boolean heading = false;
            if (t.startsWith("#")) {
                t = t.replaceAll("^#+\\s*", "");
                heading = true;
            } else if (t.startsWith("* ") || t.startsWith("- ") || t.startsWith("• ")) {
                t = (indent >= 2 ? "    ◦ " : "• ") + t.substring(2).trim();
            }
            int lineStart = out.length();
            // inline **bold**
            int i = 0;
            while (i < t.length()) {
                int open = t.indexOf("**", i);
                if (open < 0) {
                    out.append(t, i, t.length());
                    break;
                }
                int close = t.indexOf("**", open + 2);
                if (close < 0) {
                    out.append(t, i, t.length());
                    break;
                }
                out.append(t, i, open);
                int bs = out.length();
                out.append(t, open + 2, close);
                bold.add(new int[]{bs, out.length()});
                i = close + 2;
            }
            if (heading && out.length() > lineStart) {
                bold.add(new int[]{lineStart, out.length()});
            }
            if (li < lines.length - 1) {
                out.append('\n');
            }
        }
        String text = out.toString();
        Rendered r = new Rendered(text);
        r.bold.addAll(bold);
        // [mm:ss] / [h:mm:ss] marks
        int from = 0;
        while (true) {
            int a = text.indexOf('[', from);
            if (a < 0) {
                break;
            }
            int b = text.indexOf(']', a);
            if (b < 0 || b - a > 9) {
                from = a + 1;
                continue;
            }
            int sec = VeloGemini.parseTimestamp(text.substring(a, b + 1));
            if (sec >= 0) {
                r.marks.add(new int[]{a, b + 1, sec});
            }
            from = b + 1;
        }
        return r;
    }

    // ------------------------------------------------------------------ UI

    /** Opens the sheet. Shows the connect card when no key is saved. */
    public static void show(Activity act, Page page, Host host) {
        if (act == null || act.isFinishing()) {
            return;
        }
        if (!VeloGemini.isConnected(act)) {
            showConnect(act, page);
            return;
        }
        if (!VeloGemini.hasConsent(act)) {
            askConsent(act, page, host);
            return;
        }
        // 1.2.3: the page questions open in the Velo assistant (chat thread, voice, read-aloud)
        VeloAssistantActivity.launchForPage(act, page, host);
    }

    private static void askConsent(final Activity act, final Page page, final Host host) {
        new AlertDialog.Builder(act)
                .setTitle("Gửi trang tới Gemini?")
                .setMessage("Nội dung trang đang xem sẽ được gửi tới Google Gemini để tóm tắt và trả lời câu hỏi. "
                        + "Với key miễn phí, Google có thể dùng dữ liệu này để cải thiện sản phẩm.\n\n"
                        + "Velo không gửi gì khi bạn chưa bấm, không gửi từ tab ẩn danh, trang ngân hàng hay trang "
                        + "đăng nhập.")
                .setPositiveButton("Đồng ý", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        VeloGemini.setConsent(act);
                        show(act, page, host);
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    /** Explains the free key and offers AI Studio, pasting a key, or the Gemini app. */
    public static void showConnect(final Activity act, final Page page) {
        final Dialog d = bottomDialog(act);
        boolean dk = VeloTheme.isDark(act, false);
        LinearLayout sheet = sheetRoot(act);
        sheet.addView(header(act, "Kết nối Gemini", "Miễn phí bằng tài khoản Google của bạn"));
        TextView body = VeloTheme.text(act,
                "1. Mở Google AI Studio (đã đăng nhập sẵn trong Velo).\n"
                        + "2. Bấm \"Create API key\" rồi bấm Sao chép.\n"
                        + "3. Quay lại Velo: key được nhận tự động.\n\n"
                        + "Key được mã hóa trên máy. Velo không dùng cookie đăng nhập Google cho AI.",
                13.5f, VeloTheme.textSecondary(act, false), false);
        body.setLineSpacing(0f, 1.25f);
        body.setPadding(0, VeloTheme.dp(act, 10), 0, VeloTheme.dp(act, 6));
        sheet.addView(body);
        sheet.addView(button(act, VeloIcons.EXTERNAL, "Mở Google AI Studio", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                VeloGemini.markConnectPending(act);
                Intent i = new Intent(act, VeloBrowserActivity.class);
                i.putExtra(VeloBrowserActivity.EXTRA_INITIAL_URL, VeloGemini.AI_STUDIO_KEY_URL);
                i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                act.startActivity(i);
            }
        }));
        sheet.addView(button(act, VeloIcons.COPY, "Dán key đã sao chép", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                promptPasteKey(act);
            }
        }));
        if (page != null && !TextUtils.isEmpty(page.url)) {
            sheet.addView(button(act, VeloIcons.SHARE, "Hỏi trong app Gemini (không cần key)", false,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            d.dismiss();
                            askInGeminiApp(act, page);
                        }
                    }));
        }
        showSheet(d, sheet);
    }

    /** Dialog with an input prefilled from the clipboard when it holds a key. */
    public static void promptPasteKey(final Activity act) {
        promptPasteKey(act, null);
    }

    /** 1.2.3: {@code onConnected} runs on the main thread once the key is verified and saved. */
    public static void promptPasteKey(final Activity act, final Runnable onConnected) {
        final EditText et = new EditText(act);
        et.setSingleLine(true);
        et.setHint("AQ.… (hoặc AIza…)");
        String clip = readClipboard(act);
        String found = VeloGemini.findKey(clip);
        if (found != null) {
            et.setText(found);
        }
        FrameLayout box = new FrameLayout(act);
        int p = VeloTheme.dp(act, 20);
        box.setPadding(p, VeloTheme.dp(act, 8), p, 0);
        box.addView(et);
        new AlertDialog.Builder(act)
                .setTitle("Key Gemini API")
                .setView(box)
                .setPositiveButton("Lưu", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        verifyAndSave(act, et.getText().toString(), onConnected);
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    /** Called when Velo comes back to the front after "Mở Google AI Studio": offers the copied key. */
    public static void maybeOfferClipboardKey(final Activity act) {
        if (act == null || VeloGemini.isConnected(act) || !VeloGemini.isConnectPending(act)) {
            return;
        }
        final String key = VeloGemini.findKey(readClipboard(act));
        if (key == null) {
            return;
        }
        VeloGemini.clearConnectPending(act);
        new AlertDialog.Builder(act)
                .setTitle("Dùng key Gemini vừa sao chép?")
                .setMessage("Key: " + key.substring(0, 8) + "…" + key.substring(key.length() - 4))
                .setPositiveButton("Kết nối", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        verifyAndSave(act, key, null);
                    }
                })
                .setNegativeButton("Không", null)
                .show();
    }

    private static void verifyAndSave(final Activity act, final String key, final Runnable onConnected) {
        final Context app = act.getApplicationContext();
        Toast.makeText(act, "Đang kiểm tra key…", Toast.LENGTH_SHORT).show();
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                final String err = VeloGemini.verifyAndSave(app, key);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (err == null) {
                            clearClipboardIfKey(app, key);
                            Toast.makeText(app, "Đã kết nối Gemini. Gọi Trợ lý Velo hoặc mở menu › Hỏi về trang.",
                                    Toast.LENGTH_LONG).show();
                            if (onConnected != null) {
                                onConnected.run();
                            }
                        } else {
                            Toast.makeText(app, err, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });
    }

    /** Hands the page to the Gemini app (or gemini.google.com) without any key. */
    public static void askInGeminiApp(Activity act, Page page) {
        String prompt = (page.youtubeUrl != null ? "Tóm tắt video này: " : "Tóm tắt trang này: ") + page.url;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, prompt);
        send.setPackage(GEMINI_APP_PACKAGE);
        try {
            if (send.resolveActivity(act.getPackageManager()) != null) {
                act.startActivity(send);
                return;
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "gemini app", e);
        }
        ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Gemini", prompt));
        }
        Toast.makeText(act, "Đã chép câu hỏi: dán vào ô chat Gemini", Toast.LENGTH_LONG).show();
        Intent i = new Intent(act, VeloBrowserActivity.class);
        i.putExtra(VeloBrowserActivity.EXTRA_INITIAL_URL, "https://gemini.google.com/app");
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        act.startActivity(i);
    }

    static String readClipboard(Context ctx) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null
                    || cm.getPrimaryClip().getItemCount() == 0) {
                return null;
            }
            CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
            return t != null ? t.toString() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    static void clearClipboardIfKey(Context ctx, String key) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            String cur = readClipboard(ctx);
            if (cm != null && cur != null && cur.contains(key)) {
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    cm.clearPrimaryClip();
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""));
                }
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "clipboard clear", e);
        }
    }

    // ------------------------------------------------------------------ small views

    private static View header(Context ctx, String title, String sub) {
        return header(ctx, VeloIcons.SPARK, title, sub);
    }

    static View header(Context ctx, String icon, String title, String sub) {
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = new ImageView(ctx);
        if (VeloIcons.SPARK.equals(icon)) {
            ic.setImageDrawable(VeloAssistantFx.avatar(ctx, 34, VeloAssistantFx.PALETTE_ASSISTANT));
        } else {
            ic.setImageDrawable(VeloIcons.chipLayer(ctx, icon, 36, 8,
                    VeloTheme.accent(ctx, false), VeloTheme.accentSoft(ctx, false)));
        }
        head.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 36)));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(VeloTheme.dp(ctx, 12), 0, 0, 0);
        col.addView(VeloTheme.text(ctx, title, 16.5f, VeloTheme.textPrimary(ctx, false), true));
        TextView s = VeloTheme.text(ctx, sub, 12f, VeloTheme.textSecondary(ctx, false), false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(s);
        head.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return head;
    }

    static View button(Context ctx, String icon, String label, boolean primary, View.OnClickListener l) {
        boolean dk = VeloTheme.isDark(ctx, false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 48));
        row.setPadding(VeloTheme.dp(ctx, 14), VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 14), VeloTheme.dp(ctx, 10));
        int fill = primary ? VeloTheme.accent(ctx, false) : VeloTheme.surface(ctx, false);
        int fg = primary ? Color.WHITE : VeloTheme.textPrimary(ctx, false);
        row.setBackground(VeloTheme.ripple(ctx, fill, 14f, dk));
        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 20, fg));
        row.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 20), VeloTheme.dp(ctx, 20)));
        TextView t = VeloTheme.text(ctx, label, 14.5f, fg, true);
        t.setPadding(VeloTheme.dp(ctx, 12), 0, 0, 0);
        row.addView(t);
        row.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = VeloTheme.dp(ctx, 8);
        row.setLayoutParams(lp);
        return row;
    }

    static Dialog bottomDialog(Context ctx) {
        Dialog d = new Dialog(ctx);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.45f;
            w.setAttributes(lp);
        }
        d.setCanceledOnTouchOutside(true);
        return d;
    }

    static LinearLayout sheetRoot(Context ctx) {
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        boolean dk = VeloTheme.isDark(ctx, false);
        // 1.2.3: the same aurora card as Trợ lý Velo, grounded square at the bottom screen edge
        sheet.setBackground(new VeloAssistantFx.Aurora(ctx, dk ? 0xFF11131B : 0xFFFFFFFF, dk, 26f,
                VeloAssistantFx.PALETTE_ASSISTANT).squareBottom());
        int p = VeloTheme.dp(ctx, 18);
        sheet.setPadding(p, VeloTheme.dp(ctx, 12), p, VeloTheme.dp(ctx, 18));
        View handle = new View(ctx);
        handle.setBackground(VeloTheme.rounded(ctx, VeloTheme.divider(ctx, false), 99f, 0, 0));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = VeloTheme.dp(ctx, 12);
        sheet.addView(handle, hlp);
        return sheet;
    }

    static void showSheet(final Dialog d, final View sheet) {
        Context ctx = sheet.getContext();
        final int basePadBottom = sheet.getPaddingBottom();
        FrameLayout frame = new FrameLayout(ctx);
        frame.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        frame.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets insets) {
                int nav = android.os.Build.VERSION.SDK_INT >= 30
                        ? insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                        : insets.getSystemWindowInsetBottom();
                sheet.setPadding(sheet.getPaddingLeft(), sheet.getPaddingTop(), sheet.getPaddingRight(),
                        basePadBottom + Math.max(0, nav));
                return insets;
            }
        });
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.addView(sheet, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        frame.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        d.setContentView(frame, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        Window w = d.getWindow();
        if (w != null) {
            w.setWindowAnimations(0);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            }
        }
        d.show();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            w.setGravity(Gravity.BOTTOM);
        }
        VeloSheet.animateIn(scroll);
    }
}

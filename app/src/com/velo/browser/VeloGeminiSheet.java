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

    private final Activity act;
    private final boolean dark;
    private final Page page;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<VeloGemini.Turn> turns = new ArrayList<VeloGemini.Turn>();
    private final StringBuilder transcript = new StringBuilder();
    private AtomicBoolean cancel = new AtomicBoolean(false);
    private Dialog dialog;
    private TextView answer;
    private ScrollView answerScroll;
    private ProgressBar spinner;
    private EditText input;
    private View sendBtn;
    private boolean busy;
    private String lastAnswer = "";
    private VeloSpeech speech;

    private VeloGeminiSheet(Activity act, Page page, Host host) {
        this.act = act;
        this.page = page;
        this.host = host;
        this.dark = VeloTheme.isDark(act, false);
    }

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
        new VeloGeminiSheet(act, page, host).open(page.youtubeUrl != null ? VeloGemini.PROMPT_VIDEO
                : VeloGemini.PROMPT_SUMMARY);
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
                        verifyAndSave(act, et.getText().toString());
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
                        verifyAndSave(act, key);
                    }
                })
                .setNegativeButton("Không", null)
                .show();
    }

    private static void verifyAndSave(final Activity act, final String key) {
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
                            Toast.makeText(app, "Đã kết nối Gemini. Mở menu › Hỏi Gemini trên trang bất kỳ.",
                                    Toast.LENGTH_LONG).show();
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

    // ------------------------------------------------------------------ the answer sheet

    private void open(String firstPrompt) {
        dialog = bottomDialog(act);
        LinearLayout sheet = sheetRoot(act);
        sheet.addView(header(act, page.youtubeUrl != null ? "Gemini • Video" : "Gemini",
                TextUtils.isEmpty(page.title) ? UrlClassifier.extractHost(page.url) : page.title));

        HorizontalScrollView chipsScroll = new HorizontalScrollView(act);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(act);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, VeloTheme.dp(act, 10), 0, VeloTheme.dp(act, 4));
        if (page.youtubeUrl != null) {
            chips.addView(chip("Tóm tắt video", VeloGemini.PROMPT_VIDEO));
        }
        chips.addView(chip("Tóm tắt", VeloGemini.PROMPT_SUMMARY));
        chips.addView(chip("Số liệu chính", "Liệt kê các con số, ngày tháng, tên riêng quan trọng trong trang và ý nghĩa của chúng."));
        chips.addView(chip("Giải thích dễ hiểu", "Giải thích nội dung trang này thật dễ hiểu, như cho người không chuyên."));
        chips.addView(chip("Có đáng tin?", "Trang này có dấu hiệu lừa đảo, quảng cáo trá hình hay thông tin sai lệch không? "
                + "Nêu dấu hiệu cụ thể và mức độ đáng tin."));
        chips.addView(chip("Dịch & tóm tắt", "Tóm tắt trang bằng tiếng Việt, giữ nguyên thuật ngữ quan trọng kèm nghĩa."));
        chipsScroll.addView(chips);
        sheet.addView(chipsScroll);

        answerScroll = new ScrollView(act);
        answerScroll.setFillViewport(false);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        spinner = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        spinner.setIndeterminate(true);
        col.addView(spinner, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, VeloTheme.dp(act, 4)));
        answer = VeloTheme.text(act, "", 15f, VeloTheme.textPrimary(act, false), false);
        answer.setLineSpacing(0f, 1.3f);
        answer.setTextIsSelectable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            answer.setDefaultFocusHighlightEnabled(false); // no grey block over the answer when the sheet opens
        }
        answer.setMovementMethod(LinkMovementMethod.getInstance());
        answer.setPadding(0, VeloTheme.dp(act, 8), 0, VeloTheme.dp(act, 8));
        col.addView(answer);
        answerScroll.addView(col);
        answerMaxH = (int) (act.getResources().getDisplayMetrics().heightPixels * 0.52f);
        sheet.addView(answerScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, answerMaxH));

        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(smallAction(VeloIcons.VOLUME, "Đọc to", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                readAloud();
            }
        }));
        actions.addView(smallAction(VeloIcons.COPY, "Sao chép", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && !lastAnswer.isEmpty()) {
                    cm.setPrimaryClip(ClipData.newPlainText("Gemini", render(lastAnswer).text));
                    Toast.makeText(act, "Đã sao chép", Toast.LENGTH_SHORT).show();
                }
            }
        }));
        actions.addView(smallAction(VeloIcons.SHARE, "Chia sẻ", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (lastAnswer.isEmpty()) {
                    return;
                }
                Intent s = new Intent(Intent.ACTION_SEND);
                s.setType("text/plain");
                s.putExtra(Intent.EXTRA_TEXT, render(lastAnswer).text + "\n\n" + page.url);
                act.startActivity(Intent.createChooser(s, "Chia sẻ tóm tắt"));
            }
        }));
        sheet.addView(actions);

        LinearLayout ask = new LinearLayout(act);
        ask.setOrientation(LinearLayout.HORIZONTAL);
        ask.setGravity(Gravity.CENTER_VERTICAL);
        ask.setBackground(VeloTheme.rounded(act, VeloTheme.surface(act, false), 22f, 1, VeloTheme.divider(act, false)));
        ask.setPadding(VeloTheme.dp(act, 14), 0, VeloTheme.dp(act, 4), 0);
        input = new EditText(act);
        input.setHint(page.youtubeUrl != null ? "Hỏi về video này…" : "Hỏi về trang này…");
        input.setTextSize(15f);
        input.setTextColor(VeloTheme.textPrimary(act, false));
        input.setHintTextColor(VeloTheme.textSecondary(act, false));
        input.setBackground(null);
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setRawInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                if (id == EditorInfo.IME_ACTION_SEND) {
                    sendQuestion();
                    return true;
                }
                return false;
            }
        });
        ask.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView send = new ImageView(act);
        send.setImageDrawable(VeloIcons.chipLayer(act, VeloIcons.SEND, 40, 9,
                VeloTheme.accent(act, false), VeloTheme.accentSoft(act, false)));
        send.setContentDescription("Gửi câu hỏi");
        send.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendQuestion();
            }
        });
        sendBtn = send;
        ask.addView(send, new LinearLayout.LayoutParams(VeloTheme.dp(act, 40), VeloTheme.dp(act, 40)));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = VeloTheme.dp(act, 8);
        sheet.addView(ask, alp);

        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                cancel.set(true);
                if (speech != null) {
                    speech.release();
                    speech = null;
                }
            }
        });
        showSheet(dialog, sheet);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
            fitAboveKeyboard(w, sheet);
        }
        ask(firstPrompt, false);
    }

    private int answerMaxH;
    private int sheetBasePadBottom = -1;

    /**
     * 1.2.0: the answer box was a fixed 52% of the screen, so with the keyboard up the sheet no longer
     * fit and the keyboard covered the conversation. Keep the whole sheet above the keyboard (also
     * where the window is not resized for it) and give the answer box the room that is left.
     */
    private void fitAboveKeyboard(final Window w, final LinearLayout sheet) {
        final View decor = w.getDecorView();
        sheetBasePadBottom = sheet.getPaddingBottom();
        decor.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            private int lastIme = -1;

            @Override
            public void onGlobalLayout() {
                if (answerScroll == null || dialog == null || !dialog.isShowing()) {
                    return;
                }
                android.graphics.Rect vis = new android.graphics.Rect();
                decor.getWindowVisibleDisplayFrame(vis);
                int[] loc = new int[2];
                decor.getLocationOnScreen(loc);
                int windowBottom = loc[1] + decor.getHeight();
                int screenH = decor.getRootView().getResources().getDisplayMetrics().heightPixels;
                int imeH = Math.max(0, screenH - vis.bottom);
                boolean imeUp = imeH > screenH / 6;
                // the part of the window the keyboard sits on (0 when the window was resized for it)
                int covered = imeUp ? Math.max(0, windowBottom - vis.bottom) : 0;
                int pad = sheetBasePadBottom + covered;
                int rest = sheet.getHeight() - answerScroll.getHeight() - sheet.getPaddingBottom() + pad;
                int room = vis.bottom - vis.top - VeloTheme.dp(act, 16) - rest;
                int want = imeUp ? Math.max(VeloTheme.dp(act, 96), Math.min(answerMaxH, room)) : answerMaxH;
                boolean changed = false;
                if (sheet.getPaddingBottom() != pad) {
                    sheet.setPadding(sheet.getPaddingLeft(), sheet.getPaddingTop(), sheet.getPaddingRight(), pad);
                    changed = true;
                }
                ViewGroup.LayoutParams lp = answerScroll.getLayoutParams();
                if (Math.abs(lp.height - want) > 2) {
                    lp.height = want;
                    answerScroll.setLayoutParams(lp);
                    changed = true;
                }
                if (imeUp != (lastIme > 0)) {
                    lastIme = imeUp ? 1 : 0;
                    if (imeUp) {
                        // the latest answer stays in sight while typing the next question
                        answerScroll.post(new Runnable() {
                            @Override
                            public void run() {
                                scrollAnswerToEnd();
                                // the resize for the keyboard can drop focus: typing must still land here
                                if (!input.hasFocus()) {
                                    input.requestFocus();
                                    input.setSelection(input.length());
                                }
                            }
                        });
                    }
                }
                if (changed) {
                    sheet.requestLayout();
                }
            }
        });
    }

    /**
     * 1.2.0: ScrollView.fullScroll with FOCUS_DOWN also moved focus to the (selectable) answer text, so the
     * question box lost it: the keyboard stayed up but typing went nowhere. Scroll only.
     */
    private void scrollAnswerToEnd() {
        if (answerScroll == null || answerScroll.getChildCount() == 0) {
            return;
        }
        int end = answerScroll.getChildAt(0).getHeight() - answerScroll.getHeight();
        answerScroll.scrollTo(0, Math.max(0, end));
    }

    private void sendQuestion() {
        String q = input.getText().toString().trim();
        if (q.isEmpty() || busy) {
            return;
        }
        input.setText("");
        // 1.2.0: the keyboard goes down so the answer gets the full sheet
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
                act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
        ask(q, true);
    }

    /** Sends {@code prompt}; {@code followUp} keeps the conversation, otherwise starts a fresh one. */
    private void ask(String prompt, final boolean followUp) {
        if (busy) {
            cancel.set(true);
        }
        cancel = new AtomicBoolean(false);
        final AtomicBoolean myCancel = cancel;
        final String before = transcript.toString();
        if (!followUp) {
            turns.clear();
            transcript.setLength(0);
        } else if (transcript.length() > 0) {
            transcript.append("\n\n**Bạn:** ").append(prompt).append("\n\n");
        }
        turns.add(new VeloGemini.Turn(true, prompt));
        final String cacheKey = followUp ? null
                : VeloGemini.cacheKey(page.url + "|" + page.text.length(), prompt);
        final String prefix = transcript.toString();
        String cached = cacheKey != null ? VeloGemini.cached(cacheKey) : null;
        if (cached != null) {
            finishAnswer(prefix, cached);
            return;
        }
        setBusy(true);
        showText(prefix + "…");
        final boolean video = page.youtubeUrl != null && VeloGemini.PROMPT_VIDEO.equals(turns.get(0).text);
        final String body = VeloGemini.buildBody(page.title, page.url,
                video ? null : VeloGemini.trimForPrompt(page.text, VeloGemini.MAX_PAGE_CHARS),
                video ? page.youtubeUrl : null, turns);
        final Context app = act.getApplicationContext();
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                VeloGemini.stream(app, body, cacheKey, myCancel, new VeloGemini.StreamListener() {
                    @Override
                    public void onText(final String fullText) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!myCancel.get()) {
                                    showText(prefix + fullText);
                                }
                            }
                        });
                    }

                    @Override
                    public void onDone(final String fullText, String model) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!myCancel.get()) {
                                    finishAnswer(prefix, fullText);
                                }
                            }
                        });
                    }

                    @Override
                    public void onError(final String message) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (myCancel.get()) {
                                    return;
                                }
                                setBusy(false);
                                turns.remove(turns.size() - 1);
                                transcript.setLength(0);
                                if (followUp) {
                                    transcript.append(before);
                                }
                                showText(prefix + "Lỗi: " + message);
                            }
                        });
                    }
                });
            }
        });
    }

    private void finishAnswer(String prefix, String text) {
        setBusy(false);
        lastAnswer = text;
        turns.add(new VeloGemini.Turn(false, text));
        transcript.setLength(0);
        transcript.append(prefix).append(text);
        showText(transcript.toString());
    }

    private void setBusy(boolean b) {
        busy = b;
        if (spinner != null) {
            spinner.setVisibility(b ? View.VISIBLE : View.GONE);
        }
        if (sendBtn != null) {
            sendBtn.setAlpha(b ? 0.4f : 1f);
        }
    }

    private void showText(String md) {
        if (answer == null) {
            return;
        }
        Rendered r = render(md);
        SpannableStringBuilder sb = new SpannableStringBuilder(r.text);
        for (int[] b : r.bold) {
            if (b[0] < b[1] && b[1] <= sb.length()) {
                sb.setSpan(new StyleSpan(Typeface.BOLD), b[0], b[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (page.youtubeUrl != null && host != null) {
            final int accent = VeloTheme.accent(act, false);
            for (final int[] m : r.marks) {
                if (m[1] > sb.length()) {
                    continue;
                }
                sb.setSpan(new ClickableSpan() {
                    @Override
                    public void onClick(View widget) {
                        host.seekVideoTo(m[2]);
                        if (dialog != null) {
                            dialog.dismiss();
                        }
                    }

                    @Override
                    public void updateDrawState(TextPaint ds) {
                        ds.setColor(accent);
                        ds.setUnderlineText(false);
                        ds.setFakeBoldText(true);
                    }
                }, m[0], m[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        boolean atBottom = answerScroll != null
                && answerScroll.getScrollY() + answerScroll.getHeight() >= answer.getHeight() - VeloTheme.dp(act, 24);
        answer.setText(sb);
        if (atBottom && answerScroll != null) {
            answerScroll.post(new Runnable() {
                @Override
                public void run() {
                    scrollAnswerToEnd();
                }
            });
        }
    }

    private void readAloud() {
        if (lastAnswer.isEmpty()) {
            return;
        }
        if (speech == null) {
            speech = new VeloSpeech(act, new VeloSpeech.Listener() {
                @Override
                public void onItemStart(int index) {
                }

                @Override
                public void onFinished() {
                }

                @Override
                public void onNotice(String message) {
                    Toast.makeText(act, message, Toast.LENGTH_SHORT).show();
                }
            });
        }
        List<String> paras = new ArrayList<String>();
        for (String p : render(lastAnswer).text.split("\n")) {
            String t = p.replace("•", "").replace("◦", "").trim();
            if (!t.isEmpty()) {
                paras.add(t);
            }
        }
        int voice = VeloConfig.getSpeechVoice(act);
        speech.speak(paras, 0, "", voice == VeloConfig.SPEECH_VOICE_MALE, 1f,
                voice != VeloConfig.SPEECH_VOICE_SYSTEM, true);
    }

    // ------------------------------------------------------------------ small views

    private TextView chip(final String label, final String prompt) {
        TextView c = VeloTheme.text(act, label, 13f, VeloTheme.accent(act, false), true);
        c.setPadding(VeloTheme.dp(act, 12), VeloTheme.dp(act, 7), VeloTheme.dp(act, 12), VeloTheme.dp(act, 7));
        c.setBackground(VeloTheme.rounded(act, VeloTheme.accentSoft(act, false), 99f, 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = VeloTheme.dp(act, 8);
        c.setLayoutParams(lp);
        c.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (speech != null) {
                    speech.stop();
                }
                ask(prompt, false);
            }
        });
        return c;
    }

    private View smallAction(String icon, String label, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(VeloTheme.dp(act, 10), VeloTheme.dp(act, 8), VeloTheme.dp(act, 12), VeloTheme.dp(act, 8));
        row.setBackground(VeloTheme.ripple(act, VeloTheme.surfaceElevated(act, false), 12f, dark));
        ImageView ic = new ImageView(act);
        ic.setImageDrawable(VeloIcons.stroke(act, icon, 18, VeloTheme.textSecondary(act, false)));
        row.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(act, 18), VeloTheme.dp(act, 18)));
        TextView t = VeloTheme.text(act, label, 12.5f, VeloTheme.textSecondary(act, false), true);
        t.setPadding(VeloTheme.dp(act, 6), 0, 0, 0);
        row.addView(t);
        row.setOnClickListener(l);
        row.setContentDescription(label);
        return row;
    }

    private static View header(Context ctx, String title, String sub) {
        return header(ctx, VeloIcons.SPARK, title, sub);
    }

    static View header(Context ctx, String icon, String title, String sub) {
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.chipLayer(ctx, icon, 36, 8,
                VeloTheme.accent(ctx, false), VeloTheme.accentSoft(ctx, false)));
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
        sheet.setBackground(VeloTheme.rounded(ctx, VeloTheme.surfaceElevated(ctx, false), 24f, 1,
                VeloTheme.divider(ctx, false)));
        int p = VeloTheme.dp(ctx, 18);
        sheet.setPadding(p, VeloTheme.dp(ctx, 12), p, VeloTheme.dp(ctx, 16));
        View handle = new View(ctx);
        handle.setBackground(VeloTheme.rounded(ctx, VeloTheme.divider(ctx, false), 99f, 0, 0));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = VeloTheme.dp(ctx, 12);
        sheet.addView(handle, hlp);
        return sheet;
    }

    static void showSheet(Dialog d, View sheet) {
        d.setContentView(sheet, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (d.getWindow() != null) {
            d.getWindow().setWindowAnimations(0);
        }
        d.show();
        VeloSheet.animateIn(sheet);
        Window w = d.getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
    }
}

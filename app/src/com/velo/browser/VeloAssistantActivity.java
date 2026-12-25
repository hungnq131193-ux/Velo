package com.velo.browser;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 1.2.3 Trợ lý Velo: a personal voice assistant over any screen.
 *
 * <p>Opened as the system digital assistant (long-press Home / power, corner swipe), from the home-screen
 * shortcut, the quick-settings tile, the new-tab orb or the menu; and, with a page attached, as the page
 * questions sheet ("Hỏi về trang"). The window is translucent: the app below stays visible behind a scrim
 * and the assistant card rises from the bottom.
 *
 * <p>Talk to the orb (in-app speech recognition with live words and a voice-reactive orb), or type. Phone
 * actions (open sites/apps, search, YouTube, alarm, timer, flashlight) run locally without a key; questions go
 * to Gemini with the user's own key, streamed, optionally with Google Search; spoken questions get spoken
 * answers, and the conversation continues hands-free until silence, "thôi" or a tap.
 */
public final class VeloAssistantActivity extends Activity {

    private static final String TAG = "VeloAssistant";
    public static final String EXTRA_VOICE = "velo_assistant_voice";
    static final String EXTRA_PAGE = "velo_assistant_page";
    public static final String ACTION_VOICE = "com.velo.browser.action.ASSISTANT_VOICE";
    private static final int REQ_MIC = 7301;
    private static final int REQ_SYSTEM_SPEECH = 7302;
    private static final int REQ_PHONE = 7303;
    private static final long CALL_COUNTDOWN_MS = 3000L;

    /** 1.2.3: the open Velo window, so the assistant can read the current tab, open tabs and read pages aloud. */
    public interface Browser {
        /** The page in the current tab, or null (none, incognito, bank / login page). Called on the main thread. */
        void currentPage(PageCallback cb);

        /** Opens a new tab with the start page. */
        void newTab();

        /** Reads the current page aloud with the floating player. */
        void readPageAloud();

        /** Seeks the video in the current tab. */
        void seekVideoTo(int seconds);
    }

    public interface PageCallback {
        void onPage(VeloGeminiSheet.Page page);
    }

    private static WeakReference<Browser> sBrowser;

    public static void attachBrowser(Browser b) {
        sBrowser = b == null ? null : new WeakReference<Browser>(b);
    }

    public static void detachBrowser(Browser b) {
        if (sBrowser != null && sBrowser.get() == b) {
            sBrowser = null;
        }
    }

    static Browser browser() {
        return sBrowser != null ? sBrowser.get() : null;
    }

    /** Page handed over by the browser for "Hỏi về trang" (same process; never through the intent). */
    private static VeloGeminiSheet.Page sPage;
    private static WeakReference<VeloGeminiSheet.Host> sHost;

    // ------------------------------------------------------------------ launching

    /** Opens the general assistant; {@code voice} starts listening at once. */
    public static void launch(Context ctx, boolean voice) {
        Intent i = new Intent(ctx, VeloAssistantActivity.class);
        i.putExtra(EXTRA_VOICE, voice);
        if (ctx instanceof Activity) {
            i.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        } else {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        try {
            ctx.startActivity(i);
            if (ctx instanceof Activity) {
                ((Activity) ctx).overridePendingTransition(0, 0);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "launch", e);
        }
    }

    /** Opens the assistant about {@code page}; the first prompt (summary) is asked at once. */
    public static void launchForPage(Activity from, VeloGeminiSheet.Page page, VeloGeminiSheet.Host host) {
        sPage = page;
        sHost = new WeakReference<VeloGeminiSheet.Host>(host);
        Intent i = new Intent(from, VeloAssistantActivity.class);
        i.putExtra(EXTRA_PAGE, true);
        i.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        try {
            from.startActivity(i);
            from.overridePendingTransition(0, 0);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "launch page", e);
        }
    }

    // ------------------------------------------------------------------ state

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<VeloGemini.Turn> turns = new ArrayList<VeloGemini.Turn>();
    private boolean dark;
    private VeloGeminiSheet.Page page;
    private WeakReference<VeloGeminiSheet.Host> host;
    private AtomicBoolean cancel = new AtomicBoolean(false);
    private boolean busy;
    private boolean lastVoice;
    /** Hands-free conversation running (answer spoken → listen again). */
    private boolean handsFree;
    private boolean resumed;
    private boolean closing;
    private boolean awaitingResult;
    private boolean pendingListen;
    private VeloAssistantEar ear;
    private VeloSpeech speech;
    private boolean speaking;
    /** Called from the power / Home button (or a voice shortcut): the edge light runs and listening starts. */
    private boolean invoked;
    private boolean entered;
    private final List<Runnable> afterEntrance = new ArrayList<Runnable>();
    /** A yes/no question is open (send this text? call?): the next utterance answers it. */
    private Pending pending;
    /** 1.3.4 "Kiểm chứng lại": the answer to check; taken by the next {@link #askGemini}. */
    private String recheckAnswer;
    /** Runs after the contacts / call / SMS permission answer. */
    private Runnable afterPermission;
    private VeloAssistantFx.EdgeGlow edge;

    // ------------------------------------------------------------------ views

    private FrameLayout root;
    private View scrim;
    private LinearLayout card;
    private VeloAssistantFx.Aurora aurora;
    private TextView subtitle;
    private ImageView speakBtn;
    private View newChatBtn;
    private MaxScroll threadScroll;
    private LinearLayout thread;
    private View emptyState;
    private LinearLayout listenStage;
    private TextView transcript;
    private VeloAssistantFx.VoiceWave wave;
    private FrameLayout inputSlot;
    private LinearLayout inputPill;
    private TextView listenHint;
    private EditText input;
    private ImageView sendBtn;
    private VeloAssistantFx.Orb orb;
    private TextView answerStyleChip;
    private TextView continuousChip;
    private TextView webChip;
    private int insetTop;
    private int insetBottom;
    private int cardBasePadBottom;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        dark = VeloTheme.isDark(this, false);
        Intent in = getIntent();
        if (in != null && in.getBooleanExtra(EXTRA_PAGE, false) && sPage != null) {
            page = sPage;
            host = sHost;
        }
        sPage = null;
        sHost = null;
        setupWindow();
        buildUi();
        setContentView(root);
        ear = new VeloAssistantEar(this, earCallback);
        registerSmsReceiver();
        invoked = in != null && (Intent.ACTION_ASSIST.equals(in.getAction()) || ACTION_VOICE.equals(in.getAction())
                || Intent.ACTION_VOICE_COMMAND.equals(in.getAction()));
        if (page == null && invoked && saved == null) {
            // called from the power button / voice key: a clean slate every time, like a system assistant
            VeloAssistant.clearHistory(this);
        }
        if (page == null) {
            List<VeloGemini.Turn> old = VeloAssistant.loadHistory(this);
            if (!old.isEmpty()) {
                turns.addAll(old);
                // only the newest exchanges are drawn (the whole history still goes to Gemini): a light first frame
                int from = Math.max(0, old.size() - 6);
                while (from < old.size() && !old.get(from).user) {
                    from++;
                }
                for (int i = from; i < old.size(); i++) {
                    VeloGemini.Turn t = old.get(i);
                    if (t.user) {
                        addUserBubble(t.text);
                    } else {
                        Msg m = addAssistantMsg();
                        m.done(t.text, null, null, i > 0 && old.get(i - 1).user ? old.get(i - 1).text : null);
                    }
                }
            }
        }
        refreshEmptyState();
        animateIn();
        if (saved == null) {
            boolean voice = invoked || (in != null && in.getBooleanExtra(EXTRA_VOICE, false));
            if (page != null) {
                afterEntrance(new Runnable() {
                    @Override
                    public void run() {
                        askGemini(page.youtubeUrl != null ? VeloGemini.PROMPT_VIDEO : VeloGemini.PROMPT_SUMMARY,
                                false, true);
                    }
                });
            } else if (voice) {
                afterEntrance(new Runnable() {
                    @Override
                    public void run() {
                        startListening();
                    }
                });
            }
        }
    }

    /** Work that would cost frames during the entrance runs right after it. */
    private void afterEntrance(Runnable r) {
        if (entered) {
            r.run();
        } else {
            afterEntrance.add(r);
        }
    }

    private void entranceDone() {
        if (entered) {
            return;
        }
        entered = true;
        List<Runnable> list = new ArrayList<Runnable>(afterEntrance);
        afterEntrance.clear();
        for (Runnable r : list) {
            r.run();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        awaitingResult = false;
        if (pendingListen) {
            pendingListen = false;
            startListening();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (ear != null && ear.isActive()) {
            ear.cancel();
            leaveListenUi();
            setIdle(null);
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // like a system assistant: leaving it (Home, another app) closes it
        if (!isChangingConfigurations() && !awaitingResult && !isFinishing()) {
            stopAll();
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onDestroy() {
        stopAll();
        if (speech != null) {
            speech.release();
            speech = null;
        }
        main.removeCallbacksAndMessages(null);
        if (smsReceiverOn) {
            smsReceiverOn = false;
            try {
                unregisterReceiver(smsSentReceiver);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "sms receiver off", e);
            }
        }
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && (intent.getBooleanExtra(EXTRA_VOICE, false) || Intent.ACTION_ASSIST.equals(intent.getAction())
                || ACTION_VOICE.equals(intent.getAction()))) {
            if (edge != null && !Intent.ACTION_MAIN.equals(intent.getAction())) {
                edge.reveal();
            }
            startListening();
        }
    }

    @Override
    public void onBackPressed() {
        if (ear != null && ear.isActive()) {
            ear.cancel();
            leaveListenUi();
            setIdle(null);
            return;
        }
        close();
    }

    private void stopAll() {
        VeloGemini.cancelNow(cancel);
        if (ear != null) {
            ear.cancel();
        }
        if (speech != null) {
            speech.stop();
        }
        speaking = false;
        handsFree = false;
    }

    // ------------------------------------------------------------------ window

    private void setupWindow() {
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        w.setWindowAnimations(0);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            w.setNavigationBarContrastEnforced(false);
        }
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!dark && Build.VERSION.SDK_INT >= 26) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        w.getDecorView().setSystemUiVisibility(flags);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        }
    }

    /** Status bar / keyboard-or-navigation insets → card padding and the room left for the thread. */
    private void applyInsets(WindowInsets insets) {
        int top;
        int bottom;
        if (Build.VERSION.SDK_INT >= 31 && edge != null) {
            android.view.RoundedCorner rc = insets.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT);
            if (rc != null) {
                edge.setCornerRadius(rc.getRadius());
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            top = insets.getInsets(WindowInsets.Type.statusBars()).top;
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            int nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            bottom = Math.max(ime, nav);
        } else {
            top = insets.getSystemWindowInsetTop();
            bottom = insets.getSystemWindowInsetBottom();
        }
        if (top == insetTop && bottom == insetBottom) {
            return;
        }
        boolean imeUp = bottom > VeloTheme.dp(this, 120);
        insetTop = top;
        insetBottom = bottom;
        card.setPadding(card.getPaddingLeft(), card.getPaddingTop(), card.getPaddingRight(), cardBasePadBottom + bottom);
        updateThreadMax();
        if (imeUp) {
            threadScroll.post(new Runnable() {
                @Override
                public void run() {
                    scrollToEnd(false);
                }
            });
        }
    }

    private void updateThreadMax() {
        int h = root.getHeight() > 0 ? root.getHeight() : getResources().getDisplayMetrics().heightPixels;
        int fixed = VeloTheme.dp(this, page != null ? 250 : 236) + (listenStage.getVisibility() == View.VISIBLE
                ? VeloTheme.dp(this, 96) : 0);
        int room = h - insetTop - insetBottom - fixed - VeloTheme.dp(this, 24);
        int cap = Math.max(0, (int) ((h - insetTop) * 0.66f));
        int floor = Math.min(VeloTheme.dp(this, 110), Math.max(0, room));
        threadScroll.setMaxHeight(Math.max(floor, Math.min(cap, Math.max(0, room))));
    }

    // ------------------------------------------------------------------ UI

    private int fg() {
        return VeloTheme.textPrimary(this, false);
    }

    private int fg2() {
        return VeloTheme.textSecondary(this, false);
    }

    private int dp(float v) {
        return VeloTheme.dp(this, v);
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                applyInsets(insets);
                return insets;
            }
        });
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (b - t != ob - ot) {
                    updateThreadMax();
                }
            }
        });
        scrim = new View(this);
        scrim.setBackgroundColor(dark ? 0x99000000 : 0x66101425);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                close();
            }
        });
        root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        aurora = new VeloAssistantFx.Aurora(this, VeloGlass.pick(this, 0, dark ? 0xFF11131B : 0xFFFFFFFF), dark,
                VeloGlass.pick(this, 26f, 30f), VeloAssistantFx.PALETTE_ASSISTANT).squareBottom();
        if (VeloGlass.on(this)) {
            VeloGlass.liquidSheet(card, false).over(aurora);
        } else {
            card.setBackground(aurora);
        }
        if (Build.VERSION.SDK_INT >= 21) {
            card.setElevation(dp(16));
        }
        cardBasePadBottom = dp(12);
        card.setPadding(dp(18), dp(10), dp(18), cardBasePadBottom);
        card.setClipToPadding(false);
        card.setClipChildren(false);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(card, clp);
        edge = new VeloAssistantFx.EdgeGlow(this);
        root.addView(edge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout grip = new FrameLayout(this);
        View handle = new View(this);
        handle.setBackground(VeloTheme.panel(this, dark ? 0x33FFFFFF : 0x22000000, 99f, 0, 0));
        grip.addView(handle, new FrameLayout.LayoutParams(dp(38), dp(4), Gravity.CENTER));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(120), dp(20));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = -dp(6);
        hlp.bottomMargin = dp(2);
        card.addView(grip, hlp);
        grip.setOnTouchListener(new SwipeDownToClose());

        card.addView(buildHeader());

        threadScroll = new MaxScroll(this);
        threadScroll.setVerticalScrollBarEnabled(false);
        threadScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        threadScroll.setFillViewport(false);
        thread = new LinearLayout(this);
        thread.setOrientation(LinearLayout.VERTICAL);
        thread.setPadding(0, dp(4), 0, dp(8));
        threadScroll.addView(thread);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(6);
        card.addView(threadScroll, tlp);

        emptyState = page == null ? buildEmptyState() : null;
        if (emptyState != null) {
            thread.addView(emptyState);
        }

        listenStage = new LinearLayout(this);
        listenStage.setOrientation(LinearLayout.VERTICAL);
        listenStage.setGravity(Gravity.CENTER_HORIZONTAL);
        listenStage.setVisibility(View.GONE);
        transcript = VeloTheme.text(this, "", 19f, fg(), true);
        transcript.setGravity(Gravity.CENTER);
        transcript.setLineSpacing(0f, 1.2f);
        transcript.setMaxLines(3);
        transcript.setPadding(dp(8), dp(6), dp(8), dp(2));
        listenStage.addView(transcript, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        wave = new VeloAssistantFx.VoiceWave(this);
        listenStage.addView(wave, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        card.addView(listenStage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        if (page != null) {
            card.addView(buildPageChips());
        }
        card.addView(buildComposer());
        card.addView(buildFooter());
    }

    private View buildHeader() {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView av = new ImageView(this);
        av.setImageDrawable(VeloAssistantFx.avatar(this, 30, VeloAssistantFx.PALETTE_ASSISTANT));
        head.addView(av, new LinearLayout.LayoutParams(dp(30), dp(30)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(11), 0, dp(6), 0);
        TextView title = VeloTheme.text(this, page != null ? (page.youtubeUrl != null ? "Hỏi về video" : "Hỏi về trang")
                : "Trợ lý Velo", 17.5f, fg(), true);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setSingleLine(true);
        VeloAssistantFx.gradientText(title, dark
                ? new int[]{0xFF8FB0FF, 0xFFB69CFF, 0xFF5FE6DA}
                : new int[]{0xFF2F5BEA, 0xFF7B4DF5, 0xFF0FAFA4});
        col.addView(title);
        subtitle = VeloTheme.text(this, idleSubtitle(), 12f, fg2(), false);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(subtitle);
        head.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (page == null) {
            newChatBtn = iconButton(VeloIcons.EDIT, "Cuộc trò chuyện mới", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    newConversation();
                }
            });
            head.addView(newChatBtn);
        }
        speakBtn = iconButton(VeloIcons.VOLUME, "Tự đọc câu trả lời", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean on = !VeloAssistant.isAutoSpeak(VeloAssistantActivity.this);
                VeloAssistant.setAutoSpeak(VeloAssistantActivity.this, on);
                styleSpeakBtn();
                if (!on && speaking) {
                    stopSpeaking();
                    setIdle(null);
                }
                Toast.makeText(VeloAssistantActivity.this, on ? "Tự đọc câu trả lời khi bạn hỏi bằng giọng nói"
                        : "Đã tắt tự đọc câu trả lời", Toast.LENGTH_SHORT).show();
            }
        });
        head.addView(speakBtn);
        styleSpeakBtn();
        head.addView(iconButton(VeloIcons.CLOSE, "Đóng", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                close();
            }
        }));
        return head;
    }

    private void styleSpeakBtn() {
        boolean on = VeloAssistant.isAutoSpeak(this);
        speakBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.VOLUME, 20,
                on ? VeloTheme.accent(this, false) : fg2()));
        speakBtn.setAlpha(on ? 1f : 0.55f);
    }

    private ImageView iconButton(String icon, String label, View.OnClickListener l) {
        ImageView b = new ImageView(this);
        b.setImageDrawable(VeloIcons.stroke(this, icon, 20, fg2()));
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, false)), 99f, dark));
        b.setContentDescription(label);
        b.setOnClickListener(l);
        VeloMotion.pressFeedback(b);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        return b;
    }

    private String idleSubtitle() {
        if (page != null) {
            return TextUtils.isEmpty(page.title) ? UrlClassifier.extractHost(page.url) : page.title;
        }
        if (!VeloGemini.isConnected(this)) {
            return "Gọi điện, nhắn tin, mở app… • Kết nối Gemini để trò chuyện";
        }
        int st = VeloAssistant.getAnswerStyle(this);
        String vTag = VeloAssistant.isMaleVoiceForStyle(st) ? "Giọng nam" : "Giọng nữ";
        return "Velo AI • " + VeloAssistant.STYLE_LABELS[st] + " (" + vTag + ") • Chạm quả cầu để nói";
    }

    private View buildEmptyState() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(2), dp(10), dp(2), dp(4));
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int st = VeloAssistant.getAnswerStyle(this);
        TextView hi = VeloTheme.text(this, VeloAssistant.emptyGreeting(hour, st), 23f, fg(), true);
        hi.setLineSpacing(0f, 1.1f);
        VeloAssistantFx.gradientText(hi, dark
                ? new int[]{0xFF9DB8FF, 0xFFC1A8FF, 0xFF6CE9DE}
                : new int[]{0xFF2F5BEA, 0xFF7B4DF5, 0xFF0FAFA4});
        box.addView(hi);
        TextView sub = VeloTheme.text(this, VeloGemini.isConnected(this)
                        ? "Hỏi bất cứ điều gì, nhờ mình đọc báo, tóm tắt trang đang mở, gọi điện, soạn tin nhắn, mở ứng dụng, chỉ đường."
                        : "Mình gọi điện, nhắn tin, mở ứng dụng, chỉ đường, đặt báo thức ngay. Kết nối Gemini (miễn phí) để hỏi đáp, đọc báo và trò chuyện.",
                13.5f, fg2(), false);
        sub.setLineSpacing(0f, 1.25f);
        sub.setPadding(0, dp(8), 0, dp(12));
        box.addView(sub);

        String[][] sugg = {
                {VeloIcons.GLOBE, "Điểm tin hôm nay", "Tổng hợp tin tức hôm nay từ các báo lớn"},
                {VeloIcons.SUN, "Thời tiết", "Thời tiết hôm nay thế nào?"},
                {VeloIcons.MESSAGE, "Soạn tin nhắn", "Soạn giúp mình tin nhắn"},
                {VeloIcons.SPARK, "Gợi ý món tối", "Gợi ý cho mình 3 món ăn tối nhanh gọn, dễ nấu"},
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                final String[] s = sugg[r * 2 + c];
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c == 0) {
                    lp.rightMargin = dp(8);
                }
                row.addView(suggestionCard(s[0], s[1], s[2], r * 2 + c), lp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(8);
            box.addView(row, rlp);
        }
        if (invoked && !VeloAssistant.isVoiceServiceActive(this)) {
            LinearLayout tip = new LinearLayout(this);
            tip.setOrientation(LinearLayout.HORIZONTAL);
            tip.setGravity(Gravity.CENTER_VERTICAL);
            tip.setPadding(dp(12), dp(10), dp(12), dp(10));
            tip.setBackground(VeloTheme.ripple(this, VeloGlass.pick(this, VeloTheme.accentSoft(this, false), dark ? 0xFF1A2234 : 0xFFEAF0FF),
                    VeloGlass.pick(this, 18f, 14f), dark));
            ImageView tic = new ImageView(this);
            tic.setImageDrawable(VeloIcons.stroke(this, VeloIcons.SETTINGS, 18, VeloTheme.accent(this, false)));
            tip.addView(tic, new LinearLayout.LayoutParams(dp(18), dp(18)));
            TextView tt = VeloTheme.text(this,
                    "Chạm để chọn lại Velo làm Trợ lý mặc định 1 lần (bỏ hẳn vòng sáng trắng khi giữ nút nguồn)",
                    12.5f, fg(), false);
            tt.setPadding(dp(10), 0, 0, 0);
            tip.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VeloAssistant.openAssistantSettings(VeloAssistantActivity.this);
                }
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.bottomMargin = dp(8);
            box.addView(tip, tlp);
        }
        if (!VeloGemini.isConnected(this)) {
            box.addView(connectCard());
        }
        return box;
    }

    private View suggestionCard(String icon, String label, final String prompt, int i) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(12), dp(11), dp(12), dp(12));
        int tint = VeloAssistantFx.PALETTE_ASSISTANT[i % 4];
        int milk = VeloGlass.bodyTint(VeloGlass.mode(this, false));
        c.setBackground(!VeloGlass.on(this)
                ? VeloTheme.ripple(this, dark ? blend(0xFF1A1D28, tint, 0.14f) : blend(0xFFF5F7FC, tint, 0.07f), 18f, dark)
                : VeloTheme.ripple(this, VeloGlass.pane(this, 20f, (blend(milk | 0xFF000000, tint, dark ? 0.24f : 0.12f)
                & 0x00FFFFFF) | (milk & 0xFF000000)), 20f, dark));
        ImageView ic = new ImageView(this);
        ic.setImageDrawable(VeloIcons.stroke(this, icon, 18, dark ? blend(tint, 0xFFFFFFFF, 0.35f) : tint));
        c.addView(ic, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView t = VeloTheme.text(this, label, 13.5f, fg(), true);
        t.setPadding(0, dp(8), 0, 0);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(t);
        c.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submit(prompt, false);
            }
        });
        VeloMotion.pressFeedback(c);
        return c;
    }

    private View connectCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        c.setBackground(VeloTheme.panel(this, VeloGlass.pick(this, VeloTheme.surface(this, false), dark ? 0xFF1B1F31 : 0xFFF0F3FF),
                VeloGlass.pick(this, 20f, 18f), 1,
                dark ? 0x337C8CFF : 0x223557E8));
        TextView t = VeloTheme.text(this, "Kết nối Gemini để trò chuyện", 14.5f, fg(), true);
        c.addView(t);
        TextView s = VeloTheme.text(this, "Key miễn phí trong Google AI Studio, được mã hóa và chỉ lưu trên máy.",
                12.5f, fg2(), false);
        s.setPadding(0, dp(3), 0, dp(8));
        c.addView(s);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(pillButton("Mở AI Studio", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloGemini.markConnectPending(VeloAssistantActivity.this);
                openInBrowser(VeloGemini.AI_STUDIO_KEY_URL);
            }
        }));
        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
        row.addView(pillButton("Dán key", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloGeminiSheet.promptPasteKey(VeloAssistantActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        rebuildEmptyState();
                        subtitle.setText(idleSubtitle());
                    }
                });
            }
        }));
        c.addView(row);
        return c;
    }

    private TextView pillButton(String label, boolean primary, View.OnClickListener l) {
        TextView b = VeloTheme.text(this, label, 13.5f, primary ? 0xFFFFFFFF : VeloTheme.accent(this, false), true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(9), dp(16), dp(9));
        if (primary) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{VeloAssistantFx.BLUE, VeloAssistantFx.VIOLET});
            g.setCornerRadius(dp(99));
            b.setBackground(g);
        } else {
            b.setBackground(VeloTheme.ripple(this, VeloTheme.accentSoft(this, false), 99f, dark));
        }
        b.setOnClickListener(l);
        VeloMotion.pressFeedback(b);
        return b;
    }

    private View buildPageChips() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, dp(8));
        if (page.youtubeUrl != null) {
            row.addView(promptChip("Tóm tắt video", VeloGemini.PROMPT_VIDEO, true));
        }
        row.addView(promptChip("Tóm tắt", VeloGemini.PROMPT_SUMMARY, true));
        row.addView(promptChip("Số liệu chính", "Liệt kê các con số, ngày tháng, tên riêng quan trọng trong trang và ý nghĩa của chúng.", true));
        row.addView(promptChip("Giải thích dễ hiểu", "Giải thích nội dung trang này thật dễ hiểu, như cho người không chuyên.", true));
        row.addView(promptChip("Có đáng tin?", "Trang này có dấu hiệu lừa đảo, quảng cáo trá hình hay thông tin sai lệch không? "
                + "Nêu dấu hiệu cụ thể và mức độ đáng tin.", true));
        row.addView(promptChip("Dịch & tóm tắt", "Tóm tắt trang bằng tiếng Việt, giữ nguyên thuật ngữ quan trọng kèm nghĩa.", true));
        hs.addView(row);
        return hs;
    }

    private TextView promptChip(String label, final String prompt, final boolean fresh) {
        TextView c = VeloTheme.text(this, label, 13f, dark ? 0xFFC9D4FF : 0xFF2F49C9, true);
        c.setPadding(dp(13), dp(7), dp(13), dp(7));
        c.setBackground(VeloTheme.ripple(this, VeloGlass.pick(this, VeloTheme.accentSoft(this, false), dark ? 0xFF222842 : 0xFFE9EEFF), 99f, dark));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        c.setLayoutParams(lp);
        c.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopSpeaking();
                askGemini(prompt, false, fresh);
            }
        });
        return c;
    }

    private View buildComposer() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);

        inputSlot = new FrameLayout(this);
        inputPill = new LinearLayout(this);
        inputPill.setOrientation(LinearLayout.HORIZONTAL);
        inputPill.setGravity(Gravity.CENTER_VERTICAL);
        inputPill.setMinimumHeight(dp(50));
        inputPill.setPadding(dp(16), dp(2), dp(5), dp(2));
        inputPill.setBackground(VeloTheme.panel(this, VeloGlass.pick(this, VeloTheme.omniboxBg(this, false), dark ? 0xFF1C1F2A : 0xFFF2F4F9), 25f, 1,
                dark ? 0x22FFFFFF : 0x14000000));
        input = new EditText(this);
        input.setHint(page != null ? (page.youtubeUrl != null ? "Hỏi về video này…" : "Hỏi về trang này…") : "Hỏi Velo bất cứ điều gì…");
        input.setTextSize(15.5f);
        input.setTextColor(fg());
        input.setHintTextColor(fg2());
        input.setBackground(null);
        input.setPadding(0, dp(10), 0, dp(10));
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setRawInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                if (id == EditorInfo.IME_ACTION_SEND) {
                    sendTyped();
                    return true;
                }
                return false;
            }
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                boolean has = s.toString().trim().length() > 0;
                if (has != (sendBtn.getVisibility() == View.VISIBLE)) {
                    sendBtn.setVisibility(has ? View.VISIBLE : View.GONE);
                }
            }
        });
        input.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean has) {
                if (has && ear != null && ear.isActive()) {
                    ear.cancel();
                    leaveListenUi();
                    setIdle(null);
                }
            }
        });
        inputPill.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sendBtn = new ImageView(this);
        GradientDrawable sg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{VeloAssistantFx.BLUE, VeloAssistantFx.VIOLET});
        sg.setShape(GradientDrawable.OVAL);
        sendBtn.setBackground(sg);
        sendBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.SEND, 18, 0xFFFFFFFF));
        sendBtn.setScaleType(ImageView.ScaleType.CENTER);
        sendBtn.setContentDescription("Gửi");
        sendBtn.setVisibility(View.GONE);
        sendBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendTyped();
            }
        });
        VeloMotion.pressFeedback(sendBtn);
        inputPill.addView(sendBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        inputSlot.addView(inputPill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        listenHint = VeloTheme.text(this, "Đang nghe… chạm quả cầu khi nói xong", 13.5f, fg2(), true);
        listenHint.setGravity(Gravity.CENTER_VERTICAL);
        listenHint.setPadding(dp(16), 0, dp(8), 0);
        listenHint.setMinHeight(dp(50));
        listenHint.setVisibility(View.GONE);
        listenHint.setBackground(VeloTheme.panel(this, VeloGlass.pick(this, VeloTheme.omniboxBg(this, false), dark ? 0xFF181B26 : 0xFFF4F6FB), 25f, 0, 0));
        inputSlot.addView(listenHint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        orb = new VeloAssistantFx.Orb(this, VeloAssistantFx.PALETTE_ASSISTANT, true);
        orb.setContentDescription("Nói với Velo");
        orb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onOrbTap();
            }
        });
        orb.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                toggleContinuous();
                return true;
            }
        });
        // voice on the left, typing on the right (1.2.3 test3)
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(dp(68), dp(68));
        olp.leftMargin = -dp(6);
        olp.rightMargin = dp(4);
        row.addView(orb, olp);
        row.addView(inputSlot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private View buildFooter() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(0, dp(2), 0, 0);

        answerStyleChip = toggleChip("Chế độ: " + VeloAssistant.getAnswerStyleLabel(this), VeloIcons.SPARK);
        answerStyleChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStylePicker();
            }
        });
        row.addView(answerStyleChip);

        continuousChip = toggleChip("Trò chuyện liên tục", VeloIcons.REFRESH);
        continuousChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleContinuous();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(6);
        row.addView(continuousChip, clp);

        if (page == null) {
            webChip = toggleChip("Tìm trên web", VeloIcons.GLOBE);
            webChip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VeloAssistant.setWebSearch(VeloAssistantActivity.this, !VeloAssistant.isWebSearch(VeloAssistantActivity.this));
                    styleChips();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(6);
            row.addView(webChip, lp);
        }
        styleChips();
        hs.addView(row);
        return hs;
    }

    private TextView toggleChip(String label, String icon) {
        TextView c = VeloTheme.text(this, label, 11.5f, fg2(), true);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(9), dp(5), dp(11), dp(5));
        c.setCompoundDrawablePadding(dp(5));
        c.setTag(icon);
        return c;
    }

    private static final int[] STYLE_ACCENTS = {
            VeloAssistantFx.BLUE, VeloAssistantFx.PINK, 0xFFF59E0B, VeloAssistantFx.VIOLET
    };
    private static final String[] STYLE_ICONS = {
            VeloIcons.ASSISTANT, VeloDonate.HEART_ICON, VeloIcons.SHIELD, VeloIcons.SPARK
    };

    private void styleChips() {
        if (answerStyleChip != null) {
            int st = VeloAssistant.getAnswerStyle(this);
            answerStyleChip.setText("Chế độ: " + VeloAssistant.STYLE_LABELS[st]);
            int accent = STYLE_ACCENTS[st % STYLE_ACCENTS.length];
            int col = dark ? blend(accent, 0xFFFFFFFF, 0.35f) : blend(accent, 0xFF0B1020, 0.18f);
            answerStyleChip.setTextColor(col);
            answerStyleChip.setCompoundDrawablesWithIntrinsicBounds(
                    VeloIcons.stroke(this, STYLE_ICONS[st % STYLE_ICONS.length], 13, col), null, null, null);
            answerStyleChip.setBackground(VeloTheme.panel(this,
                    VeloAssistantFx.withAlpha(accent, dark ? 0x28 : 0x16), 99f, 1,
                    VeloAssistantFx.withAlpha(accent, dark ? 0x55 : 0x38)));
            answerStyleChip.setAlpha(1f);
        }
        styleChip(continuousChip, VeloAssistant.isContinuous(this));
        if (webChip != null) {
            styleChip(webChip, VeloAssistant.isWebSearch(this));
        }
    }

    private void showStylePicker() {
        final android.app.Dialog d = VeloGeminiSheet.bottomDialog(this);
        LinearLayout sheet = VeloGeminiSheet.sheetRoot(this);
        sheet.addView(VeloGeminiSheet.header(this, VeloIcons.SPARK, "Chế độ cá tính Velo",
                "4 cá tính & giọng nam/nữ tự động • Số liệu luôn chuẩn 100%"));
        int cur = VeloAssistant.getAnswerStyle(this);
        for (int i = 0; i < VeloAssistant.STYLE_LABELS.length; i++) {
            final int idx = i;
            boolean sel = i == cur;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(14), dp(12), dp(14), dp(12));
            int accent = STYLE_ACCENTS[i % STYLE_ACCENTS.length];
            int fill = sel
                    ? (dark ? blend(0xFF1A1E2E, accent, 0.24f) : blend(0xFFF5F7FF, accent, 0.13f))
                    : (dark ? 0x14FFFFFF : 0x08000000);
            int stroke = sel ? (dark ? blend(accent, 0xFFFFFFFF, 0.25f) : accent)
                    : (dark ? 0x20FFFFFF : 0x14000000);
            item.setBackground(VeloTheme.panel(this, fill, 16f, 1, stroke));

            ImageView ic = new ImageView(this);
            int icCol = sel ? (dark ? blend(accent, 0xFFFFFFFF, 0.35f) : accent) : fg2();
            ic.setImageDrawable(VeloIcons.stroke(this, STYLE_ICONS[i % STYLE_ICONS.length], 20, icCol));
            item.addView(ic, new LinearLayout.LayoutParams(dp(22), dp(22)));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, dp(8), 0);
            TextView title = VeloTheme.text(this, VeloAssistant.STYLE_LABELS[i], 15f, fg(), true);
            col.addView(title);
            TextView desc = VeloTheme.text(this, VeloAssistant.STYLE_DESCRIPTIONS[i], 12.5f, fg2(), false);
            desc.setLineSpacing(0f, 1.2f);
            desc.setPadding(0, dp(2), 0, 0);
            col.addView(desc);
            item.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (sel) {
                ImageView ck = new ImageView(this);
                ck.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHECK, 18, icCol));
                item.addView(ck, new LinearLayout.LayoutParams(dp(20), dp(20)));
            }

            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyPersonaSelection(idx);
                    if (!busy && !speaking && (ear == null || !ear.isActive())) {
                        subtitle.setText(idleSubtitle());
                    }
                    d.dismiss();
                    String vTag = VeloAssistant.isMaleVoiceForStyle(idx) ? "Giọng nam" : "Giọng nữ";
                    Toast.makeText(VeloAssistantActivity.this,
                            "Chế độ: " + VeloAssistant.STYLE_LABELS[idx] + " (" + vTag + ")", Toast.LENGTH_SHORT).show();
                }
            });
            VeloMotion.pressFeedback(item);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(i == 0 ? 12 : 8);
            sheet.addView(item, lp);
        }
        VeloGeminiSheet.showSheet(d, sheet);
    }

    private void applyPersonaSelection(int newStyle) {
        int prev = VeloAssistant.getAnswerStyle(this);
        VeloAssistant.setAnswerStyle(this, newStyle);
        styleChips();
        rebuildEmptyState();
        if (prev != newStyle && !busy && !turns.isEmpty() && !turns.get(turns.size() - 1).user && page == null) {
            turns.add(new VeloGemini.Turn(true, "[Đổi chế độ nhân cách sang " + VeloAssistant.STYLE_LABELS[newStyle] + "]"));
            turns.add(new VeloGemini.Turn(false, VeloAssistant.styleSwitchGreeting(newStyle)));
            VeloAssistant.saveHistory(this, turns);
        }
    }

    private void styleChip(TextView c, boolean on) {
        int col = on ? (dark ? 0xFF8FE9DF : 0xFF0B8F86) : fg2();
        c.setTextColor(col);
        c.setCompoundDrawablesWithIntrinsicBounds(VeloIcons.stroke(this, (String) c.getTag(), 13, col), null, null, null);
        c.setBackground(on ? VeloTheme.rounded(this, dark ? 0x2219D3C5 : 0x1419D3C5, 99f, 1, dark ? 0x4419D3C5 : 0x3319D3C5)
                : VeloTheme.rounded(this, 0, 99f, 1, dark ? 0x22FFFFFF : 0x1A000000));
        c.setAlpha(on ? 1f : 0.8f);
    }

    private void toggleContinuous() {
        boolean on = !VeloAssistant.isContinuous(this);
        VeloAssistant.setContinuous(this, on);
        if (!on) {
            handsFree = false;
        }
        styleChips();
        Toast.makeText(this, on ? "Trò chuyện liên tục: nói xong, Velo trả lời rồi nghe tiếp"
                : "Đã tắt trò chuyện liên tục", Toast.LENGTH_SHORT).show();
    }

    private void refreshEmptyState() {
        if (emptyState != null) {
            emptyState.setVisibility(turns.isEmpty() && thread.getChildCount() <= 1 ? View.VISIBLE : View.GONE);
        }
        if (newChatBtn != null) {
            newChatBtn.setVisibility(turns.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void rebuildEmptyState() {
        if (emptyState == null) {
            return;
        }
        int idx = thread.indexOfChild(emptyState);
        thread.removeView(emptyState);
        emptyState = buildEmptyState();
        thread.addView(emptyState, Math.max(0, idx));
        refreshEmptyState();
    }

    private void newConversation() {
        stopAll();
        busy = false;
        turns.clear();
        VeloAssistant.clearHistory(this);
        thread.removeAllViews();
        if (emptyState != null) {
            emptyState = buildEmptyState();
            thread.addView(emptyState);
        }
        refreshEmptyState();
        setIdle(null);
    }

    // ------------------------------------------------------------------ motion

    /** Soft spring: quick rise, a hair of overshoot, settles (no bounce you can see twice). */
    static final android.animation.TimeInterpolator SPRING = new android.animation.TimeInterpolator() {
        @Override
        public float getInterpolation(float t) {
            return (float) (1.0 - Math.exp(-6.5 * t) * Math.cos(7.2 * t)) / (float) (1.0 - Math.exp(-6.5) * Math.cos(7.2));
        }
    };

    /**
     * Entrance: nothing moves before the first frame is laid out (a cold start would otherwise eat the first
     * half of the animation). Then the edge light runs, the scrim fades, the card rises on a spring as one
     * hardware layer and the orb blooms; listening and other work start when it has landed.
     */
    private void animateIn() {
        scrim.setAlpha(0f);
        card.setAlpha(0f);
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                root.postOnAnimation(new Runnable() {
                    @Override
                    public void run() {
                        runEntrance();
                    }
                });
                return true;
            }
        });
        // safety net: never wait forever for a frame
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!entered && !closing) {
                    VeloMotion.resetTransforms(card);
                    VeloMotion.resetTransforms(orb);
                    scrim.setAlpha(1f);
                    entranceDone();
                }
            }
        }, 900L);
    }

    private void runEntrance() {
        if (closing || isFinishing()) {
            return;
        }
        long d = VeloMotion.duration(this, 460L, false);
        if (invoked) {
            edge.reveal();
        }
        scrim.animate().withEndAction(null).alpha(1f).setDuration(Math.max(1L, Math.min(d, 320L))).start();
        if (d <= 0L || !VeloMotion.spatial(this)) {
            card.setAlpha(1f);
            entranceDone();
            return;
        }
        float h = card.getHeight() > 0 ? card.getHeight() : getResources().getDisplayMetrics().heightPixels * 0.5f;
        card.setPivotX(card.getWidth() / 2f);
        card.setPivotY(h);
        card.setTranslationY(h * 0.32f + dp(36));
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.setAlpha(0f);
        card.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(d).setInterpolator(SPRING)
                .withLayer().withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        entranceDone();
                    }
                }).start();
        orb.setScaleX(0.45f);
        orb.setScaleY(0.45f);
        orb.setAlpha(0f);
        orb.animate().withEndAction(null).scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(90L)
                .setDuration(VeloMotion.duration(this, 520L, false))
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.8f)).start();
    }

    private void close() {
        if (closing) {
            return;
        }
        closing = true;
        stopAll();
        hideKeyboard();
        if (edge != null) {
            edge.fade();
        }
        long d = VeloMotion.duration(this, 220L, true);
        if (d <= 0L || card.getHeight() == 0) {
            finish();
            overridePendingTransition(0, 0);
            return;
        }
        scrim.animate().alpha(0f).setDuration(d).start();
        card.animate().translationY(card.getHeight() + insetBottom).setDuration(d)
                .setInterpolator(VeloMotion.ACCELERATE).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        finish();
                        overridePendingTransition(0, 0);
                    }
                }).start();
    }

    /** Drag the handle down to close. */
    private final class SwipeDownToClose implements View.OnTouchListener {
        private float downY;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = e.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    card.setTranslationY(Math.max(0f, e.getRawY() - downY));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (e.getRawY() - downY > dp(90)) {
                        close();
                    } else {
                        card.animate().withEndAction(null).setStartDelay(0L).translationY(0f)
                                .setDuration(VeloMotion.duration(VeloAssistantActivity.this, 180L, false))
                                .setInterpolator(VeloMotion.EMPHASIZED).start();
                    }
                    return true;
                default:
                    return false;
            }
        }
    }

    // ------------------------------------------------------------------ states

    private void setIdle(String note) {
        busy = false;
        orb.setState(VeloAssistantFx.Orb.IDLE);
        orb.setGlyph(true);
        aurora.setEnergy(0.5f);
        subtitle.setText(note != null ? note : idleSubtitle());
    }

    private void setThinking() {
        if (edge != null) {
            edge.fade();
        }
        orb.setState(VeloAssistantFx.Orb.THINK);
        orb.setGlyph(false);
        aurora.setEnergy(0.9f);
        subtitle.setText("Đang suy nghĩ…");
    }

    private void setSpeakingUi() {
        orb.setState(VeloAssistantFx.Orb.SPEAK);
        orb.setGlyph(false);
        aurora.setEnergy(0.8f);
        subtitle.setText("Đang nói… chạm quả cầu để ngắt lời");
    }

    private void enterListenUi() {
        orb.setState(VeloAssistantFx.Orb.LISTEN);
        orb.setGlyph(false);
        aurora.setEnergy(1f);
        subtitle.setText("Đang nghe…");
        if (invoked && edge != null && !edge.isShown2()) {
            edge.reveal();
        }
        transcript.setText("Mời bạn nói…");
        transcript.setTextColor(fg2());
        listenStage.setVisibility(View.VISIBLE);
        inputPill.setVisibility(View.INVISIBLE);
        listenHint.setVisibility(View.VISIBLE);
        updateThreadMax();
        if (VeloMotion.spatial(this)) {
            listenStage.animate().cancel();
            listenStage.setAlpha(0f);
            listenStage.setTranslationY(dp(10));
            listenStage.animate().withEndAction(null).setStartDelay(0L).alpha(1f).translationY(0f)
                    .setDuration(VeloMotion.duration(this, 220L, false))
                    .setInterpolator(VeloMotion.DECELERATE).start();
        }
    }

    private void leaveListenUi() {
        if (edge != null) {
            edge.setLevel(0f);
            edge.fade();
        }
        listenStage.setVisibility(View.GONE);
        inputPill.setVisibility(View.VISIBLE);
        listenHint.setVisibility(View.GONE);
        wave.setLevel(0f);
        updateThreadMax();
    }

    // ------------------------------------------------------------------ voice in

    private void onOrbTap() {
        if (ear.isActive()) {
            ear.finishNow();
            listenHint.setText("Đang nhận câu nói…");
            return;
        }
        if (speaking) {
            stopSpeaking();
            startListening();
            return;
        }
        if (busy) {
            VeloGemini.cancelNow(cancel);
            busy = false;
            if (currentMsg != null) {
                currentMsg.stopped();
            }
            if (!turns.isEmpty() && turns.get(turns.size() - 1).user) {
                turns.remove(turns.size() - 1);
            }
            setIdle("Đã dừng");
            return;
        }
        startListening();
    }

    private void startListening() {
        if (closing || isFinishing()) {
            return;
        }
        if (!resumed) {
            pendingListen = true;
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            awaitingResult = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        stopSpeaking();
        hideKeyboard();
        input.clearFocus();
        if (ear.start()) {
            enterListenUi();
            return;
        }
        // no in-app recogniser: the system voice typing screen, if any
        try {
            Intent i = VeloAssistantEar.intent();
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Nói với Velo");
            awaitingResult = true;
            startActivityForResult(i, REQ_SYSTEM_SPEECH);
        } catch (ActivityNotFoundException e) {
            awaitingResult = false;
            Toast.makeText(this, "Máy chưa có dịch vụ nhận giọng nói. Hãy gõ câu hỏi.", Toast.LENGTH_LONG).show();
            input.requestFocus();
            showKeyboard();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_MIC) {
            awaitingResult = false;
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                pendingListen = true;
                if (resumed) {
                    pendingListen = false;
                    startListening();
                }
            } else {
                Toast.makeText(this, "Không có quyền micro: bạn vẫn có thể gõ câu hỏi", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_PHONE) {
            awaitingResult = false;
            final Runnable r = afterPermission;
            afterPermission = null;
            if (r != null) {
                main.post(r);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        awaitingResult = false;
        if (requestCode == REQ_SYSTEM_SPEECH && resultCode == RESULT_OK && data != null) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty() && !TextUtils.isEmpty(r.get(0))) {
                submit(r.get(0), true);
            }
        }
    }

    private final VeloAssistantEar.Callback earCallback = new VeloAssistantEar.Callback() {
        @Override
        public void onListening() {
            subtitle.setText("Đang nghe… cứ nói tự nhiên");
        }

        @Override
        public void onLevel(float level) {
            orb.setLevel(level);
            wave.setLevel(level);
            if (edge != null) {
                edge.setLevel(level);
            }
        }

        @Override
        public void onPartial(String text) {
            transcript.setTextColor(fg());
            transcript.setText(text.length() > 150 ? "…" + text.substring(text.length() - 149) : text);
        }

        @Override
        public void onFinal(String text) {
            leaveListenUi();
            listenHint.setText("Đang nghe… chạm quả cầu khi nói xong");
            if (text.isEmpty()) {
                handsFree = false;
                setIdle("Mình chưa nghe rõ. Chạm quả cầu để nói lại");
                return;
            }
            submit(text, true);
        }

        @Override
        public void onFailed(int error, String message) {
            leaveListenUi();
            listenHint.setText("Đang nghe… chạm quả cầu khi nói xong");
            handsFree = false;
            if (error == android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    && Build.VERSION.SDK_INT >= 23) {
                awaitingResult = true;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            }
            setIdle(message);
        }
    };

    // ------------------------------------------------------------------ input

    private void sendTyped() {
        String q = input.getText().toString().trim();
        if (q.isEmpty()) {
            return;
        }
        input.setText("");
        hideKeyboard();
        submit(q, false);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && input != null) {
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
    }

    private void showKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    /** A question or command from the user (typed, tapped suggestion, or spoken). */
    private void submit(final String text, boolean voice) {
        if (busy) {
            VeloGemini.cancelNow(cancel);
            if (currentMsg != null) {
                currentMsg.stopped();
            }
            if (!turns.isEmpty() && turns.get(turns.size() - 1).user) {
                turns.remove(turns.size() - 1);
            }
            busy = false;
        }
        stopSpeaking();
        lastVoice = voice;
        handsFree = voice && VeloAssistant.isContinuous(this);
        if (pending != null) {
            Pending p = pending;
            int a = p.answer(text);
            if (a != Pending.OTHER) {
                pending = null;
                addUserBubble(text);
                if (a == Pending.YES) {
                    p.yes.run();
                } else if (a == Pending.NO) {
                    p.no.run();
                } else {
                    p.choose(a);
                }
                return;
            }
            pending = null;
            p.dismissQuietly();
        }
        int pickedStyle = VeloAssistant.parseStyleCommand(text);
        if (pickedStyle >= 0) {
            addUserBubble(text);
            refreshEmptyState();
            VeloAssistant.setAnswerStyle(this, pickedStyle);
            styleChips();
            rebuildEmptyState();
            String greet = VeloAssistant.styleSwitchGreeting(pickedStyle);
            if (page == null) {
                turns.add(new VeloGemini.Turn(true, text));
                turns.add(new VeloGemini.Turn(false, greet));
                VeloAssistant.saveHistory(this, turns);
            }
            answerLocal(greet);
            return;
        }
        final VeloAssistantCommands.Command cmd = VeloAssistantCommands.parse(text);
        if (cmd != null && cmd.type == VeloAssistantCommands.STOP) {
            handsFree = false;
            setIdle("Đã dừng. Chạm quả cầu khi cần mình nhé");
            return;
        }
        addUserBubble(text);
        refreshEmptyState();
        if (cmd != null) {
            if (cmd.type == VeloAssistantCommands.SEARCH && !cmd.web
                    && VeloGemini.isConnected(this) && VeloAssistant.isWebSearch(this)) {
                askGemini(text, true, false);
                return;
            }
            if (cmd.type == VeloAssistantCommands.OPEN && !cmd.web) {
                openApp(cmd, text);
                return;
            }
            if (runCommand(cmd)) {
                return;
            }
        }
        askGemini(text, true, false);
    }

    /**
     * "Mở Zalo": the installed app first (known package, then the launcher label, then a system app such as
     * Điện thoại / Tin nhắn / Máy ảnh), the website only when there is no app, Gemini when nothing matches.
     */
    private void openApp(final VeloAssistantCommands.Command cmd, final String said) {
        setThinking();
        final Context app = getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                Intent found = null;
                if (cmd.extra != null) {
                    // the user's default app for it (resolved by the system when started)
                    found = VeloAssistantPhone.systemApp(cmd.extra);
                }
                if (found == null) {
                    found = VeloAssistantPhone.findApp(app, cmd.arg, VeloAssistantCommands.packagesFor(cmd.arg));
                }
                final Intent launch = found;
                final String label = launch != null && launch.getComponent() != null
                        ? VeloAssistantPhone.labelOf(app, launch) : null;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (closing || isFinishing()) {
                            return;
                        }
                        if (launch != null) {
                            launchIntent(launch, cmd, label);
                        } else if (cmd.url != null) {
                            confirm(cmd, null);
                            openInBrowser(cmd.url);
                        } else if (said != null) {
                            askGemini(said, true, false);
                        } else {
                            answerLocal("Mình không thấy ứng dụng \"" + cmd.arg + "\" trên máy.");
                        }
                    }
                });
            }
        });
    }

    private void launchIntent(Intent i, VeloAssistantCommands.Command c, String label) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            confirm(c, label);
            startActivity(i);
            closeSoon();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "launch", e);
            answerLocal("Không mở được " + (label != null ? label : c.arg) + ".");
        }
    }

    // ------------------------------------------------------------------ commands

    private boolean runCommand(VeloAssistantCommands.Command c) {
        switch (c.type) {
            case VeloAssistantCommands.OPEN:
                confirm(c, null);
                openInBrowser(c.url);
                return true;
            case VeloAssistantCommands.SEARCH: {
                confirm(c, null);
                openInBrowser(searchUrl(c.arg));
                return true;
            }
            case VeloAssistantCommands.YOUTUBE:
                confirm(c, null);
                openInBrowser("https://m.youtube.com/results?search_query=" + enc(c.arg));
                return true;
            case VeloAssistantCommands.ALARM: {
                Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
                i.putExtra(AlarmClock.EXTRA_HOUR, c.hour);
                i.putExtra(AlarmClock.EXTRA_MINUTES, c.minute);
                i.putExtra(AlarmClock.EXTRA_MESSAGE, "Velo");
                i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                return phoneAction(i, c, "Máy chưa có ứng dụng Đồng hồ nhận lệnh đặt báo thức.");
            }
            case VeloAssistantCommands.TIMER: {
                Intent i = new Intent(AlarmClock.ACTION_SET_TIMER);
                i.putExtra(AlarmClock.EXTRA_LENGTH, c.seconds());
                i.putExtra(AlarmClock.EXTRA_MESSAGE, "Velo");
                i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                return phoneAction(i, c, "Máy chưa có ứng dụng Đồng hồ nhận lệnh hẹn giờ.");
            }
            case VeloAssistantCommands.TORCH: {
                String err = setTorch(c.hour == 1);
                if (err != null) {
                    answerLocal(err);
                } else {
                    confirm(c, null);
                }
                return true;
            }
            case VeloAssistantCommands.CALL:
                if (cmd_number(c) != null) {
                    confirmCall(c.arg, cmd_number(c), true); // the user said the number
                } else {
                    resolveContact(c.arg, false, null);
                }
                return true;
            case VeloAssistantCommands.SMS:
                if (c.url != null && VeloAssistantCommands.chatApp(c.url) != null) {
                    chatDraft(c.url, c.arg, c.extra);
                } else if (cmd_number(c) != null) {
                    smsDraft(c.arg, cmd_number(c), c.extra);
                } else {
                    resolveContact(c.arg, true, c.extra);
                }
                return true;
            case VeloAssistantCommands.NAVIGATE: {
                Intent nav = VeloAssistantPhone.navigate(this, c.arg);
                if (nav != null) {
                    launchIntent(nav, c, null);
                } else {
                    confirm(c, null);
                    openInBrowser("https://www.google.com/maps/dir/?api=1&destination=" + enc(c.arg));
                }
                return true;
            }
            case VeloAssistantCommands.SETTINGS: {
                Intent si = VeloAssistantPhone.settings(c.extra);
                try {
                    si.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(si);
                    confirm(c, null);
                    closeSoon();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "settings", e);
                    launchIntent(new Intent(android.provider.Settings.ACTION_SETTINGS), c, null);
                }
                return true;
            }
            case VeloAssistantCommands.VOLUME: {
                String err = VeloAssistantPhone.volume(this, c.hour);
                if (err != null) {
                    answerLocal(err);
                } else {
                    Msg m = addAssistantMsg();
                    m.actionLine(VeloAssistantCommands.confirmation(c, null), VeloIcons.VOLUME);
                    setIdle(null);
                }
                return true;
            }
            case VeloAssistantCommands.CAMERA:
                return phoneAction(VeloAssistantPhone.camera(c.hour), c, "Máy chưa có ứng dụng máy ảnh.");
            case VeloAssistantCommands.NEW_TAB: {
                Browser b = browser();
                if (b != null) {
                    b.newTab();
                    confirm(c, null);
                    bringBrowserFront();
                } else {
                    confirm(c, null);
                    openInBrowser(null);
                }
                return true;
            }
            case VeloAssistantCommands.READ_PAGE: {
                Browser b = browser();
                if (b == null) {
                    answerLocal("Bạn mở một trang trong Velo trước, rồi gọi mình đọc nhé.");
                    return true;
                }
                confirm(c, null);
                b.readPageAloud();
                bringBrowserFront();
                return true;
            }
            case VeloAssistantCommands.BYE: {
                handsFree = false;
                answerLocal(VeloAssistantCommands.confirmation(c, null));
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!speaking) {
                            close();
                        }
                    }
                }, lastVoice && VeloAssistant.isAutoSpeak(this) ? 2600L : 900L);
                return true;
            }
            default:
                return false;
        }
    }

    private static String cmd_number(VeloAssistantCommands.Command c) {
        return c.number;
    }

    private void bringBrowserFront() {
        Intent i = new Intent(this, VeloBrowserActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            startActivity(i);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "browser front", e);
        }
        closeSoon();
    }

    private boolean phoneAction(Intent i, VeloAssistantCommands.Command c, String missing) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(getPackageManager()) == null) {
                answerLocal(missing);
                return true;
            }
            startActivity(i);
            confirm(c, null);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "phone action", e);
            answerLocal(missing);
        }
        return true;
    }

    private String setTorch(boolean on) {
        if (Build.VERSION.SDK_INT < 23) {
            return "Máy này chưa cho bật đèn pin từ ứng dụng.";
        }
        try {
            android.hardware.camera2.CameraManager cm =
                    (android.hardware.camera2.CameraManager) getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) {
                return "Không tìm thấy đèn flash.";
            }
            for (String id : cm.getCameraIdList()) {
                Boolean flash = cm.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(flash)) {
                    cm.setTorchMode(id, on);
                    return null;
                }
            }
            return "Máy không có đèn flash.";
        } catch (Exception e) {
            VeloLog.w(TAG, "torch", e);
            return "Đèn flash đang được ứng dụng khác (máy ảnh) dùng.";
        }
    }

    private String searchUrl(String q) {
        String tpl = VeloConfig.getSearchTemplate(this);
        if (tpl == null || !tpl.contains("%s")) {
            tpl = "https://www.google.com/search?q=%s";
        }
        return tpl.replace("%s", enc(q));
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    private void confirm(VeloAssistantCommands.Command c, String label) {
        Msg m = addAssistantMsg();
        m.actionLine(VeloAssistantCommands.confirmation(c, label), iconFor(c.type));
        setIdle(null);
        boolean leaves = c.type == VeloAssistantCommands.OPEN || c.type == VeloAssistantCommands.SEARCH
                || c.type == VeloAssistantCommands.YOUTUBE || c.type == VeloAssistantCommands.NAVIGATE
                || c.type == VeloAssistantCommands.SETTINGS || c.type == VeloAssistantCommands.CAMERA
                || c.type == VeloAssistantCommands.NEW_TAB || c.type == VeloAssistantCommands.READ_PAGE;
        if (!leaves && lastVoice && VeloAssistant.isAutoSpeak(this)) {
            speak(VeloAssistantCommands.confirmation(c, label));
        }
    }

    private static String iconFor(int type) {
        switch (type) {
            case VeloAssistantCommands.SEARCH:
                return VeloIcons.SEARCH;
            case VeloAssistantCommands.YOUTUBE:
                return VeloIcons.PLAY;
            case VeloAssistantCommands.ALARM:
            case VeloAssistantCommands.TIMER:
                return VeloIcons.CLOCK;
            case VeloAssistantCommands.TORCH:
                return VeloIcons.SUN;
            case VeloAssistantCommands.NAVIGATE:
                return VeloIcons.GLOBE;
            case VeloAssistantCommands.SETTINGS:
                return VeloIcons.SETTINGS;
            case VeloAssistantCommands.CAMERA:
                return VeloIcons.CAMERA;
            case VeloAssistantCommands.NEW_TAB:
                return VeloIcons.PLUS;
            case VeloAssistantCommands.READ_PAGE:
                return VeloIcons.READ_ALOUD;
            default:
                return VeloIcons.EXTERNAL;
        }
    }

    /** A short local answer (no Gemini). */
    private void answerLocal(String text) {
        Msg m = addAssistantMsg();
        m.done(text, null, null, null);
        setIdle(null);
        if (lastVoice && VeloAssistant.isAutoSpeak(this)) {
            speak(text);
        }
    }

    /** Opens {@code url} in Velo (a new tab) and closes the assistant. */
    private void openInBrowser(String url) {
        VeloGeminiSheet.Host h = host != null ? host.get() : null;
        if (h != null && url != null) {
            h.openInNewTab(url);
        } else {
            Intent i = new Intent(this, VeloBrowserActivity.class);
            if (url != null) {
                i.putExtra(VeloBrowserActivity.EXTRA_INITIAL_URL, url);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(i);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "open url", e);
                return;
            }
        }
        closeSoon();
    }

    private void closeSoon() {
        stopAll();
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    finish();
                    overridePendingTransition(0, 0);
                }
            }
        }, 250L);
    }

    // ------------------------------------------------------------------ calls, messages, questions back

    // ---- 1.2.4: result of an SMS the assistant sent (the phone reports each part)

    private interface SmsDone {
        void onDone(int outcome, int errorCode);
    }

    private static final class SmsWait {
        int left;
        int error;
        boolean failed;
        final SmsDone done;

        SmsWait(int parts, SmsDone done) {
            this.left = parts;
            this.done = done;
        }
    }

    private int smsToken = (int) (android.os.SystemClock.elapsedRealtime() & 0x3FFF);
    private final java.util.Map<Integer, SmsWait> smsWaits = new java.util.HashMap<Integer, SmsWait>();
    private boolean smsReceiverOn;
    private final android.content.BroadcastReceiver smsSentReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            int token = intent.getIntExtra(VeloAssistantPhone.EXTRA_SMS_TOKEN, -1);
            SmsWait w = smsWaits.get(token);
            if (w == null) {
                return;
            }
            int code = getResultCode();
            if (code != RESULT_OK) {
                w.failed = true;
                w.error = code;
            }
            w.left--;
            if (w.left <= 0) {
                smsWaits.remove(token);
                w.done.onDone(w.failed ? VeloAssistantPhone.SMS_FAILED : VeloAssistantPhone.SMS_OK, w.error);
            }
        }
    };

    private void registerSmsReceiver() {
        android.content.IntentFilter f = new android.content.IntentFilter(VeloAssistantPhone.ACTION_SMS_SENT);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(smsSentReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(smsSentReceiver, f);
            }
            smsReceiverOn = true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "sms receiver", e);
        }
    }

    /** An open question ("Gửi nhé?", "Gọi ai?", "Nhắn gì?"); the next thing said or typed answers it. */
    private final class Pending {
        static final int OTHER = -100;
        static final int YES = -1;
        static final int NO = -2;
        static final int TEXT = -3;
        Runnable yes;
        Runnable no;
        List<VeloAssistantPhone.Contact> choices;
        Choice onChoice;
        /** Free text expected (the message body): any answer but "hủy" goes here. */
        TextAnswer onText;
        Runnable onDismiss;

        int answer(String text) {
            int yn = VeloAssistantCommands.yesNo(text);
            if (onText != null) {
                if (yn == 0) {
                    return NO;
                }
                lastText = text;
                return TEXT;
            }
            if (choices != null) {
                if (yn == 0) {
                    return NO;
                }
                int o = VeloAssistantCommands.ordinal(text);
                if (o == 99) {
                    o = choices.size() - 1;
                }
                if (o >= 0 && o < choices.size()) {
                    return o;
                }
                int best = -1;
                int bestScore = 59;
                for (int i = 0; i < choices.size(); i++) {
                    int sc = VeloAssistantCommands.nameScore(text, choices.get(i).name);
                    if (sc > bestScore) {
                        bestScore = sc;
                        best = i;
                    }
                }
                return best >= 0 ? best : OTHER;
            }
            return yn == 1 ? YES : yn == 0 ? NO : OTHER;
        }

        String lastText;

        void choose(int a) {
            if (a == TEXT && onText != null) {
                onText.onText(lastText);
            } else if (a >= 0 && onChoice != null && choices != null && a < choices.size()) {
                onChoice.onChoice(choices.get(a));
            }
        }

        void dismissQuietly() {
            if (onDismiss != null) {
                onDismiss.run();
            }
        }
    }

    private interface Choice {
        void onChoice(VeloAssistantPhone.Contact c);
    }

    private interface TextAnswer {
        void onText(String text);
    }

    /** Asks for a permission set, then runs {@code then} (which re-checks and falls back by itself). */
    private boolean needPermissions(Runnable then, String... perms) {
        if (Build.VERSION.SDK_INT < 23) {
            return false;
        }
        List<String> missing = new ArrayList<String>();
        for (String p : perms) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED && !askedPermissions.contains(p)) {
                missing.add(p);
            }
        }
        if (missing.isEmpty()) {
            return false;
        }
        askedPermissions.addAll(missing);
        afterPermission = then;
        awaitingResult = true;
        requestPermissions(missing.toArray(new String[0]), REQ_PHONE);
        return true;
    }

    private final java.util.Set<String> askedPermissions = new java.util.HashSet<String>();

    /** Finds {@code name} in the contacts, then calls / drafts the message (asks which one when several match). */
    private void resolveContact(final String name, final boolean sms, final String body) {
        resolveContact(name, sms, body, true);
    }

    /** {@code autoDial} false: the request did not come from the user's own words (a Gemini action line). */
    private void resolveContact(final String name, final boolean sms, final String body, final boolean autoDial) {
        if (name == null || name.trim().isEmpty()) {
            answerLocal(sms ? "Bạn muốn nhắn tin cho ai?" : "Bạn muốn gọi cho ai?");
            return;
        }
        if (needPermissions(new Runnable() {
            @Override
            public void run() {
                resolveContact(name, sms, body, autoDial);
            }
        }, sms ? new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS}
                : new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE})) {
            return;
        }
        if (!VeloAssistantPhone.has(this, Manifest.permission.READ_CONTACTS)) {
            answerLocal("Mình cần quyền Danh bạ để tìm \"" + name + "\". Bạn có thể đọc số điện thoại thay cho tên.");
            return;
        }
        setThinking();
        subtitle.setText("Đang tìm " + name + " trong danh bạ…");
        final Context app = getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                final List<VeloAssistantPhone.Contact> found = VeloAssistantPhone.findContacts(app, name);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (closing || isFinishing()) {
                            return;
                        }
                        if (found.isEmpty()) {
                            String[] pk = VeloAssistantCommands.packagesFor(name);
                            if (!sms && pk != null) {
                                openApp(new VeloAssistantCommands.Command(VeloAssistantCommands.OPEN, name, null, 0, 0,
                                        null, null, false), null);
                                return;
                            }
                            answerLocal("Mình không thấy \"" + name + "\" trong danh bạ. Bạn nói lại tên như đã lưu, "
                                    + "hoặc đọc số điện thoại nhé.");
                        } else if (found.size() == 1) {
                            VeloAssistantPhone.Contact c = found.get(0);
                            if (sms) {
                                smsDraft(c.name, c.number, body);
                            } else {
                                // 1.2.4: only a name that matches the contact exactly starts the countdown
                                confirmCall(c.name, c.number, autoDial && VeloAssistantPhone.isSureMatch(c.score));
                            }
                        } else {
                            chooseContact(found, sms, body);
                        }
                    }
                });
            }
        });
    }

    private void chooseContact(final List<VeloAssistantPhone.Contact> list, final boolean sms, final String body) {
        final Msg m = addAssistantMsg();
        StringBuilder say = new StringBuilder(sms ? "Bạn muốn nhắn cho ai: " : "Bạn muốn gọi ai: ");
        final LinearLayout card = actionCard(sms ? VeloIcons.MESSAGE : VeloIcons.PHONE,
                "Có " + list.size() + " người trùng tên", "Chạm để chọn, hoặc nói tên / số thứ tự");
        final Pending p = new Pending();
        for (int i = 0; i < list.size(); i++) {
            final VeloAssistantPhone.Contact c = list.get(i);
            if (i > 0) {
                say.append(i == list.size() - 1 ? ", hay " : ", ");
            }
            say.append(c.name);
            TextView row = VeloTheme.text(this, (i + 1) + ".  " + c.name + "   " + VeloAssistantPhone.prettyNumber(c.number),
                    14f, fg(), false);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(VeloTheme.ripple(this, dark ? 0x14FFFFFF : 0x0A000000, 12f, dark));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (pending == p) {
                        pending = null;
                    }
                    p.onChoice.onChoice(c);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(4);
            card.addView(row, lp);
        }
        say.append("?");
        p.choices = list;
        p.onChoice = new Choice() {
            @Override
            public void onChoice(VeloAssistantPhone.Contact c) {
                card.setAlpha(0.5f);
                setChildrenEnabled(card, false);
                if (sms) {
                    smsDraft(c.name, c.number, body);
                } else {
                    confirmCall(c.name, c.number, true); // picked by the user from the list
                }
            }
        };
        p.no = new Runnable() {
            @Override
            public void run() {
                card.setAlpha(0.5f);
                setChildrenEnabled(card, false);
                answerLocal("Đã hủy.");
            }
        };
        pending = p;
        m.card(say.toString(), card);
        askBack(say.toString());
    }

    /**
     * Call card: name, number, "Gọi ngay" / "Hủy". {@code auto}: a 3-second light bar, then the call starts
     * (the user said this number or exactly this contact). Otherwise (1.2.4: the name only resembles a
     * contact, or Gemini asked for the call) nothing is dialled until the user taps or says "gọi đi".
     */
    private void confirmCall(final String name, final String number, final boolean auto) {
        if (needPermissions(new Runnable() {
            @Override
            public void run() {
                confirmCall(name, number, auto);
            }
        }, Manifest.permission.CALL_PHONE)) {
            return;
        }
        handsFree = false;
        final Msg m = addAssistantMsg();
        String who = name != null && !name.equals(number) ? name : VeloAssistantPhone.prettyNumber(number);
        final LinearLayout card = actionCard(VeloIcons.PHONE, who, VeloAssistantPhone.prettyNumber(number));
        final View bar = new View(this);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{VeloAssistantFx.BLUE, VeloAssistantFx.VIOLET, VeloAssistantFx.TEAL});
        g.setCornerRadius(dp(2));
        bar.setBackground(g);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        blp.topMargin = dp(10);
        card.addView(bar, blp);
        final boolean[] done = {false};
        final Runnable doCall = new Runnable() {
            @Override
            public void run() {
                if (done[0] || closing) {
                    return;
                }
                done[0] = true;
                if (pending != null && pending.yes == this) {
                    pending = null;
                }
                bar.animate().cancel();
                bar.setVisibility(View.GONE);
                setChildrenEnabled(card, false);
                if (VeloAssistantPhone.call(VeloAssistantActivity.this, number)) {
                    m.text.setText(VeloAssistantPhone.has(VeloAssistantActivity.this, Manifest.permission.CALL_PHONE)
                            ? "Đang gọi " + (name != null ? name : number) + "…"
                            : "Mình đã mở sẵn số, bạn bấm nút gọi nhé.");
                    stopAll();
                    closeSoon();
                } else {
                    m.text.setText("Máy không gọi được lúc này.");
                }
            }
        };
        final Runnable cancelCall = new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                main.removeCallbacks(doCall);
                bar.animate().cancel();
                bar.setVisibility(View.GONE);
                setChildrenEnabled(card, false);
                card.setAlpha(0.55f);
                m.text.setText("Đã hủy cuộc gọi.");
                setIdle(null);
            }
        };
        LinearLayout buttons = buttonRow();
        buttons.addView(primaryButton(VeloIcons.PHONE, "Gọi ngay", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                main.removeCallbacks(doCall);
                doCall.run();
            }
        }));
        buttons.addView(action(VeloIcons.CLOSE, "Hủy", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pending = null;
                cancelCall.run();
            }
        }));
        card.addView(buttons);
        Pending p = new Pending();
        p.yes = doCall;
        p.no = cancelCall;
        p.onDismiss = cancelCall;
        pending = p;
        if (!auto) {
            bar.setVisibility(View.GONE);
            m.card("Gọi " + who + "? Bấm Gọi ngay (hoặc nói \"gọi đi\").", card);
            askBack("Gọi " + who + " nhé?");
            return;
        }
        m.card("Gọi " + who + " sau 3 giây…", card);
        bar.setPivotX(0f);
        bar.animate().scaleX(0f).setDuration(CALL_COUNTDOWN_MS).setInterpolator(new android.view.animation.LinearInterpolator()).start();
        main.postDelayed(doCall, CALL_COUNTDOWN_MS);
        setIdle(null);
        if (lastVoice && VeloAssistant.isAutoSpeak(this)) {
            speak("Gọi " + who + ".");
        }
    }

    /** Message card: recipient, the text (editable), "Gửi" / "Mở Tin nhắn" / "Hủy"; asks before sending. */
    private void smsDraft(final String name, final String number, String body) {
        if (body == null || body.trim().isEmpty()) {
            final Pending p = new Pending();
            p.onText = new TextAnswer() {
                @Override
                public void onText(String text) {
                    smsDraft(name, number, text);
                }
            };
            p.no = new Runnable() {
                @Override
                public void run() {
                    answerLocal("Đã hủy tin nhắn.");
                }
            };
            pending = p;
            String q = "Bạn muốn nhắn gì cho " + (name != null ? name : number) + "?";
            Msg m = addAssistantMsg();
            m.done(q, null, null, null);
            askBack(q);
            return;
        }
        final String text0 = body.trim();
        final Msg m = addAssistantMsg();
        String who = name != null && !name.equals(number) ? name : VeloAssistantPhone.prettyNumber(number);
        final LinearLayout card = actionCard(VeloIcons.MESSAGE, "Tới " + who, VeloAssistantPhone.prettyNumber(number));
        final EditText edit = new EditText(this);
        edit.setText(text0);
        edit.setTextSize(15f);
        edit.setTextColor(fg());
        edit.setBackground(VeloTheme.panel(this, dark ? 0x14FFFFFF : 0x0A000000, 12f, 0, 0));
        edit.setPadding(dp(12), dp(10), dp(12), dp(10));
        edit.setMinLines(2);
        edit.setMaxLines(6);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(8);
        card.addView(edit, elp);
        final boolean[] done = {false};
        final Runnable send = new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                final String msgText = edit.getText().toString().trim();
                if (msgText.isEmpty()) {
                    return;
                }
                if (needPermissions(this, Manifest.permission.SEND_SMS)) {
                    return;
                }
                done[0] = true;
                if (pending != null && pending.yes == this) {
                    pending = null;
                }
                setChildrenEnabled(card, false);
                final int token = ++smsToken;
                int parts = VeloAssistantPhone.sendSms(VeloAssistantActivity.this, number, msgText, token);
                if (parts > 0) {
                    // 1.2.4: "Đã gửi" only once the phone reports every part as sent
                    final String to = name != null ? name : number;
                    m.text.setText("Đang gửi tin nhắn cho " + to + "…");
                    card.setAlpha(0.7f);
                    setIdle(null);
                    final SmsWait wait = new SmsWait(parts, new SmsDone() {
                        @Override
                        public void onDone(int outcome, int errorCode) {
                            if (isFinishing()) {
                                return;
                            }
                            if (outcome == VeloAssistantPhone.SMS_OK) {
                                m.text.setText("Đã gửi tin nhắn cho " + to + ".");
                                if (lastVoice && VeloAssistant.isAutoSpeak(VeloAssistantActivity.this)) {
                                    speak("Đã gửi.");
                                }
                            } else if (outcome == VeloAssistantPhone.SMS_FAILED) {
                                m.text.setText("Tin nhắn cho " + to + " chưa gửi được: "
                                        + VeloAssistantPhone.smsErrorLabel(errorCode) + ".");
                                if (lastVoice && VeloAssistant.isAutoSpeak(VeloAssistantActivity.this)) {
                                    speak("Tin nhắn chưa gửi được.");
                                }
                            } else {
                                m.text.setText("Máy chưa xác nhận tin nhắn cho " + to
                                        + " đã gửi. Bạn kiểm tra lại trong ứng dụng Tin nhắn nhé.");
                            }
                        }
                    });
                    smsWaits.put(token, wait);
                    main.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (smsWaits.remove(token) != null) {
                                wait.done.onDone(VeloAssistantPhone.SMS_UNKNOWN, 0);
                            }
                        }
                    }, VeloAssistantPhone.SMS_RESULT_TIMEOUT_MS);
                } else if (VeloAssistantPhone.composeSms(VeloAssistantActivity.this, number, msgText)) {
                    m.text.setText("Mình đã mở Tin nhắn với nội dung soạn sẵn, bạn bấm Gửi nhé.");
                    closeSoon();
                } else {
                    m.text.setText("Máy không gửi được tin nhắn lúc này.");
                    setChildrenEnabled(card, true);
                    done[0] = false;
                }
            }
        };
        final Runnable cancel = new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                setChildrenEnabled(card, false);
                card.setAlpha(0.55f);
                m.text.setText("Đã hủy tin nhắn.");
                setIdle(null);
            }
        };
        LinearLayout buttons = buttonRow();
        buttons.addView(primaryButton(VeloIcons.SEND, "Gửi", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pending = null;
                send.run();
            }
        }));
        buttons.addView(action(VeloIcons.EXTERNAL, "Mở Tin nhắn", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pending = null;
                done[0] = true;
                if (VeloAssistantPhone.composeSms(VeloAssistantActivity.this, number, edit.getText().toString())) {
                    closeSoon();
                }
            }
        }));
        buttons.addView(action(VeloIcons.CLOSE, "Hủy", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pending = null;
                cancel.run();
            }
        }));
        card.addView(buttons);
        Pending p = new Pending();
        p.yes = send;
        p.no = cancel;
        pending = p;
        m.card("Mình soạn sẵn tin nhắn, bạn xem rồi bấm Gửi (hoặc nói \"gửi đi\"):", card);
        askBack("Mình soạn tin cho " + who + ": " + text0 + ". Gửi nhé?");
    }

    /**
     * A message in a chat app (Zalo, Telegram, Messenger, WhatsApp, Viber): Velo writes it, the user checks it, then
     * Velo opens the recipient's direct chat thread via phone/username deep link (or the app's share screen).
     */
    private void chatDraft(final String app, final String who, String body) {
        final String label = VeloAssistantCommands.chatLabel(app);
        final String pkg = VeloAssistantPhone.chatPackage(this, app);
        if (pkg == null) {
            answerLocal("Máy chưa cài " + label + ".");
            return;
        }
        if (body == null || body.trim().isEmpty()) {
            final Pending p = new Pending();
            p.onText = new TextAnswer() {
                @Override
                public void onText(String text) {
                    chatDraft(app, who, text);
                }
            };
            p.no = new Runnable() {
                @Override
                public void run() {
                    answerLocal("Đã hủy.");
                }
            };
            pending = p;
            String q = "Bạn muốn nhắn gì" + (who != null ? " cho " + who : "") + " qua " + label + "?";
            Msg m = addAssistantMsg();
            m.done(q, null, null, null);
            askBack(q);
            return;
        }
        final String text0 = body.trim();
        final Msg m = addAssistantMsg();
        final LinearLayout card = actionCard(VeloIcons.MESSAGE, who != null ? "Tới " + who : "Nhắn qua " + label,
                "Qua " + label);
        final EditText edit = new EditText(this);
        edit.setText(text0);
        edit.setTextSize(15f);
        edit.setTextColor(fg());
        edit.setBackground(VeloTheme.panel(this, dark ? 0x14FFFFFF : 0x0A000000, 12f, 0, 0));
        edit.setPadding(dp(12), dp(10), dp(12), dp(10));
        edit.setMinLines(2);
        edit.setMaxLines(6);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(8);
        card.addView(edit, elp);
        final String[] resolvedPhone = {who != null ? VeloAssistantCommands.phoneNumber(VeloAssistantCommands.fold(who)) : null};
        if (who != null && resolvedPhone[0] == null && VeloAssistantPhone.has(this, Manifest.permission.READ_CONTACTS)) {
            final Context appCtx = getApplicationContext();
            VeloExecutors.io(new Runnable() {
                @Override
                public void run() {
                    final String found = VeloAssistantPhone.resolveExactChatPhone(appCtx, who);
                    if (found != null) {
                        resolvedPhone[0] = found;
                    }
                }
            });
        }
        final boolean[] done = {false};
        final Runnable send = new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                String msgText = edit.getText().toString().trim();
                if (msgText.isEmpty()) {
                    return;
                }
                done[0] = true;
                if (pending != null && pending.yes == this) {
                    pending = null;
                }
                setChildrenEnabled(card, false);
                int sentMode = VeloAssistantPhone.openChatMessage(
                        VeloAssistantActivity.this, app, pkg, who, resolvedPhone[0], msgText);
                if (sentMode == 2) {
                    m.text.setText("Mình đã mở thẳng cuộc trò chuyện"
                            + (who != null ? " với " + who : "") + " trên " + label
                            + " kèm nội dung soạn sẵn, bạn bấm Gửi nhé.");
                    closeSoon();
                } else if (sentMode == 1) {
                    m.text.setText("Mình đã mở cuộc trò chuyện"
                            + (who != null ? " với " + who : "") + " trên " + label
                            + " và chép sẵn nội dung vào bộ nhớ tạm, bạn dán rồi bấm Gửi nhé.");
                    closeSoon();
                } else if (sentMode == 3) {
                    m.text.setText("Mình đã mở " + label + " với nội dung soạn sẵn, bạn chọn "
                            + (who != null ? who : "người nhận") + " rồi bấm Gửi nhé.");
                    closeSoon();
                } else {
                    m.text.setText("Không mở được " + label + " lúc này.");
                    setChildrenEnabled(card, true);
                    done[0] = false;
                }
            }
        };
        final Runnable cancel = new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                setChildrenEnabled(card, false);
                card.setAlpha(0.55f);
                m.text.setText("Đã hủy tin nhắn.");
                setIdle(null);
            }
        };
        LinearLayout buttons = buttonRow();
        buttons.addView(primaryButton(VeloIcons.SEND, "Gửi", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pending = null;
                send.run();
            }
        }));
        buttons.addView(action(VeloIcons.CLOSE, "Hủy", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pending = null;
                cancel.run();
            }
        }));
        card.addView(buttons);
        Pending p = new Pending();
        p.yes = send;
        p.no = cancel;
        pending = p;
        m.card("Mình soạn sẵn tin nhắn, bạn xem rồi bấm Gửi (hoặc nói \"gửi đi\"):", card);
        askBack("Mình soạn tin gửi " + (who != null ? who + " " : "") + "qua " + label + ": " + text0 + ". Gửi nhé?");
    }

    /** Says the question (voice) and listens for the answer; typed conversations just show it. */
    private void askBack(String question) {
        setIdle(null);
        if (lastVoice) {
            listenAfterSpeech = true;
            if (VeloAssistant.isAutoSpeak(this)) {
                speak(question);
            } else {
                listenAfterSpeech = false;
                startListening();
            }
        }
    }

    private boolean listenAfterSpeech;

    private LinearLayout actionCard(String icon, String title, String sub) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        if (VeloGlass.on(this)) {
            card.setBackground(VeloTheme.panel(this, VeloTheme.surface(this, false), 20f, 0, 0));
        } else {
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    dark ? new int[]{0xFF1B1D33, 0xFF12262B} : new int[]{0xFFF1EEFF, 0xFFE6F8F6});
            bg.setCornerRadius(dp(18));
            bg.setStroke(Math.max(1, dp(1)), dark ? 0x337C5CFF : 0x2A7C5CFF);
            card.setBackground(bg);
        }
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = new ImageView(this);
        ic.setScaleType(ImageView.ScaleType.CENTER);
        GradientDrawable chip = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{VeloAssistantFx.BLUE, VeloAssistantFx.VIOLET, VeloAssistantFx.TEAL});
        chip.setShape(GradientDrawable.OVAL);
        ic.setBackground(chip);
        ic.setImageDrawable(VeloIcons.stroke(this, icon, 19, 0xFFFFFFFF));
        top.addView(ic, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, 0, 0);
        TextView t = VeloTheme.text(this, title, 16f, fg(), true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView st = VeloTheme.text(this, sub, 12.5f, fg2(), false);
            st.setFontFeatureSettings("tnum");
            col.addView(st);
        }
        top.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(top);
        return card;
    }

    private LinearLayout buttonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    private View primaryButton(String icon, String label, View.OnClickListener l) {
        TextView t = VeloTheme.text(this, label, 13.5f, 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setCompoundDrawablesWithIntrinsicBounds(VeloIcons.stroke(this, icon, 16, 0xFFFFFFFF), null, null, null);
        t.setCompoundDrawablePadding(dp(6));
        t.setPadding(dp(14), dp(8), dp(16), dp(8));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{VeloAssistantFx.BLUE, VeloAssistantFx.VIOLET});
        g.setCornerRadius(dp(99));
        t.setBackground(g);
        t.setOnClickListener(l);
        VeloMotion.pressFeedback(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private static void setChildrenEnabled(View v, boolean on) {
        v.setEnabled(on);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                setChildrenEnabled(g.getChildAt(i), on);
            }
        }
    }

    /** Runs an action line Gemini added to its answer ([[velo:call|…]] …). */
    private void runGeminiAction(String[] a) {
        String type = a[0];
        String arg = a[1];
        String extra = a[2];
        if ("call".equals(type)) {
            String num = VeloAssistantCommands.phoneNumber(VeloAssistantCommands.fold(arg));
            // 1.2.4: a call Gemini asks for (its answer may be built from web pages) never dials by
            // itself: the card waits for "Gọi ngay" / "gọi đi".
            if (num != null) {
                confirmCall(arg, num, false);
            } else {
                resolveContact(arg, false, null, false);
            }
        } else if ("sms".equals(type)) {
            String num = VeloAssistantCommands.phoneNumber(VeloAssistantCommands.fold(arg));
            if (num != null) {
                smsDraft(arg, num, extra);
            } else {
                resolveContact(arg, true, extra);
            }
        } else if ("zalo".equals(type)) {
            chatDraft("zalo", null, extra.isEmpty() ? arg : extra);
        } else if ("chat".equals(type)) {
            String key = VeloAssistantCommands.chatAppKey(arg);
            String[] wb = extra.split("\\|", 2);
            String who = wb[0].trim().isEmpty() ? null : wb[0].trim();
            chatDraft(key != null ? key : "zalo", who, wb.length > 1 ? wb[1].trim() : "");
        } else if ("open".equals(type)) {
            String f = VeloAssistantCommands.fold(arg).trim();
            openApp(new VeloAssistantCommands.Command(VeloAssistantCommands.OPEN, arg, VeloAssistantCommands.siteFor(f),
                    0, 0, VeloAssistantCommands.systemAppFor(f), null, false), null);
        } else if ("navigate".equals(type)) {
            runCommand(new VeloAssistantCommands.Command(VeloAssistantCommands.NAVIGATE, arg, null, 0, 0));
        } else if ("settings".equals(type)) {
            String key = VeloAssistantCommands.settingsKey(VeloAssistantCommands.fold(arg));
            runCommand(new VeloAssistantCommands.Command(VeloAssistantCommands.SETTINGS, arg, null, 0, 0,
                    key != null ? key : "settings", null, false));
        }
    }

    // ------------------------------------------------------------------ Gemini

    private Msg currentMsg;

    /**
     * Asks Gemini. {@code showUser}: the user bubble is already there (false for page prompt chips, which add
     * their own short label). {@code fresh}: page prompts start a new conversation about the page.
     */
    private void askGemini(final String prompt, boolean userShown, boolean fresh) {
        final String check = recheckAnswer;
        recheckAnswer = null;
        if (busy) {
            VeloGemini.cancelNow(cancel);
            busy = false;
            if (currentMsg != null) {
                currentMsg.stopped();
            }
            if (!turns.isEmpty() && turns.get(turns.size() - 1).user) {
                turns.remove(turns.size() - 1);
            }
        }
        if (!VeloGemini.isConnected(this)) {
            Msg m = addAssistantMsg();
            m.needKey(prompt);
            setIdle(null);
            return;
        }
        if (!userShown) {
            addUserBubble(labelFor(prompt));
        }
        if (fresh) {
            turns.clear();
        }
        refreshEmptyState();
        cancel = new AtomicBoolean(false);
        final AtomicBoolean myCancel = cancel;
        turns.add(new VeloGemini.Turn(true, check == null ? prompt : "Kiểm chứng lại: " + prompt));
        final Msg msg = addAssistantMsg();
        currentMsg = msg;
        busy = true;
        setThinking();
        scrollToEnd(true);

        final boolean voice = lastVoice && userShown;
        final int style = VeloAssistant.getAnswerStyle(this);
        // 1.2.3: read live feeds or web sources first when the request needs current facts, news, or the open tab
        final VeloAssistantWeb.Plan plan = page == null && userShown
                ? check != null ? VeloAssistantWeb.planForSearch(prompt)
                : VeloAssistantWeb.plan(prompt, browser() != null, VeloAssistant.isWebSearch(this)) : null;
        if (plan != null && plan.kind == VeloAssistantWeb.NONE && !VeloAssistant.isWebSearch(this)
                && VeloAssistantWeb.mustHaveSource(prompt, VeloAssistantWeb.plan(prompt, false, true))) {
            onAnswer(msg, VeloAnswerCheck.WEB_OFF, null, null, null, voice);
            return;
        }
        if (plan != null && plan.kind == VeloAssistantWeb.PAGE) {
            final Browser b = browser();
            if (b == null) {
                busy = false;
                turns.remove(turns.size() - 1);
                msg.error("Không có trang nào đang mở trong Velo.", null);
                setIdle(null);
                return;
            }
            msg.reading("Đang đọc trang đang mở…");
            final AtomicBoolean pageDone = new AtomicBoolean(false);
            final Runnable pageTimeout = new Runnable() {
                @Override
                public void run() {
                    if (!pageDone.compareAndSet(false, true) || myCancel.get() || closing) {
                        return;
                    }
                    busy = false;
                    if (!turns.isEmpty() && turns.get(turns.size() - 1).user) {
                        turns.remove(turns.size() - 1);
                    }
                    msg.error("Trang đang mở chưa phản hồi kịp. Bạn mở lại tab đó rồi bấm Thử lại nhé.", prompt);
                    setIdle(null);
                }
            };
            main.postDelayed(pageTimeout, 2800L);
            b.currentPage(new PageCallback() {
                @Override
                public void onPage(VeloGeminiSheet.Page p) {
                    if (!pageDone.compareAndSet(false, true)) {
                        return;
                    }
                    main.removeCallbacks(pageTimeout);
                    if (myCancel.get() || closing) {
                        return;
                    }
                    if (p == null || TextUtils.isEmpty(p.url)) {
                        busy = false;
                        turns.remove(turns.size() - 1);
                        msg.error("Không có trang nào đang mở trong Velo (hoặc trang đang mở là tab ẩn danh, ngân hàng, "
                                + "đăng nhập: Velo không gửi những trang đó).", null);
                        setIdle(null);
                        return;
                    }
                    if (p.youtubeUrl != null) {
                        // a video: Gemini watches it (same as Hỏi về video)
                        List<VeloGemini.Turn> one = new ArrayList<VeloGemini.Turn>();
                        one.add(new VeloGemini.Turn(true, prompt));
                        String vb = VeloGemini.buildBody(p.title, p.url, null, p.youtubeUrl, one, style);
                        streamAnswer(msg, prompt, vb, null, null, null, null, voice, myCancel, false, null);
                        return;
                    }
                    List<VeloAssistantWeb.Doc> docs = new ArrayList<VeloAssistantWeb.Doc>();
                    String host = UrlClassifier.extractHost(p.url);
                    docs.add(new VeloAssistantWeb.Doc(host != null ? host : "Trang đang mở", p.title, p.url,
                            VeloGemini.trimForPrompt(p.text, VeloAssistantWeb.MAX_CONTEXT_CHARS - 2000)));
                    streamAnswer(msg, prompt, null, null, null, plan, docs, voice, myCancel, false, null);
                }
            });
            return;
        }
        if (plan != null && plan.kind != VeloAssistantWeb.NONE) {
            String statusMsg = plan.kind == VeloAssistantWeb.NEWS ? "Đang đọc báo: " + plan.label() + "…"
                    : plan.kind == VeloAssistantWeb.LIVE ? "Đang lấy " + plan.label() + "…"
                    : plan.kind == VeloAssistantWeb.SEARCH ? "Đang tìm trên web: " + plan.label() + "…"
                    : "Đang đọc " + plan.label() + "…";
            msg.reading(statusMsg);
            subtitle.setText(plan.kind == VeloAssistantWeb.NEWS ? "Đang đọc báo giúp bạn…"
                    : plan.kind == VeloAssistantWeb.LIVE ? "Đang cập nhật số liệu trực tuyến…"
                    : "Đang tìm kiếm trên web…");
            streamAnswer(msg, prompt, null, null, null, plan, null, voice, myCancel, false, check);
            return;
        }
        if (page != null) {
            boolean video = page.youtubeUrl != null && VeloGemini.PROMPT_VIDEO.equals(turns.get(0).text);
            String body = VeloGemini.buildBody(page.title, page.url,
                    video ? null : VeloGemini.trimForPrompt(page.text, VeloGemini.MAX_PAGE_CHARS),
                    video ? page.youtubeUrl : null, turns, style);
            String cacheKey = turns.size() == 1
                    ? VeloGemini.cacheKey(page.url + "|" + page.text.length() + "|s" + style, prompt) : null;
            String cached = cacheKey != null ? VeloGemini.cached(cacheKey) : null;
            if (cached != null) {
                String[] r = reviewAnswer(cached, null, new ArrayList<String[]>(), 1, pageFacts(), "");
                onAnswer(msg, cached, r[0], r[1], null, voice);
                return;
            }
            streamAnswer(msg, prompt, body, null, cacheKey, null, null, voice, myCancel, false, null);
            return;
        }
        streamAnswer(msg, prompt, null, null, null, null, null, voice, myCancel, true, null);
    }

    /**
     * Streams the answer. With a web {@code plan} the sources are read first on the net thread (or {@code docs}
     * already read: the open page) and the request goes to Gemini with them as numbered documents. When
     * {@code allowAgentSearch} is true and Gemini emits {@code [[velo:search|…]]}, Velo performs one automatic
     * multi-source web lookup pass and synthesises the verified answer inside the same message bubble.
     */
    private void streamAnswer(final Msg msg, final String prompt, final String body0, final String fallback0,
                              final String cacheKey, final VeloAssistantWeb.Plan plan,
                              final List<VeloAssistantWeb.Doc> docs0, final boolean voice, final AtomicBoolean myCancel,
                              final boolean allowAgentSearch, final String check) {
        final Context app = getApplicationContext();
        final List<String[]> sources = new ArrayList<String[]>();
        final List<VeloGemini.Turn> snapshot = new ArrayList<VeloGemini.Turn>(turns);
        final boolean web = check != null || VeloAssistant.isWebSearch(this); // the button itself asks for a lookup
        final String level = check != null ? VeloGemini.THINK_HIGH
                : VeloAssistant.thinkingFor(prompt, plan, snapshot.size());
        final String pageFacts = pageFacts();
        final int style = VeloAssistant.getAnswerStyle(this);
        final boolean generalAssistant = page == null;
        final long now = System.currentTimeMillis();
        final AtomicBoolean settled = new AtomicBoolean(false);
        final Runnable uiWatchdog = new Runnable() {
            @Override
            public void run() {
                if (myCancel.get() || closing || !msg.md.isEmpty()) {
                    return;
                }
                if (!settled.compareAndSet(false, true)) {
                    return;
                }
                VeloGemini.cancelNow(myCancel);
                busy = false;
                if (!turns.isEmpty() && turns.get(turns.size() - 1).user) {
                    turns.remove(turns.size() - 1);
                }
                msg.error("Kết nối tới Gemini phản hồi quá lâu. Kiểm tra mạng rồi bấm Thử lại nhé.", prompt);
                handsFree = false;
                setIdle(null);
            }
        };
        main.postDelayed(uiWatchdog, VeloGemini.THINK_HIGH.equals(level) ? 100_000L : 65_000L);
        VeloExecutors.startLong("VeloAssistantAsk", new Runnable() {
            @Override
            public void run() {
                try {
                    String body = body0;
                    String fallback = fallback0;
                    String dev = generalAssistant ? VeloAssistantPhone.deviceStatus(app) : null;
                    String readText = pageFacts;
                    int docCount = 0;
                    boolean strict0 = false;
                    final VeloAssistantPlace place = generalAssistant && plan != null && plan.wantsPlace()
                            ? VeloAssistantPlace.read(app) : null;
                    if (plan != null) {
                        if (place != null) {
                            plan.usePlace(place);
                        } else if (plan.nearby) {
                            if (settled.compareAndSet(false, true)) {
                                main.removeCallbacks(uiWatchdog);
                                final String ask = whereAreYou(app);
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!myCancel.get() && !closing) {
                                            onAnswer(msg, ask, null, null, null, voice);
                                        }
                                    }
                                });
                            }
                            return;
                        }
                        List<VeloAssistantWeb.Doc> docs = docs0 != null ? docs0 : VeloAssistantWeb.read(plan, myCancel);
                        if (myCancel.get()) {
                            main.removeCallbacks(uiWatchdog);
                            return;
                        }
                        List<VeloGemini.Turn> t2 = new ArrayList<VeloGemini.Turn>(snapshot);
                        String ask = check == null ? prompt : VeloAssistant.recheckPrompt(prompt, check);
                        if (docs.isEmpty()) {
                            t2.set(t2.size() - 1, new VeloGemini.Turn(true, ask));
                            strict0 = check != null || VeloAssistantWeb.mustHaveSource(prompt, plan);
                        } else {
                            String aug = VeloAssistantWeb.augment(ask, plan.kind, plan.topic, docs, voice, now);
                            readText = docFacts(docs);
                            docCount = docs.size();
                            t2.set(t2.size() - 1, new VeloGemini.Turn(true, aug));
                            int n = 0;
                            for (VeloAssistantWeb.Doc d : docs) {
                                n++;
                                if (sources.size() < 10 && d.url != null && d.url.startsWith("http")) {
                                    sources.add(new String[]{"[" + n + "] " + d.source, d.url});
                                }
                            }
                        }
                        // Only enable Google Search tool when local web/live lookup returned no documents
                        boolean useSearchTool = docs.isEmpty() && web || check != null;
                        // 1.3.4: one Google tool per question. Keys without billing refuse Search and Maps:
                        // the plain body then answers from what Velo read itself. url_context is free.
                        String tools = place != null && plan.nearby ? VeloAssistant.toolMaps(place.lat, place.lon)
                                : plan.kind == VeloAssistantWeb.URLS && linksArePublic(plan) ? VeloAssistant.TOOL_URL
                                : useSearchTool ? VeloAssistant.TOOL_SEARCH : "";
                        String where = place != null ? place.promptLine() : "";
                        String sys = where + VeloAssistant.systemPrompt(now, VeloAssistant.VN_TIME, voice,
                                useSearchTool, style, dev);
                        body = VeloAssistant.buildBody(sys, t2, tools, style, level);
                        // nothing was read and the answer needs a source: no second try from memory
                        fallback = strict0 ? null : VeloAssistant.buildPlainFallbackBody(where
                                + VeloAssistant.systemPrompt(now, VeloAssistant.VN_TIME, voice, false, style, dev),
                                t2, style, level);
                        final int count = docs.size();
                        final String unit = plan.kind == VeloAssistantWeb.NEWS ? " tin"
                                : plan.kind == VeloAssistantWeb.LIVE ? " nguồn trực tuyến" : " nguồn web";
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!myCancel.get() && !settled.get()) {
                                    msg.reading(count > 0 ? "Đã đối chiếu " + count + unit + ", đang tổng hợp…"
                                            : "Không đọc được nguồn trực tiếp, đang tra cứu thêm…");
                                    subtitle.setText("Đang tổng hợp…");
                                }
                            }
                        });
                    } else if (body == null) {
                        String sys = VeloAssistant.systemPrompt(now, VeloAssistant.VN_TIME, voice, web, style, dev);
                        body = VeloAssistant.buildBody(sys, snapshot, web ? VeloAssistant.TOOL_SEARCH : "", style, level);
                        fallback = VeloAssistant.buildPlainFallbackBody(VeloAssistant.systemPrompt(now,
                                VeloAssistant.VN_TIME, voice, false, style, dev), snapshot, style, level);
                    }
                    final boolean strict = strict0;
                    final String read = readText;
                    final int firstNew = docCount + 1;
                    final String known = knownFacts(snapshot, dev, check, now);
                    final String[] grounding = {null};
                    final boolean hadDocs = plan != null && !sources.isEmpty();
                    final String[] pendingStream = {null};
                    final boolean[] streamScheduled = {false};
                    final Runnable flushStream = new Runnable() {
                        @Override
                        public void run() {
                            String latest;
                            synchronized (pendingStream) {
                                streamScheduled[0] = false;
                                latest = pendingStream[0];
                                pendingStream[0] = null;
                            }
                            if (!myCancel.get() && !settled.get() && latest != null) {
                                String clean = VeloAssistant.stripActions(latest);
                                if (!clean.isEmpty()) {
                                    msg.streaming(clean);
                                    subtitle.setText("Đang trả lời…");
                                }
                            }
                        }
                    };
                    VeloGemini.stream(app, body, fallback, cacheKey, myCancel, new VeloGemini.StreamListener() {
                        @Override
                        public void onGrounding(String dataJson) {
                            grounding[0] = dataJson;
                        }

                        @Override
                        public void onText(final String fullText) {
                            if (strict) {
                                return; // shown only once a source is known
                            }
                            boolean first;
                            boolean schedule = false;
                            synchronized (pendingStream) {
                                first = msg.md.isEmpty() && pendingStream[0] == null;
                                pendingStream[0] = fullText;
                                if (!streamScheduled[0]) {
                                    streamScheduled[0] = true;
                                    schedule = true;
                                }
                            }
                            if (schedule) {
                                if (first) {
                                    main.post(flushStream);
                                } else {
                                    main.postDelayed(flushStream, 28L);
                                }
                            }
                        }

                        @Override
                        public void onSources(List<String[]> s) {
                            if (hadDocs) {
                                return; // the documents Velo read are the sources
                            }
                            synchronized (sources) {
                                VeloAssistant.mergeSources(sources, s, 5);
                            }
                        }

                        @Override
                        public void onDone(final String fullText, String model) {
                            if (!settled.compareAndSet(false, true)) {
                                return;
                            }
                            main.removeCallbacks(uiWatchdog);
                            synchronized (pendingStream) {
                                pendingStream[0] = null;
                                streamScheduled[0] = false;
                            }
                            main.removeCallbacks(flushStream);
                            final String[] act = generalAssistant ? VeloAssistant.parseAction(fullText) : null;
                            if (allowAgentSearch && web && generalAssistant && act != null
                                    && "search".equals(act[0]) && !act[1].isEmpty()) {
                                final String sq = act[1];
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!myCancel.get() && !closing) {
                                            msg.reading("Đang tìm trên web: \"" + sq + "\"…");
                                            subtitle.setText("Đang tìm kiếm trên web…");
                                            streamAnswer(msg, prompt, null, null, null,
                                                    VeloAssistantWeb.planForSearch(sq), null, voice, myCancel, false, null);
                                        }
                                    }
                                });
                                return;
                            }
                            final List<String[]> src;
                            synchronized (sources) {
                                src = new ArrayList<String[]>(sources);
                            }
                            if (strict && src.isEmpty()) {
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!myCancel.get()) {
                                            onAnswer(msg, VeloAnswerCheck.NO_DATA, null, null, null, voice);
                                        }
                                    }
                                });
                                return;
                            }
                            final List<String[]> listed = new ArrayList<String[]>(src);
                            if (grounding[0] != null && !hadDocs) {
                                src.clear(); // numbered again, in the order the answer cites them
                            }
                            final String[] r = reviewAnswer(VeloAssistant.stripActions(fullText), grounding[0], src,
                                    firstNew, read, known);
                            if (src.isEmpty()) {
                                src.addAll(listed);
                            }
                            final String note = VeloAnswerCheck.join(placeNote(place, plan), r[1]);
                            main.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (!myCancel.get()) {
                                        onAnswer(msg, fullText, r[0], note, src, voice);
                                    }
                                }
                            });
                        }

                        @Override
                        public void onError(final String message) {
                            if (!settled.compareAndSet(false, true)) {
                                return;
                            }
                            main.removeCallbacks(uiWatchdog);
                            synchronized (pendingStream) {
                                pendingStream[0] = null;
                                streamScheduled[0] = false;
                            }
                            main.removeCallbacks(flushStream);
                            main.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (myCancel.get()) {
                                        return;
                                    }
                                    busy = false;
                                    if (!turns.isEmpty() && turns.get(turns.size() - 1).user) {
                                        turns.remove(turns.size() - 1);
                                    }
                                    msg.error(strict ? VeloAnswerCheck.NO_DATA + " (" + message + ")" : message, prompt);
                                    handsFree = false;
                                    setIdle(null);
                                }
                            });
                        }
                    });
                } catch (Throwable t) {
                    VeloLog.e(TAG, "assistant worker crashed", t);
                    main.removeCallbacks(uiWatchdog);
                    if (!myCancel.get() && settled.compareAndSet(false, true)) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (myCancel.get() || closing) {
                                    return;
                                }
                                busy = false;
                                if (!turns.isEmpty() && turns.get(turns.size() - 1).user) {
                                    turns.remove(turns.size() - 1);
                                }
                                msg.error("Trợ lý Velo gặp sự cố kết nối tạm thời. Bấm Thử lại nhé.", prompt);
                                handsFree = false;
                                setIdle(null);
                            }
                        });
                    }
                }
            }
        });
    }

    private String labelFor(String prompt) {
        if (VeloGemini.PROMPT_SUMMARY.equals(prompt)) {
            return "Tóm tắt trang này";
        }
        if (VeloGemini.PROMPT_VIDEO.equals(prompt)) {
            return "Tóm tắt video này";
        }
        if (prompt.length() > 80) {
            return prompt.substring(0, 77) + "…";
        }
        return prompt;
    }

    /** What the open page says (page questions), or null. */
    private String pageFacts() {
        return page == null || page.youtubeUrl != null ? null : page.title + "\n" + page.text;
    }

    private static String docFacts(List<VeloAssistantWeb.Doc> docs) {
        StringBuilder b = new StringBuilder();
        for (VeloAssistantWeb.Doc d : docs) {
            b.append(d.title).append('\n').append(d.text).append('\n');
        }
        return b.toString();
    }

    /** Figures an answer may repeat without a source: from the conversation, the phone status, today's date. */
    private static String knownFacts(List<VeloGemini.Turn> turns, String device, String check, long now) {
        StringBuilder b = new StringBuilder(VeloAssistant.nowLine(now)).append('\n');
        for (VeloGemini.Turn t : turns) {
            if (t.user || check == null) { // an answer being checked does not vouch for itself
                b.append(t.text).append('\n');
            }
        }
        return device == null ? b.toString() : b.append(device).toString();
    }

    /** A failure of the check never costs the answer. */
    private static String[] reviewAnswer(String text, String grounding, List<String[]> src, int firstNew,
                                         String read, String known) {
        try {
            return VeloAnswerCheck.review(text, grounding, src, firstNew, read, known);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "answer check", e);
            return new String[]{text, null};
        }
    }

    /** Pasted links Gemini may open itself: never bank, sign-in or local addresses. */
    private static boolean linksArePublic(VeloAssistantWeb.Plan plan) {
        for (VeloAssistantWeb.Source s : plan.sources) {
            if (VeloGemini.isSensitive(s.url)) {
                return false;
            }
        }
        return !plan.sources.isEmpty();
    }

    private static String whereAreYou(Context app) {
        return "Mình chưa biết bạn đang ở đâu. Bạn cho mình tên khu vực (ví dụ: gần hồ Gươm), "
                + (VeloAssistantPlace.incognitoVisible(app) ? "vì ở chế độ ẩn danh Velo không dùng vị trí."
                : VeloAssistantPlace.usable(app) ? "hoặc bật định vị của máy rồi hỏi lại nhé."
                : "hoặc bật \"Cho trợ lý dùng vị trí\" trong Cài đặt của Velo nhé.");
    }

    /** The line that says a place was used (pin sign), or that Hà Nội was assumed. */
    private static String placeNote(VeloAssistantPlace place, VeloAssistantWeb.Plan plan) {
        if (place != null) {
            return "\uD83D\uDCCD Đã dùng vị trí gần đúng: " + place.label();
        }
        return plan != null && plan.cityGuessed ? "Câu hỏi không nêu nơi nào nên mình lấy "
                + VeloAssistantWeb.DEFAULT_CITY + ". Bật \"Cho trợ lý dùng vị trí\" trong Cài đặt để lấy đúng nơi bạn ở." : null;
    }

    /** "Kiểm chứng lại" under an answer: the same question, looked up and thought through again. */
    private void recheck(String question, String answer) {
        if (busy) {
            return;
        }
        stopSpeaking();
        lastVoice = false;
        handsFree = false;
        addUserBubble("Kiểm chứng lại: " + labelFor(question));
        recheckAnswer = answer;
        askGemini(question, true, false);
    }

    /** {@code shown}: the answer with source numbers and marks ({@code raw} itself when null). */
    private void onAnswer(Msg msg, String raw, String shown, String note, List<String[]> sources, boolean voice) {
        busy = false;
        String[] act = page == null ? VeloAssistant.parseAction(raw) : null;
        if (act != null && "search".equals(act[0])) {
            act = null;
        }
        int curStyle = VeloAssistant.getAnswerStyle(this);
        String text = VeloAssistant.stripActions(raw);
        if (text.isEmpty() && act != null) {
            text = VeloAssistant.actionFallbackLine(curStyle);
        } else if (text.isEmpty()) {
            text = VeloAssistant.missingInfoLine(curStyle);
        }
        String question = turns.isEmpty() ? null : turns.get(turns.size() - 1).text;
        turns.add(new VeloGemini.Turn(false, text));
        msg.done(shown == null || shown.isEmpty() ? text : shown, sources, note, act == null ? question : null);
        if (page == null) {
            VeloAssistant.saveHistory(this, turns);
        }
        refreshEmptyState();
        if (act != null) {
            // the action card speaks / asks for itself
            runGeminiAction(act);
            return;
        }
        if (voice && VeloAssistant.isAutoSpeak(this)) {
            speak(text);
        } else {
            handsFree = false;
            setIdle(null);
        }
    }

    // ------------------------------------------------------------------ voice out

    private void speak(String md) {
        List<String> paras = VeloAssistant.speechParagraphs(md);
        if (paras.isEmpty()) {
            setIdle(null);
            return;
        }
        if (speech == null) {
            speech = new VeloSpeech(this, new VeloSpeech.Listener() {
                @Override
                public void onItemStart(int index) {
                }

                @Override
                public void onFinished() {
                    if (!speaking) {
                        return;
                    }
                    speaking = false;
                    if (closing || isFinishing()) {
                        return;
                    }
                    boolean ask = listenAfterSpeech;
                    listenAfterSpeech = false;
                    if (ask && resumed && pending != null) {
                        main.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (!speaking && !busy && resumed && pending != null) {
                                    startListening();
                                }
                            }
                        }, 220L);
                    } else if (handsFree && resumed && VeloAssistant.isContinuous(VeloAssistantActivity.this)) {
                        main.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (handsFree && !speaking && !busy && resumed) {
                                    startListening();
                                }
                            }
                        }, 280L);
                    } else {
                        setIdle(null);
                    }
                }

                @Override
                public void onNotice(String message) {
                    subtitle.setText(message);
                }
            });
        }
        int style = VeloAssistant.getAnswerStyle(this);
        boolean maleVoice = VeloAssistant.isMaleVoiceForStyle(style);
        float rate = VeloAssistant.speechRateForStyle(style);
        float pitch = VeloAssistant.speechPitchForStyle(style);
        boolean allowNet = VeloConfig.getSpeechVoice(this) != VeloConfig.SPEECH_VOICE_SYSTEM;
        speaking = true;
        setSpeakingUi();
        speech.speak(paras, 0, "", maleVoice, rate, pitch, false, allowNet);
    }

    private void stopSpeaking() {
        if (speaking && speech != null) {
            speaking = false;
            speech.stop();
        }
        speaking = false;
    }

    /** Reads one finished answer aloud (the speaker action under a message). */
    private void readAloud(String md) {
        stopSpeaking();
        handsFree = false;
        speak(md);
    }

    // ------------------------------------------------------------------ thread views

    private void addUserBubble(String text) {
        TextView b = VeloTheme.text(this, text, 15f, 0xFFFFFFFF, false);
        b.setLineSpacing(0f, 1.22f);
        b.setPadding(dp(14), dp(9), dp(14), dp(10));
        b.setTextIsSelectable(true);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{VeloAssistantFx.BLUE, VeloAssistantFx.VIOLET});
        float r = dp(20);
        float s = dp(6);
        g.setCornerRadii(new float[]{r, r, r, r, s, s, r, r});
        b.setBackground(g);
        b.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.76f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.END;
        lp.topMargin = dp(12);
        lp.leftMargin = dp(40);
        thread.addView(b, lp);
        popIn(b);
        scrollToEnd(true);
    }

    private Msg addAssistantMsg() {
        Msg m = new Msg();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        thread.addView(m.row, lp);
        popIn(m.row);
        return m;
    }

    private void popIn(View v) {
        if (!VeloMotion.spatial(this)) {
            return;
        }
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationY(dp(12));
        v.animate().withEndAction(null).setStartDelay(0L).alpha(1f).translationY(0f)
                .setDuration(VeloMotion.duration(this, 240L, false))
                .setInterpolator(VeloMotion.DECELERATE).start();
    }

    private void scrollToEnd(final boolean onlyIfNear) {
        scrollToEnd(onlyIfNear, true);
    }

    private void scrollToEnd(final boolean onlyIfNear, final boolean smooth) {
        threadScroll.post(new Runnable() {
            @Override
            public void run() {
                if (onlyIfNear && !nearBottom()) {
                    return;
                }
                if (thread.getHeight() <= threadScroll.getHeight()) {
                    return;
                }
                int end = thread.getHeight() - threadScroll.getHeight();
                if (smooth && VeloMotion.enabled(VeloAssistantActivity.this)) {
                    threadScroll.smoothScrollTo(0, end);
                } else {
                    threadScroll.scrollTo(0, end);
                }
            }
        });
    }

    private boolean nearBottom() {
        return threadScroll.getScrollY() + threadScroll.getHeight() >= thread.getHeight() - dp(48);
    }

    /** One assistant message: avatar (thinking orb while waiting), text, actions, sources. */
    private final class Msg {
        final LinearLayout row;
        final FrameLayout avatarBox;
        final ImageView avatar;
        final VeloAssistantFx.Orb thinking;
        final LinearLayout col;
        final TextView text;
        final LinearLayout actions;
        String md = "";

        Msg() {
            row = new LinearLayout(VeloAssistantActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            avatarBox = new FrameLayout(VeloAssistantActivity.this);
            avatar = new ImageView(VeloAssistantActivity.this);
            avatar.setImageDrawable(VeloAssistantFx.avatar(VeloAssistantActivity.this, 20, VeloAssistantFx.PALETTE_ASSISTANT));
            avatar.setVisibility(View.GONE);
            avatarBox.addView(avatar, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
            thinking = new VeloAssistantFx.Orb(VeloAssistantActivity.this, VeloAssistantFx.PALETTE_ASSISTANT, false);
            thinking.setState(VeloAssistantFx.Orb.THINK);
            avatarBox.addView(thinking, new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(30), dp(30));
            alp.rightMargin = dp(8);
            row.addView(avatarBox, alp);
            col = new LinearLayout(VeloAssistantActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            text = VeloTheme.text(VeloAssistantActivity.this, "Đang suy nghĩ…", 15.5f, fg2(), false);
            text.setLineSpacing(0f, 1.32f);
            text.setPadding(0, dp(4), 0, 0);
            col.addView(text);
            actions = new LinearLayout(VeloAssistantActivity.this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setVisibility(View.GONE);
            HorizontalScrollView hs = new HorizontalScrollView(VeloAssistantActivity.this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(actions);
            LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            aclp.topMargin = dp(6);
            col.addView(hs, aclp);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        private void settle() {
            thinking.setState(VeloAssistantFx.Orb.OFF);
            thinking.setVisibility(View.GONE);
            avatar.setVisibility(View.VISIBLE);
            text.setTextColor(fg());
        }

        void streaming(String full) {
            boolean near = nearBottom();
            if (thinking.getVisibility() == View.VISIBLE) {
                settle();
                text.setTextIsSelectable(false);
            }
            md = full;
            setRendered(full + " ▍");
            if (near) {
                scrollToEnd(true, false);
            }
        }

        void done(String full, List<String[]> sources, String note, final String question) {
            boolean near = nearBottom();
            settle();
            md = full;
            setRendered(full);
            text.setTextIsSelectable(true);
            if (page != null && page.youtubeUrl != null) {
                text.setMovementMethod(LinkMovementMethod.getInstance());
            }
            if (Build.VERSION.SDK_INT >= 26) {
                text.setDefaultFocusHighlightEnabled(false);
            }
            actions.removeAllViews();
            actions.addView(action(VeloIcons.READ_ALOUD, "Đọc", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    readAloud(md);
                }
            }));
            actions.addView(action(VeloIcons.COPY, "Chép", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Velo", VeloGeminiSheet.render(md).text));
                        Toast.makeText(VeloAssistantActivity.this, "Đã sao chép", Toast.LENGTH_SHORT).show();
                    }
                }
            }));
            actions.addView(action(VeloIcons.SHARE, "Chia sẻ", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Intent s = new Intent(Intent.ACTION_SEND);
                    s.setType("text/plain");
                    s.putExtra(Intent.EXTRA_TEXT, VeloGeminiSheet.render(md).text + (page != null ? "\n\n" + page.url : ""));
                    try {
                        awaitingResult = true;
                        startActivity(Intent.createChooser(s, "Chia sẻ câu trả lời"));
                    } catch (RuntimeException e) {
                        awaitingResult = false;
                    }
                }
            }));
            if (page == null && question != null) {
                final String q = question.startsWith("Kiểm chứng lại: ") ? question.substring(16) : question;
                actions.addView(action(VeloIcons.SHIELD, "Kiểm chứng lại", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        recheck(q, md.replace(VeloAnswerCheck.UNVERIFIED, ""));
                    }
                }));
            }
            if (note != null) {
                TextView n = VeloTheme.text(VeloAssistantActivity.this, note, 12.5f, fg2(), false);
                n.setPadding(0, dp(6), 0, 0);
                col.addView(n, 1);
            }
            if (sources != null) {
                for (final String[] src : sources) {
                    actions.addView(sourceChip(src[0], src[1]));
                }
            }
            actions.setVisibility(View.VISIBLE);
            if (near) {
                scrollToEnd(true);
            }
        }

        /** A line of text plus an interactive card under it (call, message, choices). */
        void card(String line, View card) {
            settle();
            md = line;
            text.setText(line);
            text.setTextColor(fg());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            col.addView(card, 1, lp);
            scrollToEnd(false);
        }

        void reading(String what) {
            text.setText(what);
        }

        void actionLine(String line, String icon) {
            settle();
            md = line;
            text.setText(line);
            text.setTextColor(fg());
            text.setTypeface(VeloTheme.medium());
            avatar.setImageDrawable(VeloIcons.chipLayer(VeloAssistantActivity.this, icon, 20, 3, 0xFFFFFFFF,
                    VeloAssistantFx.TEAL));
        }

        void stopped() {
            settle();
            if (md.isEmpty()) {
                text.setText("Đã dừng.");
                text.setTextColor(fg2());
            } else {
                setRendered(md);
            }
        }

        void error(String message, final String retryPrompt) {
            settle();
            md = "";
            text.setText(message);
            text.setTextColor(dark ? 0xFFFF9DB0 : 0xFFC62848);
            actions.removeAllViews();
            if (retryPrompt != null) {
                actions.addView(action(VeloIcons.REFRESH, "Thử lại", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        thread.removeView(row);
                        askGemini(retryPrompt, true, false);
                    }
                }));
            }
            actions.setVisibility(View.VISIBLE);
            scrollToEnd(true);
        }

        void needKey(final String question) {
            settle();
            text.setText("Mình cần key Gemini (miễn phí) để trả lời câu hỏi này. Kết nối một lần là xong, "
                    + "hoặc mình tìm trên Google giúp bạn ngay.");
            actions.removeAllViews();
            actions.addView(action(VeloIcons.SPARK, "Kết nối Gemini", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VeloGeminiSheet.promptPasteKey(VeloAssistantActivity.this, new Runnable() {
                        @Override
                        public void run() {
                            subtitle.setText(idleSubtitle());
                            thread.removeView(row);
                            askGemini(question, true, false);
                        }
                    });
                }
            }));
            actions.addView(action(VeloIcons.EXTERNAL, "Lấy key", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    VeloGemini.markConnectPending(VeloAssistantActivity.this);
                    openInBrowser(VeloGemini.AI_STUDIO_KEY_URL);
                }
            }));
            actions.addView(action(VeloIcons.SEARCH, "Tìm trên Google", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openInBrowser(searchUrl(question));
                }
            }));
            actions.setVisibility(View.VISIBLE);
            handsFree = false;
            if (lastVoice && VeloAssistant.isAutoSpeak(VeloAssistantActivity.this)) {
                speak("Mình cần key Gemini để trả lời câu này. Bạn có thể kết nối, hoặc để mình tìm trên Google.");
            }
        }

        private void setRendered(String mdText) {
            VeloGeminiSheet.Rendered r = VeloGeminiSheet.render(mdText);
            SpannableStringBuilder sb = new SpannableStringBuilder(r.text);
            for (int[] b : r.bold) {
                if (b[0] < b[1] && b[1] <= sb.length()) {
                    sb.setSpan(new StyleSpan(Typeface.BOLD), b[0], b[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            if (page != null && page.youtubeUrl != null) {
                final int accent = VeloTheme.accent(VeloAssistantActivity.this, false);
                for (final int[] m : r.marks) {
                    if (m[1] > sb.length()) {
                        continue;
                    }
                    sb.setSpan(new ClickableSpan() {
                        @Override
                        public void onClick(View widget) {
                            VeloGeminiSheet.Host h = host != null ? host.get() : null;
                            if (h != null) {
                                h.seekVideoTo(m[2]);
                                close();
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
            text.setText(sb);
        }
    }

    private View action(String icon, String label, View.OnClickListener l) {
        TextView t = VeloTheme.text(this, label, 12.5f, fg2(), true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setCompoundDrawablesWithIntrinsicBounds(VeloIcons.stroke(this, icon, 15, fg2()), null, null, null);
        t.setCompoundDrawablePadding(dp(5));
        t.setPadding(dp(10), dp(6), dp(12), dp(6));
        t.setBackground(VeloTheme.ripple(this, dark ? 0xFF1B1E28 : 0xFFF2F4F8, 99f, dark));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    private View sourceChip(String title, final String uri) {
        String host = UrlClassifier.extractHost(uri);
        String label = title != null && !title.isEmpty() ? title : host;
        // Google asks for its Maps name to be shown whole next to a place
        String tail = label.endsWith(VeloAssistant.MAPS_SUFFIX) ? VeloAssistant.MAPS_SUFFIX : "";
        label = label.substring(0, label.length() - tail.length());
        if (label.length() > 28) {
            label = label.substring(0, 26) + "…";
        }
        label += tail;
        TextView t = (TextView) action(VeloIcons.GLOBE, label, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openInBrowser(uri);
            }
        });
        t.setTextColor(dark ? 0xFF9FC0FF : 0xFF2F5BEA);
        return t;
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF;
        int ag = (a >> 8) & 0xFF;
        int ab = a & 0xFF;
        int br = (b >> 16) & 0xFF;
        int bg = (b >> 8) & 0xFF;
        int bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /** ScrollView with a height cap: the card grows with the conversation up to the cap. */
    static final class MaxScroll extends ScrollView {
        private int maxH;

        MaxScroll(Context ctx) {
            super(ctx);
        }

        void setMaxHeight(int h) {
            if (h != maxH) {
                maxH = h;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            if (maxH > 0) {
                int size = MeasureSpec.getSize(heightSpec);
                int mode = MeasureSpec.getMode(heightSpec);
                int cap = mode == MeasureSpec.UNSPECIFIED ? maxH : Math.min(size, maxH);
                heightSpec = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }
}

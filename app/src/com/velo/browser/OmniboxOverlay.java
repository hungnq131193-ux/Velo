package com.velo.browser;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen Address & Search Omnibox Overlay with clipboard Paste-and-Go,
 * local Bookmarks/History suggestions, and live Google Search autocomplete.
 */
public final class OmniboxOverlay extends LinearLayout {

    public interface Listener {
        void onSubmitInput(String rawInput);
        void onVoiceSearchRequested();
        void onDismissOverlay();
    }

    private final boolean incognito;
    private final BrowserStorage storage;
    private final Listener listener;
    private final LinearLayout topHeader;
    private final ImageView backBtn;
    private final LinearLayout pillBox;
    private final EditText inputField;
    private final ImageView clearOrMicBtn;
    private final LinearLayout suggestionsBox;
    private final View dividerLine;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private volatile int querySeq = 0;
    private String activePageUrl = "";
    private String activePageTitle = "";

    public OmniboxOverlay(final Context ctx, boolean incognito, BrowserStorage storage, final Listener listener) {
        super(ctx);
        this.incognito = incognito;
        this.storage = storage;
        this.listener = listener;
        setOrientation(VERTICAL);
        setTag("velo_omnibox_overlay");
        setClickable(true);
        setFocusable(true);
        VeloGlass.room(this, incognito).meets(VeloTheme.toolbarBg(ctx, incognito));

        // Top 56dp input header
        topHeader = new LinearLayout(ctx);
        topHeader.setOrientation(HORIZONTAL);
        topHeader.setGravity(Gravity.CENTER_VERTICAL);
        topHeader.setMinimumHeight(VeloTheme.dp(ctx, 56));
        topHeader.setPadding(VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 6),
                VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 6));

        backBtn = new ImageView(ctx);
        backBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.BACK, 21, VeloTheme.textPrimary(ctx, incognito)));
        int bp = VeloTheme.dp(ctx, 11);
        backBtn.setPadding(bp, bp, bp, bp);
        backBtn.setContentDescription("Đóng thanh nhập địa chỉ");
        backBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                hide();
            }
        });
        topHeader.addView(backBtn, new LayoutParams(VeloTheme.dp(ctx, 44), VeloTheme.dp(ctx, 44)));

        pillBox = new LinearLayout(ctx);
        pillBox.setOrientation(HORIZONTAL);
        pillBox.setGravity(Gravity.CENTER_VERTICAL);
        pillBox.setMinimumHeight(VeloTheme.dp(ctx, 42));
        pillBox.setPadding(VeloTheme.dp(ctx, 14), 0, VeloTheme.dp(ctx, 6), 0);
        pillBox.setBackground(VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), 21f, 0, 0));

        inputField = new EditText(ctx);
        inputField.setTag("velo_omnibox_edit");
        inputField.setHint("Tìm kiếm hoặc nhập địa chỉ web");
        inputField.setHintTextColor(VeloTheme.textSecondary(ctx, incognito));
        inputField.setTextColor(VeloTheme.textPrimary(ctx, incognito));
        inputField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        inputField.setTypeface(VeloTheme.regular());
        inputField.setSingleLine(true);
        inputField.setSelectAllOnFocus(true);
        inputField.setBackgroundColor(0x00000000);
        inputField.setPadding(0, 0, 0, 0);
        inputField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        inputField.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        inputField.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                boolean enterKey = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN;
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_DONE || enterKey) {
                    submitCurrent();
                    return true;
                }
                return false;
            }
        });
        pillBox.addView(inputField, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clearOrMicBtn = new ImageView(ctx);
        int cp = VeloTheme.dp(ctx, 9);
        clearOrMicBtn.setPadding(cp, cp, cp, cp);
        clearOrMicBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                CharSequence cur = inputField.getText();
                if (cur != null && cur.length() > 0) {
                    inputField.setText("");
                } else if (listener != null) {
                    hideKeyboard();
                    listener.onVoiceSearchRequested();
                }
            }
        });
        pillBox.addView(clearOrMicBtn, new LayoutParams(VeloTheme.dp(ctx, 38), VeloTheme.dp(ctx, 38)));

        topHeader.addView(pillBox, new LayoutParams(0, VeloTheme.dp(ctx, 42), 1f));
        addView(topHeader, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dividerLine = VeloTheme.hairline(this, incognito);
        VeloTheme.header(topHeader, dividerLine, incognito);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        suggestionsBox = new LinearLayout(ctx);
        suggestionsBox.setOrientation(VERTICAL);
        if (VeloGlass.on(ctx)) {
            suggestionsBox.setPadding(VeloTheme.dp(ctx, 10), 0, VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 14));
        }
        scroll.addView(suggestionsBox, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        inputField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s != null ? s.toString() : "";
                if (pillLight != null && getVisibility() == VISIBLE && !q.isEmpty()) {
                    pillLight.pulse();
                }
                refreshActionIcon(q);
                updateSuggestions(q);
            }
        });
        refreshActionIcon("");
    }

    public void applyTheme() {
        Context ctx = getContext();
        VeloGlass.room(this, incognito).meets(VeloTheme.toolbarBg(ctx, incognito));
        VeloTheme.header(topHeader, dividerLine, incognito);
        pillBox.setBackground(VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), 21f, 0, 0));
        applyPillLight(ctx);
        backBtn.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.BACK, 21, VeloTheme.textPrimary(ctx, incognito)));
        inputField.setTextColor(VeloTheme.textPrimary(ctx, incognito));
        inputField.setHintTextColor(VeloTheme.textSecondary(ctx, incognito));
        CharSequence cur = inputField.getText();
        String q = cur != null ? cur.toString() : "";
        refreshActionIcon(q);
        if (getVisibility() == VISIBLE) {
            updateSuggestions(q);
        }
    }

    private VeloActionLight.OrbitBorder pillLight;
    /** Colour of the light: the current page's tint (softened), else the theme accent. */
    private int lightTint = 0;

    /** Photon edge sweep around the input pill (rebuilt with the theme; null when the setting is off). */
    private void applyPillLight(Context ctx) {
        boolean dark = VeloTheme.isDark(ctx, incognito);
        if (!VeloActionLight.enabled(ctx)) {
            pillLight = null;
            pillBox.setForeground(null);
            return;
        }
        int c = VeloMotionSpec.photonTone(lightTint, VeloTheme.accent(ctx, incognito), dark);
        if (pillLight == null) {
            pillLight = new VeloActionLight.OrbitBorder(ctx, 21f, c, dark, dark);
        } else {
            pillLight.setColor(c);
        }
        pillBox.setForeground(pillLight);
    }

    /** Page colour for the light ring (0 = theme accent); set before {@link #show}. */
    public void setLightTint(int tint) {
        lightTint = tint;
    }

    public static boolean shouldShowCurrentPageQuickRow(String activeUrl, String typedQuery) {
        if (activeUrl == null) {
            return false;
        }
        String u = activeUrl.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            return false;
        }
        String q = typedQuery != null ? typedQuery.trim() : "";
        return q.isEmpty() || q.equals(u);
    }

    public void show(String currentUrl) {
        show(currentUrl, "");
    }

    /**
     * In-memory copies of bookmarks / history / searches, loaded on a background thread when the app
     * starts and again after every write or sync, so opening the address bar never touches the disk
     * (or waits for the storage lock while a Drive sync is running).
     */
    private static final class SuggestCache {
        final long generation;
        final List<BrowserStorage.BookmarkItem> bookmarks;
        final List<BrowserStorage.HistoryItem> history;
        final List<BrowserStorage.SearchItem> searches;

        SuggestCache(long generation, List<BrowserStorage.BookmarkItem> b,
                     List<BrowserStorage.HistoryItem> h, List<BrowserStorage.SearchItem> s) {
            this.generation = generation;
            this.bookmarks = b;
            this.history = h;
            this.searches = s;
        }
    }

    private volatile SuggestCache cache;
    private volatile boolean preloadRunning = false;
    private List<BrowserStorage.BookmarkItem> cachedBookmarks;
    private List<BrowserStorage.HistoryItem> cachedHistory;
    private List<BrowserStorage.SearchItem> cachedSearches;
    /** Above this many local items, filtering while typing runs off the UI thread. */
    private static final int BACKGROUND_FILTER_THRESHOLD = 300;

    /** Refreshes the in-memory suggestion data if storage changed since the last load (non-blocking). */
    public void preload() {
        if (storage == null || preloadRunning) {
            return;
        }
        final long gen = BrowserStorage.suggestionGeneration();
        SuggestCache c = cache;
        if (c != null && c.generation == gen) {
            return;
        }
        preloadRunning = true;
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                try {
                    List<BrowserStorage.BookmarkItem> b = storage.loadBookmarks();
                    List<BrowserStorage.HistoryItem> h = incognito ? null : storage.loadHistory();
                    List<BrowserStorage.SearchItem> q = incognito ? null : storage.loadSearches();
                    cache = new SuggestCache(gen, b, h, q);
                } catch (RuntimeException e) {
                    VeloLog.w("Omnibox", "Suggestion preload failed", e);
                } finally {
                    preloadRunning = false;
                }
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        SuggestCache now = cache;
                        if (getVisibility() == VISIBLE && cachedBookmarks == null && now != null) {
                            adoptCache(now);
                            CharSequence cur = inputField.getText();
                            updateSuggestions(cur != null ? cur.toString() : "");
                        }
                        if (BrowserStorage.suggestionGeneration() != gen) {
                            preload();
                        }
                    }
                });
            }
        });
    }

    private void adoptCache(SuggestCache c) {
        cachedBookmarks = c.bookmarks != null ? c.bookmarks : new ArrayList<BrowserStorage.BookmarkItem>();
        cachedHistory = c.history != null ? c.history : new ArrayList<BrowserStorage.HistoryItem>();
        cachedSearches = c.searches != null ? c.searches : new ArrayList<BrowserStorage.SearchItem>();
    }

    private boolean hiding = false;

    public void show(String currentUrl, String currentTitle) {
        SuggestCache c = cache;
        // 1.3.0: a cache from before history was cleared/changed must not show (fills in when reloaded)
        if (c != null && c.generation == BrowserStorage.suggestionGeneration()) {
            adoptCache(c);
        } else {
            // First open before the preload finished: show the page row now, fill local rows when ready.
            cachedBookmarks = null;
            cachedHistory = null;
            cachedSearches = null;
        }
        preload();
        hiding = false;
        boolean wasVisible = getVisibility() == VISIBLE;
        if (!wasVisible) {
            applyTheme();
        } else {
            applyPillLight(getContext());
        }
        if (pillLight != null) {
            pillLight.surge();
        }
        boolean realPage = currentUrl != null
                && (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"));
        this.activePageUrl = realPage ? currentUrl.trim() : "";
        this.activePageTitle = currentTitle != null ? currentTitle.trim() : "";
        // Search-ready Omnibox: empty input ready to type while pinning Current Page Copy/Share/Edit row right below!
        View from = morphSource;
        morphSource = null;
        boolean morph = !wasVisible && from != null && VeloPlayFx.on(getContext());
        dropRows = morph;
        inputField.setText("");
        inputField.requestFocus();
        animateRowsNext = true;
        updateSuggestions("");
        if (morph) {
            // 1.1.7 "Gooey morph": the address capsule itself stretches into the search field
            VeloMotion.show(this, VeloMotion.SMALL_MS, 1f, 0f, null);
            morphFrom(from);
        } else if (!wasVisible) {
            // scrim fades in, the input card drops 8 dp into place (160 ms)
            VeloMotion.show(this, VeloMotion.SMALL_MS, 1f, 0f, null);
            if (VeloMotion.spatial(getContext())) {
                topHeader.setTranslationY(-VeloTheme.dp(getContext(), 8));
                topHeader.animate().translationY(0f).setDuration(VeloMotion.duration(getContext(), VeloMotion.SMALL_MS, false))
                        .setInterpolator(VeloMotion.EMPHASIZED).start();
            }
        }
        inputField.post(new Runnable() {
            @Override
            public void run() {
                InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT);
                }
            }
        });
    }

    private View morphSource;
    private boolean dropRows = false;

    /** (1.1.7) The view the search field grows out of on the next {@link #show} (the address capsule). */
    public void setMorphSource(View source) {
        morphSource = source;
    }

    /**
     * Places the search pill exactly over {@code from}, then lets it stretch to its own place with a soft
     * overshoot (a "gooey" squash), once the overlay has been laid out.
     */
    private void morphFrom(final View from) {
        pillBox.setAlpha(0f); // hidden until it sits over the capsule (first frame)
        getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                getViewTreeObserver().removeOnPreDrawListener(this);
                pillBox.setAlpha(1f);
                if (pillBox.getWidth() == 0 || from.getWidth() == 0 || !from.isAttachedToWindow()) {
                    return true;
                }
                int[] a = new int[2];
                int[] b = new int[2];
                from.getLocationInWindow(a);
                pillBox.getLocationInWindow(b);
                pillBox.setPivotX(0f);
                pillBox.setPivotY(0f);
                pillBox.setScaleX(from.getWidth() / (float) pillBox.getWidth());
                pillBox.setScaleY(from.getHeight() / (float) pillBox.getHeight());
                pillBox.setTranslationX(a[0] - b[0]);
                pillBox.setTranslationY(a[1] - b[1]);
                pillBox.animate().cancel();
                pillBox.animate().setStartDelay(0);
                pillBox.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                        .setDuration(PlayFxSpec.MORPH_MS)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(0.9f))
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                pillBox.setPivotX(pillBox.getWidth() / 2f);
                                pillBox.setPivotY(pillBox.getHeight() / 2f);
                            }
                        }).start();
                return true;
            }
        });
    }

    /** 1.1.7: suggestion rows fall into place one after another with a small bounce. */
    private void dropStagger(ViewGroup box) {
        float d = getResources().getDisplayMetrics().density;
        android.view.animation.Interpolator bounce = new android.view.animation.OvershootInterpolator(1.4f);
        int n = 0;
        for (int i = 0; i < box.getChildCount() && n < 8; i++, n++) {
            View c = box.getChildAt(i);
            c.animate().cancel();
            c.setAlpha(0f);
            c.setTranslationY(-14f * d);
            c.animate().alpha(1f).translationY(0f).setStartDelay(40L + n * 26L).setDuration(260L)
                    .setInterpolator(bounce).start();
            c.animate().setStartDelay(0);
        }
    }

    public void hide() {
        querySeq++;
        cachedBookmarks = null;
        cachedHistory = null;
        cachedSearches = null;
        hideKeyboard();
        animateOut();
        if (listener != null) {
            listener.onDismissOverlay();
        }
    }

    /** Hides with the shared reverse motion (input lifts 8 dp, scrim fades; 70 % of 160 ms). */
    private void animateOut() {
        if (hiding || getVisibility() != VISIBLE) {
            setVisibility(GONE);
            return;
        }
        hiding = true;
        if (VeloMotion.spatial(getContext())) {
            topHeader.animate().translationY(-VeloTheme.dp(getContext(), 8))
                    .setDuration(VeloMotion.duration(getContext(), VeloMotion.SMALL_MS, true))
                    .setInterpolator(VeloMotion.ACCELERATE).start();
        }
        VeloMotion.hide(this, VeloMotion.SMALL_MS, 1f, 0f, new Runnable() {
            @Override
            public void run() {
                hiding = false;
                topHeader.setTranslationY(0f);
            }
        });
    }

    private boolean animateRowsNext = false;

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(inputField.getWindowToken(), 0);
        }
    }

    private void submitCurrent() {
        String text = inputField.getText() != null ? inputField.getText().toString().trim() : "";
        if (text.isEmpty()) {
            return;
        }
        hideKeyboard();
        if (pillLight != null) {
            pillLight.surge();
        }
        animateOut();
        if (listener != null) {
            listener.onSubmitInput(text);
        }
    }

    private void refreshActionIcon(String text) {
        Context ctx = getContext();
        boolean hasText = !TextUtils.isEmpty(text);
        clearOrMicBtn.setImageDrawable(VeloIcons.stroke(ctx,
                hasText ? VeloIcons.CLOSE : VeloIcons.MIC, 19,
                VeloTheme.textSecondary(ctx, incognito)));
        clearOrMicBtn.setContentDescription(hasText ? "Xóa văn bản" : "Tìm bằng giọng nói");
    }

    private void updateSuggestions(final String query) {
        final int seq = ++querySeq;
        final String trimmed = query != null ? query.trim() : "";
        int size = (cachedHistory != null ? cachedHistory.size() : 0)
                + (cachedBookmarks != null ? cachedBookmarks.size() : 0)
                + (cachedSearches != null ? cachedSearches.size() : 0);
        if (size > BACKGROUND_FILTER_THRESHOLD && !trimmed.isEmpty()) {
            // Large history: filter off the UI thread, drop the result if the user kept typing.
            final List<BrowserStorage.BookmarkItem> b = cachedBookmarks;
            final List<BrowserStorage.HistoryItem> h = cachedHistory;
            final List<BrowserStorage.SearchItem> q = cachedSearches;
            final String clip = null;
            VeloExecutors.io(new Runnable() {
                @Override
                public void run() {
                    final List<RowItem> local = matchLocal(trimmed, clip, b, h, q, incognito);
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != querySeq || getVisibility() != VISIBLE) return;
                            renderRows(local, trimmed);
                            fetchRemoteAfterLocal(seq, trimmed, local);
                        }
                    });
                }
            });
            return;
        }
        final List<RowItem> local = collectLocalMatches(trimmed);
        renderRows(local, trimmed);
        fetchRemoteAfterLocal(seq, trimmed, local);
    }

    private void fetchRemoteAfterLocal(final int seq, final String trimmed, final List<RowItem> local) {

        if (incognito || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return;
        }
        final String googleCookie = VeloGoogleSyncManager.getGoogleSuggestCookie(getContext(), incognito);
        if (trimmed.isEmpty() && TextUtils.isEmpty(googleCookie)) {
            return;
        }
        uiHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (seq != querySeq) return;
                VeloExecutors.net(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != querySeq) return; // typed on while waiting in the queue
                        final List<String> remote = fetchRemoteSuggest(trimmed, googleCookie);
                        if (remote.isEmpty()) return;
                        uiHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (seq != querySeq || getVisibility() != VISIBLE) return;
                                List<RowItem> merged = new ArrayList<RowItem>(local);
                                String icon = trimmed.isEmpty() ? VeloIcons.CLOCK : VeloIcons.SEARCH;
                                for (String s : remote) {
                                    if (merged.size() >= 11) break;
                                    boolean dup = false;
                                    for (RowItem ex : merged) {
                                        if (s.equalsIgnoreCase(ex.title)) {
                                            dup = true;
                                            break;
                                        }
                                    }
                                    if (!dup) {
                                        merged.add(new RowItem(icon, s, null, s));
                                    }
                                }
                                renderRows(merged, trimmed);
                            }
                        });
                    }
                });
            }
        }, trimmed.isEmpty() ? 40L : 140L);
    }

    private List<RowItem> collectLocalMatches(String q) {
        String clip = q.isEmpty() ? readClipboardText() : null;
        if (cachedBookmarks == null) {
            // preload still running: never block the UI thread on the storage lock
            return matchLocal(q, clip, new ArrayList<BrowserStorage.BookmarkItem>(), null, null, incognito);
        }
        return matchLocal(q, clip, cachedBookmarks, cachedHistory, cachedSearches, incognito);
    }

    private static List<RowItem> matchLocal(String q, String clip, List<BrowserStorage.BookmarkItem> bms,
                                            List<BrowserStorage.HistoryItem> hist,
                                            List<BrowserStorage.SearchItem> qs, boolean incognito) {
        List<RowItem> out = new ArrayList<RowItem>();
        if (!TextUtils.isEmpty(clip) && q.isEmpty()) {
            String preview = clip.length() > 48 ? (clip.substring(0, 47) + "...") : clip;
            out.add(new RowItem(VeloIcons.COPY, "Dán và truy cập", preview, clip));
        }
        String lower = q.toLowerCase(Locale.ROOT);
        if (!incognito && qs != null) {
            // Recent searches typed in Velo (also restored from a backup on another phone).
            int added = 0;
            for (BrowserStorage.SearchItem it : qs) {
                if (added >= (lower.isEmpty() ? 4 : 3)) break;
                String ql = it.query.toLowerCase(Locale.ROOT);
                if (lower.isEmpty() || (ql.startsWith(lower) && !ql.equals(lower))) {
                    out.add(new RowItem(VeloIcons.CLOCK, it.query, null, it.query));
                    added++;
                }
            }
        }
        if (bms != null) {
            for (BrowserStorage.BookmarkItem b : bms) {
                if (out.size() >= 8) break;
                if (lower.isEmpty() || b.title.toLowerCase(Locale.ROOT).contains(lower)
                        || b.url.toLowerCase(Locale.ROOT).contains(lower)) {
                    out.add(new RowItem(VeloIcons.STAR, b.title, b.url, b.url));
                }
            }
        }
        if (!incognito && hist != null) {
            for (BrowserStorage.HistoryItem h : hist) {
                if (out.size() >= 8) break;
                if (lower.isEmpty() || h.title.toLowerCase(Locale.ROOT).contains(lower)
                        || h.url.toLowerCase(Locale.ROOT).contains(lower)) {
                    out.add(new RowItem(VeloIcons.CLOCK, h.title, h.url, h.url));
                }
            }
        }
        return out;
    }

    private String readClipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData cd = cm.getPrimaryClip();
                if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
                    String s = cd.getItemAt(0).getText().toString().trim();
                    if (!s.isEmpty() && s.length() < 1024) {
                        return s;
                    }
                }
            }
        } catch (RuntimeException e) {
            VeloLog.w("Omnibox", "Clipboard read skipped", e);
        }
        return null;
    }

    public static List<String> parseSuggestJsonArray(String rawJson) {
        List<String> out = new ArrayList<String>();
        if (rawJson == null || rawJson.length() < 4) {
            return out;
        }
        // Locate second top-level array element: ["query", ["s1","s2",...], ...]
        int firstBracket = rawJson.indexOf('[');
        if (firstBracket < 0) return out;
        int i = firstBracket + 1;
        int len = rawJson.length();
        // Skip first element ("query")
        while (i < len && rawJson.charAt(i) != '[') {
            if (rawJson.charAt(i) == '"') {
                i++;
                while (i < len) {
                    char c = rawJson.charAt(i++);
                    if (c == '\\') i++;
                    else if (c == '"') break;
                }
            } else {
                i++;
            }
        }
        if (i >= len || rawJson.charAt(i) != '[') return out;
        i++;
        while (i < len && out.size() < 6) {
            char c = rawJson.charAt(i);
            if (c == ']') break;
            if (c == '"') {
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < len) {
                    char ch = rawJson.charAt(i++);
                    if (ch == '"') break;
                    if (ch == '\\' && i < len) {
                        char esc = rawJson.charAt(i++);
                        if (esc == 'u' && i + 4 <= len) {
                            try {
                                sb.append((char) Integer.parseInt(rawJson.substring(i, i + 4), 16));
                                i += 4;
                            } catch (NumberFormatException e) {
                                sb.append(esc);
                            }
                        } else {
                            sb.append(esc);
                        }
                    } else {
                        sb.append(ch);
                    }
                }
                String item = sb.toString().trim();
                if (!item.isEmpty()) {
                    out.add(item);
                }
            } else {
                i++;
            }
        }
        return out;
    }

    private static List<String> fetchRemoteSuggest(String q, String googleCookie) {
        HttpURLConnection conn = null;
        try {
            boolean hasAuth = !TextUtils.isEmpty(googleCookie);
            String base = hasAuth
                    ? "https://www.google.com/complete/search?client=chrome&hl=vi&ie=UTF-8&oe=UTF-8&q="
                    : "https://suggestqueries.google.com/complete/search?client=firefox&hl=vi&ie=UTF-8&oe=UTF-8&q=";
            String u = base + URLEncoder.encode(q, "UTF-8");
            conn = (HttpURLConnection) new URL(u).openConnection();
            conn.setConnectTimeout(2200);
            conn.setReadTimeout(2500);
            if (hasAuth) {
                conn.setRequestProperty("Cookie", googleCookie);
            }
            if (conn.getResponseCode() == 200) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line);
                    }
                }
                return parseSuggestJsonArray(sb.toString());
            }
        } catch (IOException | RuntimeException e) {
            VeloLog.w("Omnibox", "Remote suggest unavailable", e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return new ArrayList<String>();
    }

    private void renderRows(List<RowItem> rows, String typed) {
        Context ctx = getContext();
        boolean dark = VeloTheme.isDark(ctx, incognito);
        suggestionsBox.removeAllViews();

        if (shouldShowCurrentPageQuickRow(activePageUrl, typed)) {
            suggestionsBox.addView(buildCurrentPageQuickRow(ctx, dark));
            VeloTheme.hairline(suggestionsBox, incognito);
        }

        if (!typed.isEmpty() && !typed.equals(activePageUrl)) {
            suggestionsBox.addView(buildSuggestionRow(ctx, dark,
                    new RowItem(VeloIcons.SEARCH, typed, "Tìm kiếm hoặc mở trang", typed)));
        }
        for (RowItem r : rows) {
            if (!activePageUrl.isEmpty() && activePageUrl.equals(r.target)) {
                continue;
            }
            suggestionsBox.addView(buildSuggestionRow(ctx, dark, r));
        }
        if (animateRowsNext) {
            animateRowsNext = false;
            if (dropRows) {
                dropRows = false;
                dropStagger(suggestionsBox);
            } else {
                VeloMotion.staggerChildren(suggestionsBox, 0);
            }
        }
    }

    private View buildCurrentPageQuickRow(final Context ctx, boolean dark) {
        LinearLayout row = new LinearLayout(ctx);
        row.setTag("omnibox_current_page_row");
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 58));
        row.setPadding(VeloTheme.dp(ctx, 16), VeloTheme.dp(ctx, 8),
                VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 8));
        row.setBackground(VeloGlass.on(ctx)
                ? VeloTheme.panel(ctx, VeloTheme.accentSoft(ctx, incognito), 20f, 0, 0)
                : VeloTheme.rounded(ctx, VeloTheme.surface(ctx, incognito), 0f, 0, 0));
        row.setLayoutParams(rowLp(ctx));

        ImageView globe = new ImageView(ctx);
        globe.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.GLOBE, 20, VeloTheme.accent(ctx, incognito)));
        row.addView(globe, new LayoutParams(VeloTheme.dp(ctx, 22), VeloTheme.dp(ctx, 22)));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(VERTICAL);
        col.setPadding(VeloTheme.dp(ctx, 12), 0, VeloTheme.dp(ctx, 6), 0);
        String dispTitle = !TextUtils.isEmpty(activePageTitle)
                ? activePageTitle
                : UrlClassifier.formatDisplayHost(activePageUrl);
        TextView t1 = VeloTheme.text(ctx, dispTitle, 14.5f, VeloTheme.textPrimary(ctx, incognito), true);
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t1);

        TextView t2 = VeloTheme.text(ctx, activePageUrl, 12f, VeloTheme.accent(ctx, incognito), false);
        t2.setSingleLine(true);
        t2.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(t2);
        col.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                inputField.setText(activePageUrl);
                inputField.setSelection(activePageUrl.length());
            }
        });
        row.addView(col, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 1. Copy Link Button (1-tap copy from the address bar)
        ImageView copyBtn = makePageActionIcon(ctx, dark, VeloIcons.COPY, "Sao chép liên kết");
        copyBtn.setTag("omnibox_copy_link_btn");
        copyBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("URL", activePageUrl));
                    Toast.makeText(ctx, "Đã sao chép liên kết", Toast.LENGTH_SHORT).show();
                }
                hide();
            }
        });
        row.addView(copyBtn, new LayoutParams(VeloTheme.dp(ctx, 42), VeloTheme.dp(ctx, 42)));

        // 2. Share Link Button
        ImageView shareBtn = makePageActionIcon(ctx, dark, VeloIcons.SHARE, "Chia sẻ liên kết");
        shareBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                String urlToShare = activePageUrl;
                hide();
                try {
                    Intent s = new Intent(Intent.ACTION_SEND);
                    s.setType("text/plain");
                    s.putExtra(Intent.EXTRA_TEXT, urlToShare);
                    ctx.startActivity(Intent.createChooser(s, "Chia sẻ liên kết"));
                } catch (ActivityNotFoundException e) {
                    VeloLog.w("Omnibox", "Share target unavailable", e);
                }
            }
        });
        row.addView(shareBtn, new LayoutParams(VeloTheme.dp(ctx, 42), VeloTheme.dp(ctx, 42)));

        // 3. Edit URL Button (Pencil icon)
        ImageView editBtn = makePageActionIcon(ctx, dark, VeloIcons.EDIT, "Sửa địa chỉ");
        editBtn.setTag("omnibox_edit_url_btn");
        editBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                inputField.setText(activePageUrl);
                inputField.setSelection(activePageUrl.length());
            }
        });
        row.addView(editBtn, new LayoutParams(VeloTheme.dp(ctx, 42), VeloTheme.dp(ctx, 42)));
        return row;
    }

    /** Liquid look: every row is its own piece of glass. */
    private static LayoutParams rowLp(Context ctx) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = VeloTheme.dp(ctx, VeloGlass.pick(ctx, 7f, 0f));
        return lp;
    }

    private ImageView makePageActionIcon(Context ctx, boolean dark, String iconPath, String desc) {
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(VeloIcons.stroke(ctx, iconPath, 19, VeloTheme.textPrimary(ctx, incognito)));
        int p = VeloTheme.dp(ctx, 11);
        iv.setPadding(p, p, p, p);
        iv.setContentDescription(desc);
        iv.setBackground(VeloTheme.ripple(ctx, VeloTheme.lit(ctx, VeloTheme.omniboxBg(ctx, incognito)), 21f, dark));
        return iv;
    }

    private View buildSuggestionRow(Context ctx, boolean dark, final RowItem item) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 50));
        row.setPadding(VeloTheme.dp(ctx, 16), VeloTheme.dp(ctx, 8),
                VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 8));
        row.setBackground(VeloTheme.ripple(ctx, VeloGlass.pick(ctx, VeloTheme.surface(ctx, incognito), VeloTheme.bg(ctx, incognito)),
                VeloGlass.pick(ctx, 18f, 0f), dark));
        row.setLayoutParams(rowLp(ctx));

        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, item.icon, 19, VeloTheme.textSecondary(ctx, incognito)));
        row.addView(ic, new LayoutParams(VeloTheme.dp(ctx, 22), VeloTheme.dp(ctx, 22)));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(VERTICAL);
        col.setPadding(VeloTheme.dp(ctx, 14), 0, VeloTheme.dp(ctx, 8), 0);
        TextView t1 = VeloTheme.text(ctx, item.title, 14.5f, VeloTheme.textPrimary(ctx, incognito), false);
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t1);
        if (!TextUtils.isEmpty(item.subtitle)) {
            TextView t2 = VeloTheme.text(ctx, item.subtitle, 12f, VeloTheme.textSecondary(ctx, incognito), false);
            t2.setSingleLine(true);
            t2.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t2);
        }
        row.addView(col, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                animateOut();
                if (listener != null) {
                    listener.onSubmitInput(item.target);
                }
            }
        });
        return row;
    }

    private static final class RowItem {
        final String icon;
        final String title;
        final String subtitle;
        final String target;

        RowItem(String icon, String title, String subtitle, String target) {
            this.icon = icon;
            this.title = title;
            this.subtitle = subtitle;
            this.target = target;
        }
    }
}

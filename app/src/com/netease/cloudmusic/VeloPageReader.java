package com.netease.cloudmusic;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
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
        /** URL of the page shown now in the tab being read, or null when another tab is in front. */
        String currentUrlOf(Object tabKey);
    }

    static final float[] RATES = {1f, 1.25f, 1.5f, 0.8f};

    private final Activity act;
    private final FrameLayout parent;
    private final Host host;
    private VeloSpeech speech;
    private LinearLayout bar;
    private ImageView playBtn;
    private TextView sub;
    private TextView voiceChip;
    private TextView speedChip;

    private List<String> items = new ArrayList<String>();
    private String lang = "";
    private Object tabKey;
    private String pageKey = "";
    private boolean neuralAllowed;
    private int current;
    private int rateIdx;
    private boolean active;

    VeloPageReader(Activity act, FrameLayout parent, Host host) {
        this.act = act;
        this.parent = parent;
        this.host = host;
    }

    boolean isActive() {
        return active;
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
        pageKey = pageKey(url);
        neuralAllowed = !incognito && !sensitive;
        current = 0;
        active = true;
        showBar(incognito);
        speakFrom(0);
    }

    private void speakFrom(int idx) {
        current = Math.max(0, Math.min(idx, items.size() - 1));
        int voice = VeloConfig.getSpeechVoice(act);
        boolean neural = neuralAllowed && voice != VeloConfig.SPEECH_VOICE_SYSTEM;
        updateBar();
        act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        speech().speak(items, current, lang, voice == VeloConfig.SPEECH_VOICE_MALE, RATES[rateIdx],
                neural, neuralAllowed);
        setPlayIcon(true);
    }

    /** Called when tabs switch or a page starts loading: stops when the page being read is gone. */
    void checkStillOnPage() {
        if (!active) {
            return;
        }
        String now = host.currentUrlOf(tabKey);
        if (now == null || !pageKey.equals(pageKey(now))) {
            stop();
        }
    }

    void stop() {
        if (speech != null) {
            speech.stop();
        }
        active = false;
        act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (bar != null) {
            parent.removeView(bar);
            bar = null;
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
        col.addView(VeloTheme.text(act, "Đọc to trang", 14f, ink, true));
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
        lp.bottomMargin = dp(84);
        parent.addView(bar, lp);
        bar.setAlpha(0f);
        bar.setTranslationY(dp(16));
        bar.animate().alpha(1f).translationY(0f).setDuration(180L).start();
    }

    private TextView chip(int accent, boolean dark) {
        TextView c = VeloTheme.text(act, "", 12.5f, accent, true);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(10), dp(6), dp(10), dp(6));
        c.setBackground(VeloTheme.rounded(act, VeloTheme.accentSoft(act, false), 99f, 0, 0));
        return c;
    }

    private void togglePause() {
        if (speech == null) {
            return;
        }
        if (speech.isPaused()) {
            speech.resume();
            act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setPlayIcon(true);
        } else {
            speech.pause();
            act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setPlayIcon(false);
        }
    }

    private void setPlayIcon(boolean playing) {
        if (playBtn != null) {
            playBtn.setImageDrawable(VeloIcons.stroke(act, playing ? VeloIcons.PAUSE : VeloIcons.PLAY, 20,
                    0xFFFFFFFF));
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
            who = voice == VeloConfig.SPEECH_VOICE_MALE ? "nam Bắc Gemini" : "nữ Bắc Gemini";
        } else if (neural && VeloGeminiTts.available(act) && (speech == null || !speech.isUsingGoogleFree())) {
            who = voice == VeloConfig.SPEECH_VOICE_MALE ? "nam Bắc Gemini" : "nữ Bắc Gemini";
        } else {
            who = "Google TTS miễn phí";
        }
        sub.setText("Đoạn " + (current + 1) + "/" + items.size() + " • " + who);
        speedChip.setText(rateLabel(RATES[rateIdx]));
        voiceChip.setText(!neural ? "Google" : voice == VeloConfig.SPEECH_VOICE_MALE ? "Nam Bắc" : "Nữ Bắc");
    }

    private int dp(float v) {
        return VeloTheme.dp(act, v);
    }
}

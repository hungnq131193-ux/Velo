package com.netease.cloudmusic;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reader view screen: article text in a calm layout (warm paper / OLED black / light, adjustable size)
 * with read-aloud through the system text-to-speech engine. Highlights and follows the paragraph being
 * read; tapping a paragraph while reading jumps there.
 */
public class VeloReaderActivity extends Activity {

    private static final String TAG = "VeloReader";
    private static final int MAX_IMAGES = 30;
    private static final float[] SPEECH_RATES = {1f, 1.25f, 1.5f, 0.8f};
    private static final String[] SPEECH_RATE_LABELS = {"1×", "1.25×", "1.5×", "0.8×"};

    // theme: bg, text, secondary, highlight
    private static final int[][] THEMES = {
            {0xFFF4ECD8, 0xFF3B2F1E, 0xFF7A6A55, 0x40D9B45A},
            {0xFF000000, 0xFFD6D6D6, 0xFF8A8A8A, 0x404A8CFF},
            {0xFFFFFFFF, 0xFF1F1F1F, 0xFF6B6B6B, 0x261A73E8},
    };
    private static final String[] THEME_LABELS = {"Giấy ấm", "Đen OLED", "Sáng"};

    private VeloReader.Article article;
    private LinearLayout root;
    private LinearLayout appBar;
    private ScrollView scroll;
    private LinearLayout content;
    private TextView titleView;
    private TextView metaView;
    private ImageView playBtn;
    private TextView rateBtn;
    private final List<TextView> textViews = new ArrayList<TextView>();
    /** Index into article.blocks for each entry of textViews (-1 = title, -2 = lead). */
    private final List<Integer> textBlockIndex = new ArrayList<Integer>();
    private final List<ImageView> imageViews = new ArrayList<ImageView>();
    private final List<String> imageUrls = new ArrayList<String>();

    private int theme;
    private int textSp;
    private int rateIdx = 0;

    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean ttsInitStarted = false;
    private boolean speaking = false;
    private int speakPos = 0; // index into textViews
    private int highlighted = -1;
    private volatile boolean destroyed = false;
    private long speakSession = 0;

    protected boolean isIncognitoReader() {
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        VeloMotion.onScreenCreated(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        article = VeloReader.takePending();
        if (article == null) {
            finish();
            return;
        }
        if (isIncognitoReader()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        theme = VeloConfig.getReaderTheme(this);
        textSp = VeloConfig.getReaderTextSize(this);
        buildUi();
        applyTheme();
        WindowInsetsApplier.applyHeaderAndBodyInsets(root, appBar, scroll);
        loadImagesAsync();
    }

    private int dp(float v) {
        return VeloTheme.dp(this, v);
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        appBar = new LinearLayout(this);
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(dp(4), dp(6), dp(6), dp(6));
        appBar.setMinimumHeight(dp(56));
        appBar.addView(barIcon(VeloIcons.BACK, "Quay lại", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        }));
        TextView barTitle = new TextView(this);
        barTitle.setText(TextUtils.isEmpty(article.site) ? "Chế độ đọc" : article.site);
        barTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        barTitle.setSingleLine(true);
        barTitle.setEllipsize(TextUtils.TruncateAt.END);
        barTitle.setTypeface(VeloTheme.medium());
        barTitle.setPadding(dp(4), 0, dp(4), 0);
        barTitle.setTag("bar_title");
        appBar.addView(barTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        appBar.addView(barText("A−", "Chữ nhỏ hơn", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                changeSize(-1);
            }
        }));
        appBar.addView(barText("A+", "Chữ lớn hơn", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                changeSize(1);
            }
        }));
        appBar.addView(barIcon(VeloIcons.MOON, "Đổi nền đọc", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                theme = (theme + 1) % THEMES.length;
                VeloConfig.setReaderTheme(VeloReaderActivity.this, theme);
                applyTheme();
                Toast.makeText(VeloReaderActivity.this, "Nền: " + THEME_LABELS[theme], Toast.LENGTH_SHORT).show();
            }
        }));
        rateBtn = barText(SPEECH_RATE_LABELS[0], "Tốc độ đọc", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rateIdx = (rateIdx + 1) % SPEECH_RATES.length;
                rateBtn.setText(SPEECH_RATE_LABELS[rateIdx]);
                if (tts != null) {
                    tts.setSpeechRate(SPEECH_RATES[rateIdx]);
                }
                if (speaking) {
                    speakFrom(speakPos);
                }
            }
        });
        appBar.addView(rateBtn);
        playBtn = barIcon(VeloIcons.PLAY, "Đọc thành tiếng", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (speaking) {
                    stopSpeaking();
                } else {
                    speakFrom(Math.max(0, Math.min(speakPos, textViews.size() - 1)));
                }
            }
        });
        appBar.addView(playBtn);
        root.addView(appBar);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(12), dp(20), dp(48));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        titleView = addText(article.title, -1);
        titleView.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
        StringBuilder meta = new StringBuilder();
        if (!TextUtils.isEmpty(article.site)) {
            meta.append(article.site);
        }
        if (!TextUtils.isEmpty(article.author)) {
            meta.append(meta.length() > 0 ? " · " : "").append(article.author);
        }
        metaView = new TextView(this);
        metaView.setText(meta.toString());
        metaView.setPadding(0, dp(6), 0, dp(14));
        metaView.setVisibility(meta.length() > 0 ? View.VISIBLE : View.GONE);
        content.addView(metaView);
        if (!TextUtils.isEmpty(article.lead)) {
            TextView lead = addText(article.lead, -2);
            lead.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
        }
        for (int i = 0; i < article.blocks.size(); i++) {
            VeloReader.Block b = article.blocks.get(i);
            if (b.type == 'i') {
                if (imageUrls.size() < MAX_IMAGES) {
                    ImageView iv = new ImageView(this);
                    iv.setAdjustViewBounds(true);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setVisibility(View.GONE);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = dp(8);
                    lp.bottomMargin = dp(8);
                    content.addView(iv, lp);
                    imageViews.add(iv);
                    imageUrls.add(b.text);
                }
                continue;
            }
            TextView tv = addText(b.type == 'l' ? "•  " + b.text : b.text, i);
            if (b.type == 'h') {
                tv.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            } else if (b.type == 'q') {
                tv.setTypeface(Typeface.create(Typeface.SERIF, Typeface.ITALIC));
                tv.setPadding(dp(14), dp(6), 0, dp(6));
            } else if (b.type == 'c') {
                tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC));
            }
        }
        TextView source = new TextView(this);
        source.setText("Nguồn: " + article.url);
        source.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        source.setPadding(0, dp(24), 0, 0);
        source.setTag("secondary");
        content.addView(source);
        setContentView(root);
    }

    private TextView addText(String text, int blockIndex) {
        final TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTypeface(Typeface.SERIF);
        tv.setTextIsSelectable(false);
        tv.setLineSpacing(0f, 1.42f);
        tv.setPadding(0, dp(4), 0, dp(10));
        final int pos = textViews.size();
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (speaking) {
                    speakFrom(pos);
                }
            }
        });
        content.addView(tv);
        textViews.add(tv);
        textBlockIndex.add(blockIndex);
        return tv;
    }

    private ImageView barIcon(String path, String desc, View.OnClickListener l) {
        ImageView b = new ImageView(this);
        b.setTag(path);
        int p = dp(10);
        b.setPadding(p, p, p, p);
        b.setContentDescription(desc);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return b;
    }

    private TextView barText(String label, String desc, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        b.setTypeface(VeloTheme.medium());
        b.setContentDescription(desc);
        b.setMinWidth(dp(40));
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        b.setPadding(dp(6), 0, dp(6), 0);
        return b;
    }

    private void changeSize(int delta) {
        int next = Math.max(15, Math.min(26, textSp + delta));
        if (next == textSp) {
            return;
        }
        textSp = next;
        VeloConfig.setReaderTextSize(this, textSp);
        applyTheme();
    }

    private void applyTheme() {
        int[] t = THEMES[theme];
        int bg = t[0];
        boolean dark = theme == 1;
        root.setBackgroundColor(bg);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        VeloTheme.applySystemBars(w, bg, bg, dark);
        for (int i = 0; i < appBar.getChildCount(); i++) {
            View c = appBar.getChildAt(i);
            c.setBackground(VeloTheme.ripple(this, Color.TRANSPARENT, 22f, dark));
            if (c instanceof TextView) {
                ((TextView) c).setTextColor(t[1]);
            } else if (c instanceof ImageView && c.getTag() instanceof String) {
                ((ImageView) c).setImageDrawable(VeloIcons.stroke(this, (String) c.getTag(), 21, t[1]));
            }
        }
        updatePlayIcon();
        for (int i = 0; i < textViews.size(); i++) {
            TextView tv = textViews.get(i);
            int bi = textBlockIndex.get(i);
            float size = textSp;
            int color = t[1];
            if (bi == -1) {
                size = textSp + 7;
            } else if (bi == -2) {
                size = textSp;
            } else {
                char type = article.blocks.get(bi).type;
                if (type == 'h') {
                    size = textSp + 2;
                } else if (type == 'c') {
                    size = textSp - 3;
                    color = t[2];
                }
            }
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
            tv.setTextColor(color);
        }
        metaView.setTextColor(t[2]);
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        for (int i = 0; i < content.getChildCount(); i++) {
            View c = content.getChildAt(i);
            if ("secondary".equals(c.getTag()) && c instanceof TextView) {
                ((TextView) c).setTextColor(t[2]);
            }
        }
        setHighlight(highlighted);
    }

    private void updatePlayIcon() {
        if (playBtn == null) {
            return;
        }
        String path = speaking ? VeloIcons.PAUSE : VeloIcons.PLAY;
        playBtn.setTag(path);
        playBtn.setContentDescription(speaking ? "Dừng đọc" : "Đọc thành tiếng");
        playBtn.setImageDrawable(VeloIcons.stroke(this, path, 21, THEMES[theme][1]));
    }

    private void setHighlight(int pos) {
        if (highlighted >= 0 && highlighted < textViews.size()) {
            textViews.get(highlighted).setBackgroundColor(Color.TRANSPARENT);
        }
        highlighted = pos;
        if (pos >= 0 && pos < textViews.size()) {
            TextView tv = textViews.get(pos);
            tv.setBackground(VeloTheme.rounded(this, THEMES[theme][3], 8f, 0, 0));
            int top = tv.getTop() - dp(80);
            int visTop = scroll.getScrollY();
            int visBottom = visTop + scroll.getHeight();
            if (tv.getTop() < visTop || tv.getBottom() > visBottom - dp(40)) {
                scroll.smoothScrollTo(0, Math.max(0, top));
            }
        }
    }

    // ---------------------------------------------------------------- text to speech

    private void ensureTts(final Runnable then) {
        if (ttsReady && tts != null) {
            then.run();
            return;
        }
        if (ttsInitStarted) {
            return;
        }
        ttsInitStarted = true;
        Toast.makeText(this, "Đang chuẩn bị giọng đọc…", Toast.LENGTH_SHORT).show();
        tts = new TextToSpeech(getApplicationContext(), new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(final int status) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed) {
                            return;
                        }
                        if (status != TextToSpeech.SUCCESS || tts == null) {
                            ttsInitStarted = false;
                            if (tts != null) {
                                tts.shutdown();
                                tts = null;
                            }
                            Toast.makeText(VeloReaderActivity.this,
                                    "Máy chưa có công cụ đọc văn bản (Text-to-speech)", Toast.LENGTH_LONG).show();
                            return;
                        }
                        configureTts();
                        ttsReady = true;
                        then.run();
                    }
                });
            }
        });
    }

    private void configureTts() {
        Locale want = article.lang != null && article.lang.toLowerCase(Locale.ROOT).startsWith("en")
                ? Locale.US : new Locale("vi", "VN");
        int r;
        try {
            r = tts.setLanguage(want);
        } catch (RuntimeException e) {
            r = TextToSpeech.LANG_NOT_SUPPORTED;
        }
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            Toast.makeText(this, "Chưa có giọng " + ("vi".equals(want.getLanguage()) ? "tiếng Việt" : "tiếng Anh")
                    + " — dùng giọng mặc định của máy", Toast.LENGTH_LONG).show();
        }
        tts.setSpeechRate(SPEECH_RATES[rateIdx]);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(final String id) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        int pos = posOf(id);
                        if (pos >= 0 && speaking) {
                            speakPos = pos;
                            setHighlight(pos);
                        }
                    }
                });
            }

            @Override
            public void onDone(final String id) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (id != null && id.endsWith(":end") && id.startsWith(speakSession + ":")) {
                            speaking = false;
                            speakPos = 0;
                            setHighlight(-1);
                            updatePlayIcon();
                            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        }
                    }
                });
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onError(String id) {
                onDone(id);
            }
        });
    }

    /** Utterance ids are "session:pos:chunk" ("session:pos:end" for the last one). */
    private int posOf(String id) {
        if (id == null || !id.startsWith(speakSession + ":")) {
            return -1;
        }
        String[] p = id.split(":");
        if (p.length < 2) {
            return -1;
        }
        try {
            return Integer.parseInt(p[1]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void speakFrom(final int pos) {
        ensureTts(new Runnable() {
            @Override
            public void run() {
                startQueue(pos);
            }
        });
    }

    private void startQueue(int pos) {
        if (tts == null || textViews.isEmpty()) {
            return;
        }
        tts.stop();
        speakSession++;
        speaking = true;
        speakPos = pos;
        updatePlayIcon();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean first = true;
        int maxLen = 3500;
        try {
            maxLen = Math.min(3500, TextToSpeech.getMaxSpeechInputLength() - 100);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "max speech length unavailable", e);
        }
        for (int i = pos; i < textViews.size(); i++) {
            List<String> chunks = VeloReader.speechChunks(textViews.get(i).getText().toString(), maxLen);
            for (int k = 0; k < chunks.size(); k++) {
                boolean last = i == textViews.size() - 1 && k == chunks.size() - 1;
                String id = speakSession + ":" + i + ":" + (last ? "end" : String.valueOf(k));
                tts.speak(chunks.get(k), first ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null, id);
                first = false;
            }
        }
        if (first) {
            // nothing to read
            speaking = false;
            updatePlayIcon();
        }
    }

    private void stopSpeaking() {
        speaking = false;
        speakSession++;
        if (tts != null) {
            tts.stop();
        }
        updatePlayIcon();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // ---------------------------------------------------------------- images

    private void loadImagesAsync() {
        if (imageUrls.isEmpty()) {
            return;
        }
        final List<String> urls = new ArrayList<String>(imageUrls);
        final String referer = article.url;
        final String ua = article.userAgent;
        final int targetW = Math.max(480, getResources().getDisplayMetrics().widthPixels);
        new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < urls.size() && !destroyed; i++) {
                    final Bitmap bmp = fetch(urls.get(i), referer, ua, targetW);
                    if (bmp == null) {
                        continue;
                    }
                    final int idx = i;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed && idx < imageViews.size()) {
                                imageViews.get(idx).setImageBitmap(bmp);
                                imageViews.get(idx).setVisibility(View.VISIBLE);
                            }
                        }
                    });
                }
            }
        }, "velo-reader-img").start();
    }

    private static Bitmap fetch(String url, String referer, String ua, int targetW) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setInstanceFollowRedirects(true);
            if (!TextUtils.isEmpty(ua)) {
                c.setRequestProperty("User-Agent", ua);
            }
            if (!TextUtils.isEmpty(referer)) {
                c.setRequestProperty("Referer", referer);
            }
            c.setRequestProperty("Accept", "image/webp,image/*;q=0.9,*/*;q=0.5");
            if (c.getResponseCode() != 200) {
                return null;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 8 * 1024 * 1024) {
                    return null;
                }
            }
            byte[] data = bos.toByteArray();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth < 120 || o.outHeight < 60) {
                return null;
            }
            int sample = 1;
            while (o.outWidth / (sample * 2) >= targetW) {
                sample *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Exception e) {
            VeloLog.w(TAG, "image failed", e);
            return null;
        } catch (OutOfMemoryError e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "speech engine already gone", e);
            }
            tts = null;
        }
        super.onDestroy();
    }

    @Override
    public void finish() {
        super.finish();
        VeloMotion.onScreenFinished(this);
    }
}

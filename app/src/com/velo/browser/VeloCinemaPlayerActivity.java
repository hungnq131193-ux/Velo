package com.velo.browser;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Rational;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Dedicated immersive video player with gesture brightness/volume/seek, Fit/Fill/Stretch scaling,
 * and 100% pure video-only Picture-in-Picture with OS RemoteAction controls.
 */
public class VeloCinemaPlayerActivity extends Activity {

    private static final String TAG = "VeloCinemaPlayer";

    public static final String EXTRA_URL = "video_url";
    public static final String EXTRA_REFERER = "video_referer";
    public static final String EXTRA_USER_AGENT = "video_ua";
    public static final String EXTRA_TITLE = "video_title";
    public static final String EXTRA_POSITION_MS = "video_pos_ms";
    public static final String EXTRA_INCOGNITO = "video_incognito";

    private static final int ACCENT = VeloTheme.DARK_ACCENT;
    private static final float[] SPEEDS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};

    private FrameLayout rootLayout;
    private VideoView videoView;
    private MediaPlayer activePlayer;
    private ProgressBar loadingSpinner;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout centerHudBox;
    private ImageView centerHudIcon;
    private TextView centerHudText;
    private LinearLayout unlockChip;
    private ImageView playPauseIcon;
    private TextView timeLabel;
    private TextView speedText;
    private TextView aspectText;
    private TextView rotateText;
    private SeekBar seekBar;

    private AudioManager audioManager;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private String videoUrl;
    private String refererUrl;
    private String userAgent;
    private String videoTitle;
    private boolean incognitoSession = false;

    private boolean controlsVisible = true;
    private boolean touchLocked = false;
    private boolean userSeeking = false;
    private boolean longPressFast = false;
    private boolean userOverrodeOrientation = false;
    private int currentRequestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
    private int aspectMode = VideoFitMath.MODE_FIT;
    private int knownVideoW = 0;
    private int knownVideoH = 0;
    private float currentSpeed = 1.0f;
    private int startPosMs = 0;

    private int gestureMode = 0;
    private float downX;
    private float downY;
    private float startBrightness;
    private int startVolume;
    private int startSeekMs;
    private int pendingSeekMs = -1;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || videoView == null) {
                return;
            }
            String a = intent.getAction();
            if (VeloVideoBridge.ACTION_PIP_PLAY_PAUSE.equals(a)) {
                togglePlayPause();
            } else if (VeloVideoBridge.ACTION_PIP_REWIND.equals(a)) {
                seekRelative(-10_000, false);
            } else if (VeloVideoBridge.ACTION_PIP_FORWARD.equals(a)) {
                seekRelative(10_000, true);
            }
        }
    };

    private final Runnable progressTicker = new Runnable() {
        @Override
        public void run() {
            if (!controlsVisible || touchLocked || isInPipCompat() || videoView == null || !videoView.isPlaying()) {
                return;
            }
            updateProgressUi();
            uiHandler.postDelayed(this, 1000L);
        }
    };

    private void syncProgressTicker() {
        uiHandler.removeCallbacks(progressTicker);
        if (controlsVisible && !touchLocked && !isInPipCompat() && videoView != null && videoView.isPlaying()) {
            updateProgressUi();
            uiHandler.postDelayed(progressTicker, 1000L);
        }
    }

    private final Runnable autoHideControls = new Runnable() {
        @Override
        public void run() {
            if (videoView != null && videoView.isPlaying() && !userSeeking) {
                setControlsVisible(false);
            }
        }
    };

    /** Set when the player gave up on a stream; the browser resumes the page's own video from here. */
    public static volatile int pendingPageResumeMs = -1;

    public static void launch(Context ctx, String url, String referer, String ua, String title, int posMs) {
        launch(ctx, url, referer, ua, title, posMs, false);
    }

    public static void launch(Context ctx, String url, String referer, String ua,
                              String title, int posMs, boolean incognito) {
        if (ctx == null || TextUtils.isEmpty(url)) {
            return;
        }
        Intent i = new Intent(ctx, VeloCinemaPlayerActivity.class);
        i.putExtra(EXTRA_URL, url);
        i.putExtra(EXTRA_REFERER, referer);
        i.putExtra(EXTRA_USER_AGENT, ua);
        i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_POSITION_MS, Math.max(0, posMs));
        i.putExtra(EXTRA_INCOGNITO, incognito);
        if (!(ctx instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        ctx.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveFullscreen();

        currentRequestedOrientation = VideoFitMath.initialOrientation();
        applyOrientationSafely(currentRequestedOrientation);

        Intent intent = getIntent();
        videoUrl = intent != null ? intent.getStringExtra(EXTRA_URL) : null;
        if (TextUtils.isEmpty(videoUrl) && intent != null && intent.getData() != null) {
            videoUrl = intent.getDataString();
        }
        if (TextUtils.isEmpty(videoUrl)) {
            finish();
            return;
        }
        refererUrl = intent != null ? intent.getStringExtra(EXTRA_REFERER) : null;
        userAgent = intent != null ? intent.getStringExtra(EXTRA_USER_AGENT) : null;
        videoTitle = intent != null ? intent.getStringExtra(EXTRA_TITLE) : null;
        incognitoSession = intent != null && intent.getBooleanExtra(EXTRA_INCOGNITO, false);
        if (TextUtils.isEmpty(videoTitle)) {
            videoTitle = VeloVideoSniffer.suggestFileName(videoUrl, null);
        }
        startPosMs = intent != null ? intent.getIntExtra(EXTRA_POSITION_MS, 0) : 0;
        if (savedInstanceState != null) {
            startPosMs = savedInstanceState.getInt(EXTRA_POSITION_MS, startPosMs);
        }

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        registerPipControls();
        View layout = buildPlayerLayout();
        setContentView(layout);
        WindowInsetsApplier.applyHeaderAndBodyInsets(layout, topBar, bottomBar);
        startPlayback();
    }

    private void registerPipControls() {
        IntentFilter f = new IntentFilter();
        f.addAction(VeloVideoBridge.ACTION_PIP_PLAY_PAUSE);
        f.addAction(VeloVideoBridge.ACTION_PIP_REWIND);
        f.addAction(VeloVideoBridge.ACTION_PIP_FORWARD);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pipReceiver, f);
        }
        receiverRegistered = true;
    }

    private void applyOrientationSafely(int requested) {
        try {
            setRequestedOrientation(requested);
        } catch (IllegalStateException e) {
            VeloLog.w(TAG, "Orientation change skipped", e);
        }
    }

    private View buildPlayerLayout() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);
        rootLayout.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            updateVideoSurfaceLayout();
                            refreshRotateLabel();
                        }
                    });
                }
            }
        });

        videoView = new VideoView(this);
        rootLayout.addView(videoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));

        loadingSpinner = new ProgressBar(this);
        if (loadingSpinner.getIndeterminateDrawable() != null) {
            loadingSpinner.getIndeterminateDrawable().setColorFilter(ACCENT, PorterDuff.Mode.SRC_IN);
        }
        rootLayout.addView(loadingSpinner, new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER));

        View touchLayer = new View(this);
        setupGestureLayer(touchLayer);
        rootLayout.addView(touchLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        centerHudBox = new LinearLayout(this);
        centerHudBox.setOrientation(LinearLayout.HORIZONTAL);
        centerHudBox.setGravity(Gravity.CENTER_VERTICAL);
        centerHudBox.setPadding(dp(16), dp(10), dp(18), dp(10));
        centerHudBox.setBackground(roundedRect(0xE6202124, dp(16), 0x33FFFFFF));
        centerHudBox.setVisibility(View.GONE);

        centerHudIcon = new ImageView(this);
        centerHudBox.addView(centerHudIcon, new LinearLayout.LayoutParams(dp(20), dp(20)));

        centerHudText = new TextView(this);
        centerHudText.setTextColor(Color.WHITE);
        centerHudText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        centerHudText.setFontFeatureSettings("tnum"); // 1.2.0: digits keep their width while seeking
        centerHudText.setTypeface(VeloTheme.medium());
        centerHudText.setPadding(dp(8), 0, 0, 0);
        centerHudBox.addView(centerHudText);

        rootLayout.addView(centerHudBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        unlockChip = makeIconTextChip(VeloIcons.stroke(this, VeloIcons.UNLOCK, 16, Color.WHITE), "Mở khóa", true);
        unlockChip.setVisibility(View.GONE);
        unlockChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                touchLocked = false;
                unlockChip.setVisibility(View.GONE);
                setControlsVisible(true);
                showHud(VeloIcons.stroke(VeloCinemaPlayerActivity.this, VeloIcons.UNLOCK, 18, ACCENT),
                        "Đã mở khóa cảm ứng");
            }
        });
        FrameLayout.LayoutParams ulp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL | Gravity.START);
        ulp.leftMargin = dp(20);
        rootLayout.addView(unlockChip, ulp);

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(14), dp(12), dp(14), dp(12));
        topBar.setBackgroundColor(0xCC141517);

        ImageView backBtn = makeCircleIconBtn(VeloIcons.stroke(this, VeloIcons.BACK, 20, Color.WHITE));
        backBtn.setContentDescription("Quay lại");
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(backBtn);

        TextView titleTv = new TextView(this);
        titleTv.setText(videoTitle);
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleTv.setTypeface(VeloTheme.medium());
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setPadding(dp(12), 0, dp(12), 0);
        topBar.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView[] dspChipLabel = {null};
        final LinearLayout dspBtn = makeIconTextChip(
                VeloIcons.stroke(this, VeloIcons.EQ, 16,
                        VeloAudioDsp.isEnabled(this) ? 0xFF00E0C8 : Color.WHITE),
                VeloAudioDsp.shortBadgeLabel(this), false);
        if (dspBtn.getChildCount() > 1 && dspBtn.getChildAt(1) instanceof TextView) {
            dspChipLabel[0] = (TextView) dspBtn.getChildAt(1);
            if (VeloAudioDsp.isEnabled(this)) {
                dspChipLabel[0].setTextColor(0xFF00E0C8);
            }
        }
        dspBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloAudioDspSheet.show(VeloCinemaPlayerActivity.this, incognitoSession, new Runnable() {
                    @Override
                    public void run() {
                        boolean on = VeloAudioDsp.isEnabled(VeloCinemaPlayerActivity.this);
                        if (dspBtn.getChildCount() > 0 && dspBtn.getChildAt(0) instanceof ImageView) {
                            ((ImageView) dspBtn.getChildAt(0)).setImageDrawable(VeloIcons.stroke(
                                    VeloCinemaPlayerActivity.this, VeloIcons.EQ, 16,
                                    on ? 0xFF00E0C8 : Color.WHITE));
                        }
                        if (dspChipLabel[0] != null) {
                            dspChipLabel[0].setText(VeloAudioDsp.shortBadgeLabel(VeloCinemaPlayerActivity.this));
                            dspChipLabel[0].setTextColor(on ? 0xFF00E0C8 : Color.WHITE);
                        }
                    }
                });
            }
        });
        topBar.addView(dspBtn, marginStartParams());

        LinearLayout pipBtn = makeIconTextChip(VeloIcons.stroke(this, VeloIcons.PIP, 16, Color.WHITE), "PiP", false);
        pipBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterPip();
            }
        });
        topBar.addView(pipBtn, marginStartParams());

        LinearLayout dlBtn = makeIconTextChip(VeloIcons.stroke(this, VeloIcons.DOWNLOAD, 16, Color.WHITE), "Tải về", true);
        dlBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerDownload(VeloCinemaPlayerActivity.this, videoUrl, refererUrl, userAgent, videoTitle, incognitoSession);
            }
        });
        topBar.addView(dlBtn, marginStartParams());

        ImageView extBtn = makeCircleIconBtn(VeloIcons.stroke(this, VeloIcons.EXTERNAL, 18, Color.WHITE));
        extBtn.setContentDescription("Trình phát ngoài");
        extBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openExternalPlayer();
            }
        });
        topBar.addView(extBtn, marginStartParams());

        rootLayout.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(14), dp(12), dp(14), dp(16));
        bottomBar.setBackgroundColor(0xD9141517);

        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);

        playPauseIcon = makeCircleIconBtn(VeloIcons.stroke(this, VeloIcons.PAUSE, 20, Color.WHITE));
        playPauseIcon.setContentDescription("Phát / Tạm dừng");
        playPauseIcon.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayPause();
            }
        });
        seekRow.addView(playPauseIcon);

        ImageView rwBtn = makeCircleIconBtn(VeloIcons.stroke(this, VeloIcons.REWIND, 17, Color.WHITE));
        rwBtn.setContentDescription("Lùi 10 giây");
        rwBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                seekRelative(-10_000, false);
            }
        });
        seekRow.addView(rwBtn, marginStartParams());

        ImageView ffBtn = makeCircleIconBtn(VeloIcons.stroke(this, VeloIcons.FORWARD_10, 17, Color.WHITE));
        ffBtn.setContentDescription("Tới 10 giây");
        ffBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                seekRelative(10_000, true);
            }
        });
        seekRow.addView(ffBtn, marginStartParams());

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        if (seekBar.getProgressDrawable() != null) {
            seekBar.getProgressDrawable().setColorFilter(ACCENT, PorterDuff.Mode.SRC_IN);
        }
        if (seekBar.getThumb() != null) {
            seekBar.getThumb().setColorFilter(ACCENT, PorterDuff.Mode.SRC_IN);
        }
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && videoView.getDuration() > 0) {
                    int target = (int) ((videoView.getDuration() * (long) progress) / 1000L);
                    timeLabel.setText(formatMs(target) + " / " + formatMs(videoView.getDuration()));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                userSeeking = true;
                uiHandler.removeCallbacks(autoHideControls);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                if (videoView.getDuration() > 0) {
                    int target = (int) ((videoView.getDuration() * (long) sb.getProgress()) / 1000L);
                    videoView.seekTo(target);
                }
                scheduleAutoHide();
            }
        });
        seekRow.addView(seekBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        timeLabel = new TextView(this);
        timeLabel.setText("00:00 / 00:00");
        timeLabel.setTextColor(0xFFE8EAED);
        timeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        timeLabel.setFontFeatureSettings("tnum");
        timeLabel.setTypeface(VeloTheme.regular());
        seekRow.addView(timeLabel);
        bottomBar.addView(seekRow);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actionRow.setPadding(0, dp(8), 0, 0);
        actionRow.addView(new View(this), new LinearLayout.LayoutParams(0, dp(1), 1f));

        LinearLayout speedChip = makeMutableIconTextChip(VeloIcons.stroke(this, VeloIcons.SPEED, 16, ACCENT), "1.0x");
        speedText = (TextView) speedChip.getChildAt(1);
        speedChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleSpeed();
            }
        });
        actionRow.addView(speedChip, marginStartParams());

        LinearLayout aspectChip = makeMutableIconTextChip(VeloIcons.stroke(this, VeloIcons.ASPECT, 16, Color.WHITE), "Vừa màn hình");
        aspectText = (TextView) aspectChip.getChildAt(1);
        aspectChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleAspectRatio();
            }
        });
        actionRow.addView(aspectChip, marginStartParams());

        LinearLayout lockChip = makeIconTextChip(VeloIcons.stroke(this, VeloIcons.LOCK, 16, Color.WHITE), "Khóa", false);
        lockChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                touchLocked = true;
                setControlsVisible(false);
                unlockChip.setVisibility(View.VISIBLE);
                showHud(VeloIcons.stroke(VeloCinemaPlayerActivity.this, VeloIcons.LOCK, 18, ACCENT), "Đã khóa cảm ứng");
            }
        });
        actionRow.addView(lockChip, marginStartParams());

        LinearLayout gestureChip = makeIconTextChip(VeloIcons.stroke(this, VideoGestures.ICON, 16, Color.WHITE), "Cử chỉ", false);
        gestureChip.setContentDescription(VideoGestures.TITLE);
        gestureChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showGesturePanel();
            }
        });
        actionRow.addView(gestureChip, marginStartParams());

        LinearLayout rotateChip = makeMutableIconTextChip(VeloIcons.stroke(this, VeloIcons.ROTATE, 16, Color.WHITE), "Xoay dọc");
        rotateText = (TextView) rotateChip.getChildAt(1);
        rotateChip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleOrientation();
            }
        });
        actionRow.addView(rotateChip, marginStartParams());

        bottomBar.addView(actionRow);
        rootLayout.addView(bottomBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        refreshRotateLabel();
        return rootLayout;
    }

    // 1.3.0: "Tùy chỉnh các cử chỉ" (swipe seek / swipe volume & brightness / hold for 2x)
    private FrameLayout gesturePanel;

    private void showGesturePanel() {
        if (gesturePanel != null) {
            return;
        }
        uiHandler.removeCallbacks(autoHideControls);
        gesturePanel = VideoGestures.buildPanel(this, new Runnable() {
            @Override
            public void run() {
                closeGesturePanel();
            }
        });
        rootLayout.addView(gesturePanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private boolean closeGesturePanel() {
        if (gesturePanel == null) {
            return false;
        }
        rootLayout.removeView(gesturePanel);
        gesturePanel = null;
        scheduleAutoHide();
        return true;
    }

    @Override
    public void onBackPressed() {
        if (closeGesturePanel()) {
            return;
        }
        super.onBackPressed();
    }

    public static int computeSwipeSeekTargetMs(int startPosMs, int durationMs, float dxPx, int widthPx) {
        int safeW = Math.max(1, widthPx);
        int spanMs = durationMs > 0 ? Math.min(durationMs, 120_000) : 120_000;
        int deltaMs = Math.round((dxPx / (float) safeW) * spanMs);
        int rawTarget = Math.max(0, startPosMs + deltaMs);
        return durationMs > 0 ? Math.min(durationMs, rawTarget) : rawTarget;
    }

    private int resolveDurationMs() {
        int d = videoView != null ? videoView.getDuration() : -1;
        if (d <= 0 && activePlayer != null) {
            try {
                d = activePlayer.getDuration();
            } catch (IllegalStateException e) {
                VeloLog.w(TAG, "Duration read skipped", e);
            }
        }
        return d;
    }

    private void seekToExactMs(int targetMs) {
        int clean = Math.max(0, targetMs);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activePlayer != null) {
            try {
                activePlayer.seekTo(clean, MediaPlayer.SEEK_CLOSEST);
                return;
            } catch (IllegalStateException e) {
                VeloLog.w(TAG, "SEEK_CLOSEST fallback to VideoView.seekTo", e);
            }
        }
        if (videoView != null) {
            videoView.seekTo(clean);
        }
    }

    private void setupGestureLayer(final View layer) {
        final GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (touchLocked) {
                    unlockChip.setVisibility(unlockChip.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    return true;
                }
                setControlsVisible(!controlsVisible);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (touchLocked) {
                    return true;
                }
                int w = Math.max(1, layer.getWidth());
                float x = e.getX();
                if (x < w * 0.33f) {
                    seekRelative(-10_000, false);
                } else if (x > w * 0.67f) {
                    seekRelative(10_000, true);
                } else {
                    togglePlayPause();
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (touchLocked || gestureMode != 0 || !VideoGestures.hold(VeloCinemaPlayerActivity.this)) {
                    return;
                }
                if (videoView != null && videoView.isPlaying()) {
                    longPressFast = true;
                    applyPlaybackSpeed(2.0f);
                    showContinuousHud(VeloIcons.stroke(VeloCinemaPlayerActivity.this, VeloIcons.FORWARD_10, 18, ACCENT), "Tốc độ 2.0x");
                }
            }
        });

        final int slop = dp(10);
        layer.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                detector.onTouchEvent(ev);
                if (touchLocked) {
                    return true;
                }
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = ev.getX();
                    downY = ev.getY();
                    gestureMode = 0;
                    pendingSeekMs = -1;
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    startBrightness = lp.screenBrightness < 0 ? 0.55f : lp.screenBrightness;
                    startVolume = audioManager != null ? audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) : 0;
                    startSeekMs = videoView != null ? Math.max(0, videoView.getCurrentPosition()) : 0;
                } else if (action == MotionEvent.ACTION_MOVE && !longPressFast) {
                    float dx = ev.getX() - downX;
                    float dy = downY - ev.getY();
                    int w = Math.max(1, v.getWidth());
                    int h = Math.max(1, v.getHeight());
                    if (gestureMode == 0 && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                        if (Math.abs(dx) >= Math.abs(dy) * 1.15f) {
                            if (VideoGestures.seek(VeloCinemaPlayerActivity.this)) {
                                gestureMode = 3;
                                userSeeking = true;
                                uiHandler.removeCallbacks(autoHideControls);
                            } else {
                                gestureMode = 9; // 1.3.0: switched off in "Tùy chỉnh các cử chỉ"
                            }
                        } else if (!VideoGestures.vertical(VeloCinemaPlayerActivity.this)) {
                            gestureMode = 9;
                        } else if (downX < w * 0.5f) {
                            gestureMode = 1;
                        } else {
                            gestureMode = 2;
                        }
                    }
                    if (gestureMode == 1) {
                        float nextB = Math.max(0.03f, Math.min(1.0f, startBrightness + (dy / (h * 0.75f))));
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        lp.screenBrightness = nextB;
                        getWindow().setAttributes(lp);
                        showContinuousHud(VeloIcons.stroke(VeloCinemaPlayerActivity.this, VeloIcons.SUN, 20, ACCENT),
                                "Độ sáng " + Math.round(nextB * 100f) + "%");
                    } else if (gestureMode == 2 && audioManager != null) {
                        int maxV = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        int deltaV = Math.round((dy / (h * 0.75f)) * maxV);
                        int nextV = Math.max(0, Math.min(maxV, startVolume + deltaV));
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextV, 0);
                        showContinuousHud(VeloIcons.stroke(VeloCinemaPlayerActivity.this, VeloIcons.VOLUME, 20, ACCENT),
                                "Âm lượng " + Math.round((nextV * 100f) / maxV) + "%");
                    } else if (gestureMode == 3 && videoView != null) {
                        int dur = resolveDurationMs();
                        pendingSeekMs = computeSwipeSeekTargetMs(startSeekMs, dur, dx, w);
                        int deltaMs = pendingSeekMs - startSeekMs;
                        String sign = deltaMs >= 0 ? "+" : "-";
                        Drawable ic = deltaMs >= 0
                                ? VeloIcons.stroke(VeloCinemaPlayerActivity.this, VeloIcons.FORWARD_10, 18, ACCENT)
                                : VeloIcons.stroke(VeloCinemaPlayerActivity.this, VeloIcons.REWIND, 18, ACCENT);
                        if (dur > 0) {
                            seekBar.setProgress((int) ((pendingSeekMs * 1000L) / dur));
                            timeLabel.setText(formatMs(pendingSeekMs) + " / " + formatMs(dur));
                        } else {
                            timeLabel.setText(formatMs(pendingSeekMs));
                        }
                        showContinuousHud(ic, formatMs(pendingSeekMs) + " (" + sign + (Math.abs(deltaMs) / 1000) + "s)");
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (longPressFast) {
                        longPressFast = false;
                        applyPlaybackSpeed(currentSpeed);
                        hideHudDelayed(200L);
                    } else if (gestureMode == 3 && pendingSeekMs >= 0 && videoView != null) {
                        userSeeking = false;
                        seekToExactMs(pendingSeekMs);
                        pendingSeekMs = -1;
                        updateProgressUi();
                        scheduleAutoHide();
                        hideHudDelayed(500L);
                    } else if (gestureMode != 0) {
                        userSeeking = false;
                        hideHudDelayed(500L);
                    }
                    gestureMode = 0;
                }
                return true;
            }
        });
    }

    private void startPlayback() {
        loadingSpinner.setVisibility(View.VISIBLE);
        Map<String, String> headers = new HashMap<String, String>();
        if (!TextUtils.isEmpty(refererUrl)) {
            headers.put("Referer", refererUrl);
        }
        if (!TextUtils.isEmpty(userAgent)) {
            headers.put("User-Agent", userAgent);
        }
        if (!incognitoSession) {
            try {
                String cookie = CookieManager.getInstance().getCookie(!TextUtils.isEmpty(refererUrl) ? refererUrl : videoUrl);
                if (!TextUtils.isEmpty(cookie)) {
                    headers.put("Cookie", cookie);
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Cookie read skipped", e);
            }
        }

        videoView.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                activePlayer = mp;
                try {
                    VeloAudioDsp.attachPlayerSession(VeloCinemaPlayerActivity.this, mp.getAudioSessionId());
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Attach player DSP session skipped", e);
                }
                loadingSpinner.setVisibility(View.GONE);
                mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                    @Override
                    public void onVideoSizeChanged(MediaPlayer player, int width, int height) {
                        onVideoDimensionsKnown(width, height);
                    }
                });
                if (startPosMs > 0) {
                    videoView.seekTo(startPosMs);
                }
                videoView.start();
                setKeepScreenOnFlag(true);
                applyPlaybackSpeed(currentSpeed);
                updatePlayPauseIcon(true);
                onVideoDimensionsKnown(mp.getVideoWidth(), mp.getVideoHeight());
                syncProgressTicker();
                scheduleAutoHide();
            }
        });

        videoView.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(MediaPlayer mp, int what, int extra) {
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    loadingSpinner.setVisibility(View.VISIBLE);
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                        || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    loadingSpinner.setVisibility(View.GONE);
                }
                return false;
            }
        });

        videoView.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                uiHandler.removeCallbacks(progressTicker);
                setKeepScreenOnFlag(false);
                updatePlayPauseIcon(false);
                if (!isInPipCompat()) {
                    setControlsVisible(true);
                }
            }
        });

        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                loadingSpinner.setVisibility(View.GONE);
                // The system MediaPlayer cannot decode many web streams (fMP4 HLS, DASH, odd codecs) that the
                // page's own Chromium player handles: go back and keep playing in the page instead of a dead end.
                int pos = startPosMs;
                try {
                    if (activePlayer != null) {
                        pos = Math.max(pos, videoView.getCurrentPosition());
                    }
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "position read skipped", e);
                }
                VeloLog.w(TAG, "MediaPlayer error what=" + what + " extra=" + extra + "; resuming in page", null);
                pendingPageResumeMs = Math.max(0, pos);
                Toast.makeText(VeloCinemaPlayerActivity.this,
                        "Trình phát riêng không đọc được luồng này, tiếp tục phát trên trang", Toast.LENGTH_LONG).show();
                finish();
                return true;
            }
        });

        try {
            videoView.setVideoURI(Uri.parse(videoUrl), headers);
        } catch (RuntimeException e) {
            VeloLog.e(TAG, "Failed opening video URI", e);
            Toast.makeText(this, "Lỗi mở URL video", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private boolean isInPipCompat() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode();
    }

    private void onVideoDimensionsKnown(int vw, int vh) {
        if (vw > 0 && vh > 0) {
            knownVideoW = vw;
            knownVideoH = vh;
            int nextOri = VideoFitMath.orientationForVideoSize(vw, vh, userOverrodeOrientation, currentRequestedOrientation);
            if (nextOri != currentRequestedOrientation) {
                currentRequestedOrientation = nextOri;
                applyOrientationSafely(nextOri);
            }
            updateVideoSurfaceLayout();
            syncPipParams(videoView != null && videoView.isPlaying());
        }
    }

    private void updateVideoSurfaceLayout() {
        if (rootLayout == null || videoView == null) {
            return;
        }
        int cw = rootLayout.getWidth();
        int ch = rootLayout.getHeight();
        if (cw <= 0 || ch <= 0) {
            return;
        }
        int[] sz = VideoFitMath.computeVideoSize(cw, ch, knownVideoW, knownVideoH, aspectMode);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoView.getLayoutParams();
        if (lp == null) {
            lp = new FrameLayout.LayoutParams(sz[0], sz[1], Gravity.CENTER);
        } else if (lp.width != sz[0] || lp.height != sz[1]) {
            lp.width = sz[0];
            lp.height = sz[1];
            lp.gravity = Gravity.CENTER;
        } else {
            return;
        }
        videoView.setLayoutParams(lp);
    }

    private void cycleAspectRatio() {
        aspectMode = (aspectMode + 1) % 3;
        String label = (aspectMode == VideoFitMath.MODE_FILL) ? "Đầy màn hình"
                : (aspectMode == VideoFitMath.MODE_STRETCH ? "Kéo giãn" : "Vừa màn hình");
        if (aspectText != null) {
            aspectText.setText(label);
        }
        updateVideoSurfaceLayout();
        showHud(VeloIcons.stroke(this, VeloIcons.ASPECT, 18, ACCENT), label);
    }

    private void togglePlayPause() {
        if (videoView == null) {
            return;
        }
        if (videoView.isPlaying()) {
            videoView.pause();
            setKeepScreenOnFlag(false);
            uiHandler.removeCallbacks(progressTicker);
            updatePlayPauseIcon(false);
            if (!isInPipCompat()) {
                showHud(VeloIcons.stroke(this, VeloIcons.PAUSE, 18, ACCENT), "Tạm dừng");
            }
        } else {
            videoView.start();
            setKeepScreenOnFlag(true);
            applyPlaybackSpeed(currentSpeed);
            updatePlayPauseIcon(true);
            syncProgressTicker();
            if (!isInPipCompat()) {
                showHud(VeloIcons.stroke(this, VeloIcons.PLAY, 18, ACCENT), "Tiếp tục");
                scheduleAutoHide();
            }
        }
    }

    private void setKeepScreenOnFlag(boolean keep) {
        Window w = getWindow();
        if (w == null) {
            return;
        }
        if (keep) {
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void updatePlayPauseIcon(boolean playing) {
        if (playPauseIcon != null) {
            playPauseIcon.setImageDrawable(VeloIcons.stroke(this,
                    playing ? VeloIcons.PAUSE : VeloIcons.PLAY, 20, Color.WHITE));
        }
        syncPipParams(playing);
    }

    private PictureInPictureParams buildCinemaPipParams(boolean playing) {
        int[] r = PipIsolationController.clampAspectRatio(knownVideoW, knownVideoH);
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(r[0], r[1]))
                .setActions(VeloVideoBridge.buildPipRemoteActions(this, playing));
        if (rootLayout != null && rootLayout.getWidth() > 48 && rootLayout.getHeight() > 36) {
            int[] loc = new int[2];
            rootLayout.getLocationOnScreen(loc);
            b.setSourceRectHint(new android.graphics.Rect(
                    loc[0], loc[1], loc[0] + rootLayout.getWidth(), loc[1] + rootLayout.getHeight()));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(playing);
            b.setSeamlessResizeEnabled(true);
        }
        return b.build();
    }

    private void syncPipParams(boolean playing) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                setPictureInPictureParams(buildCinemaPipParams(playing));
            } catch (IllegalStateException | IllegalArgumentException e) {
                VeloLog.w(TAG, "PiP params update skipped", e);
            }
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && videoView != null && videoView.isPlaying() && !isInPictureInPictureMode()) {
            enterPip();
        }
    }

    private void seekRelative(int deltaMs, boolean forward) {
        if (videoView == null) {
            return;
        }
        int dur = resolveDurationMs();
        int raw = Math.max(0, videoView.getCurrentPosition() + deltaMs);
        int next = dur > 0 ? Math.min(dur, raw) : raw;
        seekToExactMs(next);
        if (!isInPipCompat()) {
            Drawable ic = forward
                    ? VeloIcons.stroke(this, VeloIcons.FORWARD_10, 18, ACCENT)
                    : VeloIcons.stroke(this, VeloIcons.REWIND, 18, ACCENT);
            showHud(ic, forward ? "+10 giây" : "-10 giây");
        }
        updateProgressUi();
    }

    private void cycleSpeed() {
        int idx = 2;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - currentSpeed) < 0.01f) {
                idx = (i + 1) % SPEEDS.length;
                break;
            }
        }
        currentSpeed = SPEEDS[idx];
        applyPlaybackSpeed(currentSpeed);
        if (speedText != null) {
            speedText.setText(currentSpeed + "x");
        }
        showHud(VeloIcons.stroke(this, VeloIcons.SPEED, 18, ACCENT), "Tốc độ " + currentSpeed + "x");
    }

    private void applyPlaybackSpeed(float speed) {
        if (activePlayer != null && videoView != null && videoView.isPlaying()) {
            try {
                PlaybackParams params = activePlayer.getPlaybackParams();
                if (params == null) {
                    params = new PlaybackParams();
                }
                params.setSpeed(speed);
                activePlayer.setPlaybackParams(params);
            } catch (IllegalStateException | IllegalArgumentException e) {
                VeloLog.w(TAG, "Playback speed unsupported for stream", e);
            }
        }
    }

    private void toggleOrientation() {
        userOverrodeOrientation = true;
        int cfg = getResources().getConfiguration().orientation;
        int cw = rootLayout != null ? rootLayout.getWidth() : 0;
        int ch = rootLayout != null ? rootLayout.getHeight() : 0;
        int next = VideoFitMath.toggledOrientation(cfg, cw, ch);
        currentRequestedOrientation = next;
        applyOrientationSafely(next);
        showHud(VeloIcons.stroke(this, VeloIcons.ROTATE, 18, ACCENT),
                next == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ? "Xoay dọc" : "Xoay ngang");
    }

    private void refreshRotateLabel() {
        if (rotateText == null) {
            return;
        }
        int cw = rootLayout != null ? rootLayout.getWidth() : 0;
        int ch = rootLayout != null ? rootLayout.getHeight() : 0;
        boolean isLand = (cw > 0 && ch > 0 && cw != ch)
                ? (cw > ch)
                : (getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);
        rotateText.setText(isLand ? "Xoay dọc" : "Xoay ngang");
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyImmersiveFullscreen();
        uiHandler.post(new Runnable() {
            @Override
            public void run() {
                updateVideoSurfaceLayout();
                refreshRotateLabel();
            }
        });
    }

    private void enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                topBar.setVisibility(View.GONE);
                bottomBar.setVisibility(View.GONE);
                unlockChip.setVisibility(View.GONE);
                centerHudBox.setVisibility(View.GONE);
                enterPictureInPictureMode(buildCinemaPipParams(videoView != null && videoView.isPlaying()));
                return;
            } catch (IllegalStateException | IllegalArgumentException e) {
                VeloLog.w(TAG, "Failed entering Cinema PiP", e);
            }
        }
        Toast.makeText(this, "Thiết bị không hỗ trợ PiP", Toast.LENGTH_SHORT).show();
    }

    private void openExternalPlayer() {
        try {
            Intent ext = new Intent(Intent.ACTION_VIEW);
            ext.setDataAndType(Uri.parse(videoUrl), "video/*");
            ext.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(Intent.createChooser(ext, "Mở video bằng..."));
        } catch (ActivityNotFoundException e) {
            VeloLog.w(TAG, "No external video player installed", e);
            Toast.makeText(this, "Không tìm thấy trình phát video ngoài", Toast.LENGTH_SHORT).show();
        }
    }

    public static void triggerDownload(Context ctx, String url, String referer,
                                       String ua, String title, boolean incognito) {
        if (ctx == null || TextUtils.isEmpty(url)) {
            return;
        }
        if (url.regionMatches(true, 0, "data:", 0, 5)) {
            VeloBrowserActivity.saveDataUriDownload(ctx, url, title, incognito);
            return;
        }
        String cookie = null;
        if (!incognito) {
            try {
                // (1.1.8) the media host's own cookies, as the page's player sends them; never the page's cookies
                cookie = CookieManager.getInstance().getCookie(url);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Cookie attach skipped", e);
            }
        }
        if (VeloVideoSniffer.isDashManifest(url)) {
            VeloQuality.download(ctx, url, referer, ua, incognito ? null : (cookie != null ? cookie : ""),
                    title, incognito);
            return;
        }
        if (VeloVideoBridge.isKnownHlsStream(url)) {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && !VeloHlsDownloader.isInline(url)) {
                cm.setPrimaryClip(ClipData.newPlainText("HLS Stream URL", url));
            }
            // "" = not incognito: the HLS fetcher attaches each host's own cookies; null = send none
            VeloQuality.download(ctx, url, referer, ua, incognito ? null : (cookie != null ? cookie : ""),
                    title, incognito);
            return;
        }
        if (VeloYoutubeExtractor.isYoutubeUrl(url)) {
            VeloYoutubeExtractor.promptAndDownload(ctx, url, title, incognito);
            return;
        }
        if (url.startsWith("https://") || url.startsWith("http://")) {
            VeloFileDownloader.startVideo(ctx, url, ua, referer, cookie, title, incognito);
            return;
        }
        String fileName = VeloVideoSniffer.suggestFileName(url, title);
        try {
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.setTitle(fileName);
                req.setDescription("Tải video từ Velo Browser");
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                if (!TextUtils.isEmpty(referer)) {
                    req.addRequestHeader("Referer", referer);
                }
                if (!TextUtils.isEmpty(ua)) {
                    req.addRequestHeader("User-Agent", ua);
                }
                if (!TextUtils.isEmpty(cookie)) {
                    req.addRequestHeader("Cookie", cookie);
                }
                applySafeDownloadDestination(ctx, req, fileName);
                long dlId = dm.enqueue(req);
                new BrowserStorage(ctx.getFilesDir()).recordDownload(
                        new BrowserStorage.DownloadItem(fileName, url, System.currentTimeMillis(), dlId, -1L, ""),
                        incognito);
                VeloDownloadNotifier.monitorSystemDownload(ctx, dlId, fileName, incognito);
                Toast.makeText(ctx, "Đang tải xuống: " + fileName, Toast.LENGTH_SHORT).show();
            }
        } catch (RuntimeException e) {
            VeloLog.e(TAG, "Download enqueue failed", e);
            Toast.makeText(ctx, "Không thể tải URL này", Toast.LENGTH_SHORT).show();
        }
    }

    static void applySafeDownloadDestination(Context ctx, DownloadManager.Request req, String fileName) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                return;
            } catch (SecurityException | IllegalStateException e) {
                VeloLog.w(TAG, "Public Downloads dir unavailable, falling back to app external files", e);
            }
        }
        req.setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, fileName);
    }

    private void updateProgressUi() {
        if (videoView == null || userSeeking) {
            return;
        }
        int dur = videoView.getDuration();
        int pos = videoView.getCurrentPosition();
        if (dur > 0) {
            seekBar.setProgress((int) ((pos * 1000L) / dur));
            timeLabel.setText(formatMs(pos) + " / " + formatMs(dur));
        } else {
            timeLabel.setText(formatMs(pos));
        }
    }

    private void setControlsVisible(boolean visible) {
        if (isInPipCompat()) {
            topBar.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
            uiHandler.removeCallbacks(progressTicker);
            return;
        }
        controlsVisible = visible;
        int vis = (visible && !touchLocked) ? View.VISIBLE : View.GONE;
        topBar.setVisibility(vis);
        bottomBar.setVisibility(vis);
        if (visible) {
            syncProgressTicker();
            scheduleAutoHide();
        } else {
            uiHandler.removeCallbacks(progressTicker);
            applyImmersiveFullscreen();
        }
    }

    private void scheduleAutoHide() {
        uiHandler.removeCallbacks(autoHideControls);
        uiHandler.postDelayed(autoHideControls, 4000L);
    }

    private void showContinuousHud(Drawable icon, String text) {
        if (isInPipCompat()) {
            return;
        }
        uiHandler.removeCallbacks(hideHudRunnable);
        if (icon != null) {
            centerHudIcon.setImageDrawable(icon);
            centerHudIcon.setVisibility(View.VISIBLE);
        } else {
            centerHudIcon.setVisibility(View.GONE);
        }
        centerHudText.setText(text);
        centerHudBox.setVisibility(View.VISIBLE);
    }

    private void showHud(Drawable icon, String text) {
        showContinuousHud(icon, text);
        hideHudDelayed(1100L);
    }

    private final Runnable hideHudRunnable = new Runnable() {
        @Override
        public void run() {
            if (centerHudBox != null) {
                centerHudBox.setVisibility(View.GONE);
            }
        }
    };

    private void hideHudDelayed(long delayMs) {
        uiHandler.removeCallbacks(hideHudRunnable);
        uiHandler.postDelayed(hideHudRunnable, delayMs);
    }

    private void applyImmersiveFullscreen() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private ImageView makeCircleIconBtn(Drawable icon) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(icon);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        int pad = dp(8);
        iv.setPadding(pad, pad, pad, pad);
        iv.setBackground(roundedRect(0x55202124, dp(18), 0x33FFFFFF));
        return iv;
    }

    private LinearLayout makeIconTextChip(Drawable icon, String label, boolean accent) {
        LinearLayout box = makeMutableIconTextChip(icon, label);
        if (accent) {
            box.setBackground(roundedRect(VeloTheme.LIGHT_ACCENT, dp(16), 0));
        }
        return box;
    }

    private LinearLayout makeMutableIconTextChip(Drawable icon, String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(10), dp(6), dp(12), dp(6));
        box.setBackground(roundedRect(0x55202124, dp(16), 0x33FFFFFF));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(icon);
        box.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(VeloTheme.medium());
        tv.setPadding(dp(5), 0, 0, 0);
        box.addView(tv);
        return box;
    }

    private LinearLayout.LayoutParams marginStartParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        return lp;
    }

    private static GradientDrawable roundedRect(int fill, int radiusPx, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radiusPx);
        if (strokeColor != 0) {
            gd.setStroke(1, strokeColor);
        }
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String formatMs(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        int h = totalSec / 3600;
        int m = (totalSec % 3600) / 60;
        int s = totalSec % 60;
        if (h > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", Integer.valueOf(h), Integer.valueOf(m), Integer.valueOf(s));
        }
        return String.format(Locale.ROOT, "%02d:%02d", Integer.valueOf(m), Integer.valueOf(s));
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        VeloDnsVpnService.notifyPipModeChanged(this, isInPictureInPictureMode);
        if (isInPictureInPictureMode) {
            uiHandler.removeCallbacks(progressTicker);
            topBar.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
            unlockChip.setVisibility(View.GONE);
            centerHudBox.setVisibility(View.GONE);
        } else {
            setControlsVisible(true);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (videoView != null) {
            outState.putInt(EXTRA_POSITION_MS, videoView.getCurrentPosition());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncProgressTicker();
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(progressTicker);
        if (isInPipCompat()) {
            return;
        }
        if (videoView != null) {
            startPosMs = videoView.getCurrentPosition();
        }
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        if (receiverRegistered) {
            try {
                unregisterReceiver(pipReceiver);
            } catch (IllegalArgumentException e) {
                VeloLog.w(TAG, "PiP receiver already unregistered", e);
            }
            receiverRegistered = false;
        }
        if (activePlayer != null) {
            try {
                VeloAudioDsp.detachPlayerSession(activePlayer.getAudioSessionId());
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Detach player DSP session skipped", e);
            }
            activePlayer = null;
        }
        if (videoView != null) {
            videoView.stopPlayback();
        }
        super.onDestroy();
    }
}

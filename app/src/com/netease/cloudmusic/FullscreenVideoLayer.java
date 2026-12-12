package com.netease.cloudmusic;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * Fullscreen web video (WebChromeClient custom view) with player-style gestures on top of any site,
 * YouTube included:
 *
 * <ul>
 *   <li>drag up/down on the left half: screen brightness; on the right half: media volume;</li>
 *   <li>drag sideways: seek, with the target time shown while dragging ("+15s · 01:23 / 10:00");</li>
 *   <li>double tap the left / right third: back / forward 10 s, further taps add 10 s more
 *       (not on YouTube, whose player already does this);</li>
 *   <li>a tap shows quick controls: lock the screen, rotate, playback speed;</li>
 *   <li>entering fullscreen picks portrait or landscape from the video's own shape.</li>
 * </ul>
 *
 * Gestures start only away from the screen edges (system back / home / notification gestures). The page
 * keeps receiving plain taps, so the site's own controls still work.
 */
final class FullscreenVideoLayer extends FrameLayout {

    interface Host {
        WebView activeWebView();
    }

    private static final int MODE_NONE = 0;
    private static final int MODE_BRIGHTNESS = 1;
    private static final int MODE_VOLUME = 2;
    private static final int MODE_SEEK = 3;
    private static final int MODE_PASS = 4;
    private static final int MODE_DOUBLE_TAP = 5;

    static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 0.5f, 0.75f};
    private static final long DOUBLE_TAP_MS = 300L;
    private static final long CONTROLS_SHOW_MS = 3200L;

    /** Finds the fullscreen (or largest playing) video of the page and returns time info. */
    static final String PICK_VIDEO_JS = "(function(){if(!window.__veloFsV){"
            // remember when the page last paused: the first tap of a double tap may pause the player
            + "document.addEventListener('pause',function(){window.__veloFsPauseAt=Date.now();},true);"
            + "window.__veloFsV=function(){"
            + "var r=document.fullscreenElement||document.webkitFullscreenElement,vs=[];"
            + "try{if(r){if(r.tagName==='VIDEO')return r;vs=r.querySelectorAll('video');}"
            + "if(!vs.length)vs=document.querySelectorAll('video');}catch(e){}"
            + "var best=null,ba=0;for(var i=0;i<vs.length;i++){var v=vs[i],b=v.getBoundingClientRect(),"
            + "a=b.width*b.height;if(!v.paused)a*=4;if(a>ba){ba=a;best=v;}}return best;};}"
            + "var v=window.__veloFsV();if(!v)return '';"
            + "return [v.currentTime||0,isFinite(v.duration)?v.duration:0,v.playbackRate||1,"
            + "v.videoWidth||0,v.videoHeight||0].join(',');})()";

    private final Activity act;
    private final Host host;
    private final AudioManager audio;

    private View videoView;
    private boolean locked = false;

    // gesture state
    private int mode = MODE_NONE;
    private boolean candidate = false;
    private float downX;
    private float downY;
    private long downTime;
    private float startBrightness;
    private int startVolume;
    private int maxVolume = 1;
    private boolean volumeEdgeBuzzed = false;
    private double seekBaseSec = -1;
    private double durationSec = 0;
    private double pendingSeekSec = 0;
    private int pendingSteps = 0;
    private long lastTapUpTime = 0L;
    private float lastTapX;
    private float lastTapY;
    private int doubleTapSide = 0;
    private int doubleTapCount = 0;
    private int speedIndex = 0;
    private boolean userRotated = false;

    // overlay views
    private final LinearLayout hud;
    private final ImageView hudIcon;
    private final TextView hudText;
    private final ProgressBar hudBar;
    private final LinearLayout controls;
    private final TextView speedChip;
    private final LinearLayout unlockChip;
    private final Runnable hideControls = new Runnable() {
        @Override
        public void run() {
            fade(controls, false);
            fade(unlockChip, false);
        }
    };
    private final Runnable hideHud = new Runnable() {
        @Override
        public void run() {
            fade(hud, false);
            if (column != null) {
                column.hide();
            }
        }
    };

    // ------------------------------------------------------------------ action light (1.1.3)

    private static final int BRIGHTNESS_LIGHT = 0xFFFFE2B0;
    private static final int VOLUME_LIGHT = 0xFF4DA3FF;
    private static final int SEEK_LIGHT = 0xFFFFB547;
    private static final int LOCK_LIGHT = 0xFF5CE1E6;
    private VeloActionLight.LevelColumn column;
    private VeloActionLight.Shockwave waves;

    /** Soft light column on the edge being dragged: warm white for brightness, electric blue for volume. */
    private void edgeColumn(int side, float level, int color) {
        if (!VeloActionLight.enabled(act)) {
            return;
        }
        if (column == null) {
            column = VeloActionLight.attach(this, new VeloActionLight.LevelColumn(act));
        }
        VeloActionLight.fit(this, column);
        column.show(side, level, color);
    }

    private VeloActionLight.Shockwave waves() {
        if (!VeloActionLight.enabled(act) || getWidth() == 0) {
            return null;
        }
        if (waves == null) {
            waves = VeloActionLight.attach(this, new VeloActionLight.Shockwave(act));
        }
        VeloActionLight.fit(this, waves);
        return waves;
    }

    /** Seek: half-moon ripples open from the middle of the left (rewind) or right (forward) edge. */
    private void seekRipple(int dir) {
        VeloActionLight.Shockwave w = waves();
        if (w == null || dir == 0) {
            return;
        }
        float x = dir > 0 ? getWidth() : 0f;
        float y = getHeight() / 2f;
        float r = getWidth() / 3f;
        w.fire(x, y, SEEK_LIGHT, r, 0L, false);
        w.fire(x, y, SEEK_LIGHT, r * 0.7f, 110L, false);
    }

    FullscreenVideoLayer(Activity act, Host host) {
        super(act);
        this.act = act;
        this.host = host;
        this.audio = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        setBackgroundColor(Color.BLACK);

        hud = new LinearLayout(act);
        hud.setOrientation(LinearLayout.VERTICAL);
        hud.setGravity(Gravity.CENTER_HORIZONTAL);
        int hp = dp(16);
        hud.setPadding(hp, dp(12), hp, dp(12));
        hud.setBackground(VeloTheme.rounded(act, 0xD8141517, 18f, 1, 0x30FFFFFF));
        LinearLayout hudRow = new LinearLayout(act);
        hudRow.setGravity(Gravity.CENTER_VERTICAL);
        hudIcon = new ImageView(act);
        hudRow.addView(hudIcon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        hudText = new TextView(act);
        hudText.setTextColor(Color.WHITE);
        hudText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        hudText.setTypeface(VeloTheme.medium());
        hudText.setPadding(dp(10), 0, 0, 0);
        hudRow.addView(hudText);
        hud.addView(hudRow);
        hudBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        hudBar.setMax(1000);
        hudBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        hudBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55FFFFFF));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(150), dp(4));
        bp.topMargin = dp(10);
        hud.addView(hudBar, bp);
        hud.setVisibility(GONE);
        addView(hud, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        controls = new LinearLayout(act);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_HORIZONTAL);
        controls.setPadding(dp(6), dp(6), dp(6), dp(6));
        controls.setBackground(VeloTheme.rounded(act, 0xB0141517, 22f, 1, 0x24FFFFFF));
        controls.addView(chip(VeloIcons.LOCK, "Khóa màn hình", new OnClickListener() {
            @Override
            public void onClick(View v) {
                setLocked(true);
            }
        }));
        controls.addView(chip(VeloIcons.ROTATE, "Xoay màn hình", new OnClickListener() {
            @Override
            public void onClick(View v) {
                rotate();
            }
        }));
        speedChip = new TextView(act);
        speedChip.setTextColor(Color.WHITE);
        speedChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        speedChip.setTypeface(VeloTheme.medium());
        speedChip.setGravity(Gravity.CENTER);
        speedChip.setMinWidth(dp(48));
        speedChip.setPadding(dp(10), 0, dp(10), 0);
        speedChip.setText("1x");
        speedChip.setContentDescription("Tốc độ phát");
        speedChip.setBackground(VeloTheme.ripple(act, Color.TRANSPARENT, 18f, true));
        speedChip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleSpeed();
            }
        });
        controls.addView(speedChip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        controls.setVisibility(GONE);
        // left edge, vertically centred: away from the site's own top / bottom player controls
        LayoutParams clp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        clp.leftMargin = dp(28);
        addView(controls, clp);

        unlockChip = new LinearLayout(act);
        unlockChip.setGravity(Gravity.CENTER_VERTICAL);
        unlockChip.setPadding(dp(14), dp(8), dp(16), dp(8));
        unlockChip.setBackground(VeloTheme.rounded(act, 0xD8141517, 22f, 1, 0x30FFFFFF));
        ImageView ui = new ImageView(act);
        ui.setImageDrawable(VeloIcons.stroke(act, VeloIcons.UNLOCK, 18, Color.WHITE));
        unlockChip.addView(ui, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView ut = new TextView(act);
        ut.setText("Chạm để mở khóa");
        ut.setTextColor(Color.WHITE);
        ut.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        ut.setPadding(dp(8), 0, 0, 0);
        unlockChip.addView(ut);
        unlockChip.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                setLocked(false);
            }
        });
        unlockChip.setVisibility(GONE);
        LayoutParams ulp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ulp.topMargin = dp(24);
        addView(unlockChip, ulp);
    }

    // ------------------------------------------------------------------ show / hide

    /** Puts the page's fullscreen view under the gesture overlays. */
    void showVideo(View view) {
        clearVideo();
        videoView = view;
        addView(view, 0, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        locked = false;
        userRotated = false;
        speedIndex = 0;
        speedChip.setText("1x");
        setVisibility(VISIBLE);
        act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        // the video's real shape is known once metadata loaded: check a few times
        matchOrientationToVideo(150L);
        matchOrientationToVideo(700L);
        matchOrientationToVideo(1800L);
    }

    /** Removes the page's view and restores brightness; overlays stay for the next time. */
    void clearVideo() {
        if (videoView != null) {
            removeView(videoView);
            videoView = null;
        }
        locked = false;
        mode = MODE_NONE;
        removeCallbacks(hideControls);
        removeCallbacks(hideHud);
        controls.setVisibility(GONE);
        unlockChip.setVisibility(GONE);
        hud.setVisibility(GONE);
        if (column != null) {
            column.hide();
        }
        WindowManager.LayoutParams lp = act.getWindow().getAttributes();
        if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            act.getWindow().setAttributes(lp);
        }
    }

    boolean hasVideo() {
        return videoView != null;
    }

    private void matchOrientationToVideo(long delayMs) {
        postDelayed(new Runnable() {
            @Override
            public void run() {
                final WebView wv = host.activeWebView();
                if (wv == null || videoView == null || userRotated) {
                    return;
                }
                wv.evaluateJavascript(PICK_VIDEO_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        double[] info = parseInfo(value);
                        if (info == null || videoView == null || userRotated) {
                            return;
                        }
                        int want = VideoFitMath.orientationForVideoSize((int) info[3], (int) info[4], false,
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                        int req = want == VideoFitMath.ORIENTATION_PORTRAIT
                                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
                        if (act.getRequestedOrientation() != req) {
                            act.setRequestedOrientation(req);
                        }
                    }
                });
            }
        }, delayMs);
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev == null || videoView == null) {
            return super.dispatchTouchEvent(ev);
        }
        int a = ev.getActionMasked();
        if (locked) {
            if (isInside(unlockChip, ev) && unlockChip.getVisibility() == VISIBLE) {
                return super.dispatchTouchEvent(ev);
            }
            if (a == MotionEvent.ACTION_DOWN) {
                showUnlockChip();
            }
            return true; // the page gets nothing while locked
        }
        if (a == MotionEvent.ACTION_DOWN && controls.getVisibility() == VISIBLE && isInside(controls, ev)) {
            candidate = false;
            mode = MODE_PASS;
            removeCallbacks(hideControls);
            postDelayed(hideControls, CONTROLS_SHOW_MS);
            return super.dispatchTouchEvent(ev);
        }
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                return onDown(ev);
            case MotionEvent.ACTION_POINTER_DOWN:
                if (mode == MODE_BRIGHTNESS || mode == MODE_VOLUME || mode == MODE_SEEK) {
                    endGesture(false);
                }
                mode = MODE_PASS;
                candidate = false;
                return super.dispatchTouchEvent(ev);
            case MotionEvent.ACTION_MOVE:
                return onMove(ev);
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return onUp(ev, a == MotionEvent.ACTION_UP);
            default:
                return mode == MODE_DOUBLE_TAP || mode == MODE_BRIGHTNESS || mode == MODE_VOLUME
                        || mode == MODE_SEEK || super.dispatchTouchEvent(ev);
        }
    }

    private boolean onDown(MotionEvent ev) {
        downX = ev.getX();
        downY = ev.getY();
        downTime = SystemClock.uptimeMillis();
        mode = MODE_NONE;
        int w = getWidth();
        int h = getHeight();
        candidate = inGestureArea(downX, downY, w, h, dp(28), dp(56), dp(24));
        int side = sideOf(downX, w);
        boolean quickSecondTap = downTime - lastTapUpTime < DOUBLE_TAP_MS
                && Math.hypot(downX - lastTapX, downY - lastTapY) < dp(90);
        boolean continuing = doubleTapCount > 0 && downTime - lastTapUpTime < DOUBLE_TAP_MS * 2
                && side == doubleTapSide;
        if (candidate && side != 0 && !isYoutube() && (quickSecondTap || continuing)) {
            // second tap of a double tap (or a follow-up tap): ours, the page never sees it
            mode = MODE_DOUBLE_TAP;
            doubleTapSide = side;
            return true;
        }
        doubleTapCount = 0;
        return super.dispatchTouchEvent(ev);
    }

    private boolean onMove(MotionEvent ev) {
        if (mode == MODE_DOUBLE_TAP) {
            return true;
        }
        if (mode == MODE_PASS || !candidate) {
            return super.dispatchTouchEvent(ev);
        }
        float dx = ev.getX() - downX;
        float dy = ev.getY() - downY;
        if (mode == MODE_NONE) {
            int slop = dp(16);
            if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                mode = downX < getWidth() / 2f ? MODE_BRIGHTNESS : MODE_VOLUME;
                cancelPage(ev);
                startVertical();
            } else if (Math.abs(dx) > dp(22) && Math.abs(dx) > Math.abs(dy) * 1.35f) {
                VeloVideoBridge.TabMediaState st = VeloVideoBridge.stateFor(host.activeWebView());
                if (st != null && st.jsSeekClaimed) {
                    mode = MODE_PASS; // the page script already seeks this video
                    return super.dispatchTouchEvent(ev);
                }
                mode = MODE_SEEK;
                cancelPage(ev);
                startSeek();
            } else {
                return super.dispatchTouchEvent(ev);
            }
        }
        int h = Math.max(1, getHeight());
        int w = Math.max(1, getWidth());
        if (mode == MODE_BRIGHTNESS) {
            float b = brightnessAfterDrag(startBrightness, dy, h);
            WindowManager.LayoutParams lp = act.getWindow().getAttributes();
            lp.screenBrightness = b;
            act.getWindow().setAttributes(lp);
            showHud(VeloIcons.SUN, "Độ sáng " + Math.round(b * 100) + "%", b);
            edgeColumn(-1, b, BRIGHTNESS_LIGHT);
        } else if (mode == MODE_VOLUME) {
            int v = volumeAfterDrag(startVolume, maxVolume, dy, h);
            try {
                if (audio != null && v != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
                }
            } catch (SecurityException e) {
                VeloLog.w("FullscreenVideo", "volume change refused (Do Not Disturb)", e);
            }
            boolean atEdge = v == 0 || v == maxVolume;
            if (atEdge && !volumeEdgeBuzzed) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
            volumeEdgeBuzzed = atEdge;
            showHud(VeloIcons.VOLUME, v == 0 ? "Tắt tiếng" : "Âm lượng " + Math.round(100f * v / maxVolume) + "%",
                    v / (float) maxVolume);
            edgeColumn(1, v / (float) maxVolume, VOLUME_LIGHT);
        } else if (mode == MODE_SEEK) {
            if (seekBaseSec >= 0) {
                pendingSeekSec = seekDeltaSec(dx, w, durationSec);
                double target = clampTarget(seekBaseSec + pendingSeekSec, durationSec);
                showHud(pendingSeekSec >= 0 ? VeloIcons.FORWARD_10 : VeloIcons.REWIND,
                        seekLabel(target - seekBaseSec, target, durationSec),
                        durationSec > 0 ? (float) (target / durationSec) : -1f);
            } else {
                // position unknown (cross-origin player): arrow-key steps of 5 s
                pendingSteps = Math.max(-24, Math.min(24, Math.round((dx / Math.max(dp(240), w)) * 12f)));
                int sec = pendingSteps * 5;
                showHud(sec >= 0 ? VeloIcons.FORWARD_10 : VeloIcons.REWIND, (sec >= 0 ? "Tua +" : "Tua ") + sec + "s", -1f);
            }
        }
        return true;
    }

    private boolean onUp(MotionEvent ev, boolean up) {
        if (mode == MODE_DOUBLE_TAP) {
            if (up) {
                doubleTapCount++;
                lastTapUpTime = SystemClock.uptimeMillis();
                lastTapX = ev.getX();
                lastTapY = ev.getY();
                seekBy(doubleTapSide * 10, doubleTapCount * 10 * doubleTapSide);
            }
            mode = MODE_NONE;
            return true;
        }
        if (mode == MODE_BRIGHTNESS || mode == MODE_VOLUME || mode == MODE_SEEK) {
            endGesture(up);
            mode = MODE_NONE;
            return true;
        }
        boolean handled = super.dispatchTouchEvent(ev);
        if (up && mode == MODE_NONE && SystemClock.uptimeMillis() - downTime < 350L) {
            lastTapUpTime = SystemClock.uptimeMillis();
            lastTapX = ev.getX();
            lastTapY = ev.getY();
            showControls();
        }
        mode = MODE_NONE;
        return handled;
    }

    private void endGesture(boolean commit) {
        if (mode == MODE_SEEK && commit) {
            if (seekBaseSec >= 0 && Math.abs(pendingSeekSec) >= 1) {
                seekRipple(pendingSeekSec > 0 ? 1 : -1);
                setTime(clampTarget(seekBaseSec + pendingSeekSec, durationSec), pendingSteps);
            } else if (seekBaseSec < 0 && pendingSteps != 0) {
                seekRipple(pendingSteps > 0 ? 1 : -1);
                VeloVideoBridge.dispatchIframeSeekKeys(host.activeWebView(), pendingSteps);
            }
        }
        pendingSeekSec = 0;
        pendingSteps = 0;
        removeCallbacks(hideHud);
        postDelayed(hideHud, 550L);
    }

    private void startVertical() {
        WindowManager.LayoutParams lp = act.getWindow().getAttributes();
        startBrightness = lp.screenBrightness >= 0 ? lp.screenBrightness : systemBrightness();
        if (audio != null) {
            maxVolume = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
        volumeEdgeBuzzed = false;
    }

    private float systemBrightness() {
        try {
            int v = android.provider.Settings.System.getInt(act.getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS);
            return Math.max(0.02f, Math.min(1f, v / 255f));
        } catch (android.provider.Settings.SettingNotFoundException | RuntimeException e) {
            return 0.5f;
        }
    }

    private void startSeek() {
        seekBaseSec = -1;
        durationSec = 0;
        pendingSeekSec = 0;
        pendingSteps = 0;
        showHud(VeloIcons.FORWARD_10, "Tua", -1f);
        WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        wv.evaluateJavascript(PICK_VIDEO_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                double[] info = parseInfo(value);
                if (info != null && mode == MODE_SEEK) {
                    seekBaseSec = info[0];
                    durationSec = info[1];
                }
            }
        });
    }

    /** Double-tap seek: moves by {@code deltaSec}; the label shows the running total of this tap series. */
    private void seekBy(final int deltaSec, final int totalSec) {
        final WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        seekRipple(deltaSec >= 0 ? 1 : -1);
        showHud(deltaSec >= 0 ? VeloIcons.FORWARD_10 : VeloIcons.REWIND, (totalSec >= 0 ? "+" : "") + totalSec + "s", -1f);
        removeCallbacks(hideHud);
        postDelayed(hideHud, 700L);
        wv.evaluateJavascript(PICK_VIDEO_JS + ";(function(){var v=window.__veloFsV&&window.__veloFsV();"
                + "if(!v)return 0;var d=isFinite(v.duration)?v.duration:1e9;"
                + "v.currentTime=Math.max(0,Math.min(d-0.3,(v.currentTime||0)+(" + deltaSec + ")));"
                + "if(v.paused&&window.__veloFsPauseAt&&Date.now()-window.__veloFsPauseAt<900){try{v.play();}catch(e){}}"
                + "return 1;})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (!"1".equals(value)) {
                            VeloVideoBridge.dispatchIframeSeekKeys(wv, deltaSec / 5);
                        }
                    }
                });
    }

    private void setTime(double targetSec, final int fallbackSteps) {
        final WebView wv = host.activeWebView();
        if (wv == null) {
            return;
        }
        wv.evaluateJavascript("(function(){var v=window.__veloFsV&&window.__veloFsV();if(!v)return 0;"
                + "v.currentTime=" + String.format(Locale.ROOT, "%.2f", targetSec) + ";return 1;})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (!"1".equals(value) && fallbackSteps != 0) {
                            VeloVideoBridge.dispatchIframeSeekKeys(wv, fallbackSteps);
                        }
                    }
                });
    }

    private void cancelPage(MotionEvent ev) {
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    // ------------------------------------------------------------------ quick controls

    private void showControls() {
        removeCallbacks(hideControls);
        fade(controls, true);
        postDelayed(hideControls, CONTROLS_SHOW_MS);
    }

    private void showUnlockChip() {
        removeCallbacks(hideControls);
        fade(unlockChip, true);
        postDelayed(hideControls, 2500L);
    }

    private void setLocked(boolean on) {
        locked = on;
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        controls.setVisibility(GONE);
        VeloActionLight.Shockwave w = waves();
        if (w != null) {
            w.fire(getWidth() / 2f, getHeight() / 2f, on ? LOCK_LIGHT : 0xFFFFFFFF,
                    Math.min(getWidth(), getHeight()) * 0.42f);
        }
        if (on) {
            showUnlockChip();
            showHud(VeloIcons.LOCK, "Đã khóa màn hình", -1f);
        } else {
            unlockChip.setVisibility(GONE);
            showHud(VeloIcons.UNLOCK, "Đã mở khóa", -1f);
        }
        removeCallbacks(hideHud);
        postDelayed(hideHud, 900L);
    }

    private void rotate() {
        userRotated = true;
        int toggled = VideoFitMath.toggledOrientation(getResources().getConfiguration().orientation, getWidth(), getHeight());
        act.setRequestedOrientation(toggled == VideoFitMath.ORIENTATION_PORTRAIT
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        showControls();
    }

    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.length;
        final float rate = SPEEDS[speedIndex];
        String label = formatSpeed(rate);
        speedChip.setText(label);
        showHud(VeloIcons.SPEED, "Tốc độ " + label, -1f);
        removeCallbacks(hideHud);
        postDelayed(hideHud, 800L);
        showControls();
        WebView wv = host.activeWebView();
        if (wv != null) {
            wv.evaluateJavascript(PICK_VIDEO_JS + ";(function(){var v=window.__veloFsV&&window.__veloFsV();"
                    + "if(v)v.playbackRate=" + String.format(Locale.ROOT, "%.2f", rate) + ";})()", null);
        }
    }

    // ------------------------------------------------------------------ views

    private View chip(String icon, String description, OnClickListener click) {
        ImageView iv = new ImageView(act);
        int p = dp(10);
        iv.setPadding(p, p, p, p);
        iv.setImageDrawable(VeloIcons.stroke(act, icon, 20, Color.WHITE));
        iv.setContentDescription(description);
        iv.setBackground(VeloTheme.ripple(act, Color.TRANSPARENT, 20f, true));
        iv.setOnClickListener(click);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return iv;
    }

    private void showHud(String icon, String text, float fraction) {
        Drawable d = VeloIcons.stroke(act, icon, 20, Color.WHITE);
        hudIcon.setImageDrawable(d);
        hudText.setText(text);
        if (fraction >= 0f) {
            hudBar.setVisibility(VISIBLE);
            hudBar.setProgress(Math.round(Math.max(0f, Math.min(1f, fraction)) * 1000));
        } else {
            hudBar.setVisibility(GONE);
        }
        removeCallbacks(hideHud);
        if (hud.getVisibility() != VISIBLE) {
            fade(hud, true);
        }
        hud.bringToFront();
    }

    private void fade(final View v, boolean show) {
        v.animate().cancel();
        if (show) {
            if (v.getVisibility() != VISIBLE) {
                v.setAlpha(0f);
                v.setVisibility(VISIBLE);
            }
            v.animate().alpha(1f).setDuration(VeloMotion.duration(act, 140L, false)).start();
            v.bringToFront();
        } else if (v.getVisibility() == VISIBLE) {
            v.animate().alpha(0f).setDuration(VeloMotion.duration(act, 180L, true)).withEndAction(new Runnable() {
                @Override
                public void run() {
                    v.setVisibility(GONE);
                }
            }).start();
        }
    }

    private boolean isYoutube() {
        WebView wv = host.activeWebView();
        String url = wv != null ? wv.getUrl() : null;
        return url != null && VeloBrowserActivity.isYoutubeAppHost(url);
    }

    private static boolean isInside(View v, MotionEvent ev) {
        if (v.getVisibility() != VISIBLE) {
            return false;
        }
        float x = ev.getX();
        float y = ev.getY();
        return x >= v.getLeft() && x < v.getRight() && y >= v.getTop() && y < v.getBottom();
    }

    private int dp(float v) {
        return VeloTheme.dp(act, v);
    }

    // ------------------------------------------------------------------ pure math (unit tested)

    /** Gestures start only away from the system gesture edges. */
    static boolean inGestureArea(float x, float y, int w, int h, int sideEdge, int bottomEdge, int topEdge) {
        return w > sideEdge * 4 && h > topEdge + bottomEdge + 40
                && x > sideEdge && x < w - sideEdge && y > topEdge && y < h - bottomEdge;
    }

    /** -1 = left third, 1 = right third, 0 = middle (double tap does nothing there). */
    static int sideOf(float x, int w) {
        if (w <= 0) {
            return 0;
        }
        if (x < w / 3f) {
            return -1;
        }
        return x > w * 2f / 3f ? 1 : 0;
    }

    /** Dragging up by 70 % of the height goes from dark to full brightness. */
    static float brightnessAfterDrag(float start, float dy, int height) {
        float b = start - dy / (Math.max(1, height) * 0.7f);
        return Math.max(0.02f, Math.min(1f, b));
    }

    static int volumeAfterDrag(int start, int max, float dy, int height) {
        int v = start + Math.round(-dy / (Math.max(1, height) * 0.7f) * max);
        return Math.max(0, Math.min(max, v));
    }

    /**
     * Seconds to seek for a horizontal drag: a full-width drag covers half the video, at least 90 s and
     * at most 10 min (unknown length: 90 s). Short drags stay fine-grained.
     */
    static double seekDeltaSec(float dx, int width, double durationSec) {
        double span = durationSec > 0 ? Math.max(90, Math.min(600, durationSec * 0.5)) : 90;
        return Math.round(dx / Math.max(1, width) * span);
    }

    static double clampTarget(double t, double durationSec) {
        double max = durationSec > 0 ? durationSec - 0.5 : Double.MAX_VALUE;
        return Math.max(0, Math.min(max, t));
    }

    static String formatTime(double sec) {
        long s = Math.max(0, Math.round(sec));
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long r = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, r) : String.format(Locale.ROOT, "%02d:%02d", m, r);
    }

    static String seekLabel(double deltaSec, double targetSec, double durationSec) {
        long d = Math.round(deltaSec);
        String delta = (d >= 0 ? "+" : "-") + formatTime(Math.abs(d)).replaceFirst("^00:", "") + (Math.abs(d) < 60 ? "s" : "");
        return delta + "  " + formatTime(targetSec) + (durationSec > 0 ? " / " + formatTime(durationSec) : "");
    }

    static String formatSpeed(float rate) {
        if (rate == Math.round(rate)) {
            return Math.round(rate) + "x";
        }
        return String.format(Locale.ROOT, "%s", Float.toString(rate)).replaceAll("0+$", "") + "x";
    }

    /** "cur,dur,rate,w,h" (possibly JSON-quoted) to numbers, or null. */
    static double[] parseInfo(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
            v = v.substring(1, v.length() - 1);
        }
        String[] p = v.split(",");
        if (p.length < 5) {
            return null;
        }
        try {
            double[] out = new double[5];
            for (int i = 0; i < 5; i++) {
                out[i] = Double.parseDouble(p[i]);
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

package com.velo.browser;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;

/**
 * 1.3.0: incognito tabs open only after the phone's own check — fingerprint, face or the screen-lock
 * PIN / pattern, whichever the phone offers (BiometricPrompt picks). A cover hides the tabs until then.
 * Leaving Velo for longer than {@link #RELOCK_AFTER_MS} locks again. On by default when the phone has a
 * screen lock; the switch lives in Cài đặt › Quyền riêng tư.
 *
 * <p>The incognito activity runs in its own process, so the setting is a marker file (read fresh by both
 * processes) rather than SharedPreferences.
 */
final class IncognitoLock {

    static final String OFF_MARKER = "incognito_lock_off";
    static final long RELOCK_AFTER_MS = 30_000L;
    static final int REQ_CONFIRM = 0x7A12;
    private static final String TAG = "IncognitoLock";

    private final Activity act;
    private FrameLayout cover;
    private TextView message;
    private boolean unlocked;
    private long stoppedAt = -1;
    private boolean prompting;
    /** The user just cancelled the screen-lock screen: do not reopen it on the resume that follows. */
    private boolean skipAutoPrompt;
    private long skipUntil;
    private Runnable onGiveUp;

    IncognitoLock(Activity act) {
        this.act = act;
    }

    // ------------------------------------------------------------------ setting

    static boolean isEnabled(Context ctx) {
        return !new File(ctx.getFilesDir(), OFF_MARKER).exists();
    }

    static void setEnabled(Context ctx, boolean on) {
        File f = new File(ctx.getFilesDir(), OFF_MARKER);
        try {
            if (on) {
                if (f.exists() && !f.delete()) {
                    VeloLog.w(TAG, "could not clear the off marker", null);
                }
            } else if (!f.exists() && !f.createNewFile()) {
                VeloLog.w(TAG, "could not write the off marker", null);
            }
        } catch (IOException e) {
            VeloLog.w(TAG, "lock setting not saved", e);
        }
    }

    static boolean isDeviceSecure(Context ctx) {
        KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isDeviceSecure();
    }

    /** Whether opening incognito asks for the check now (setting on and the phone has a screen lock). */
    static boolean active(Context ctx) {
        return isEnabled(ctx) && isDeviceSecure(ctx);
    }

    /** Pure rule: lock again after being away long enough (or never unlocked in this process). */
    static boolean needsUnlock(boolean unlocked, long stoppedAt, long now) {
        return !unlocked || (stoppedAt >= 0 && now - stoppedAt >= RELOCK_AFTER_MS);
    }

    // ------------------------------------------------------------------ lifecycle (incognito activity)

    /** After setContentView: cover the tabs at once when a check will be needed. */
    void onCreate(Runnable giveUp) {
        this.onGiveUp = giveUp;
        syncRecentsPreview();
        if (active(act)) {
            showCover();
        }
    }

    void onStop() {
        if (unlocked) {
            stoppedAt = SystemClock.elapsedRealtime();
        }
    }

    /**
     * No page preview in Recents while the lock is on. Android 13+ has a switch for that; older versions take
     * the Recents picture at pause, before the cover can show, so the window is marked secure instead.
     */
    private void syncRecentsPreview() {
        boolean hide = isEnabled(act);
        if (Build.VERSION.SDK_INT >= 33) {
            act.setRecentsScreenshotEnabled(!hide);
        } else if (hide) {
            act.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            act.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    void onResume() {
        syncRecentsPreview(); // the switch may have changed in Settings
        if (!active(act)) {
            hideCover();
            unlocked = true;
            return;
        }
        if (needsUnlock(unlocked, stoppedAt, SystemClock.elapsedRealtime())) {
            unlocked = false;
            showCover();
            if (skipAutoPrompt) {
                skipAutoPrompt = false;
                if (SystemClock.elapsedRealtime() < skipUntil) {
                    return; // just cancelled: stays on the cover (Mở khoá / Về tab thường)
                }
            }
            prompt();
        } else {
            stoppedAt = -1;
        }
    }

    /** Back while locked leaves incognito instead of reaching the tabs. */
    boolean onBackPressed() {
        if (cover != null && cover.getVisibility() == View.VISIBLE) {
            giveUp();
            return true;
        }
        return false;
    }

    boolean onActivityResult(int requestCode, int resultCode) {
        if (requestCode != REQ_CONFIRM) {
            return false;
        }
        prompting = false;
        if (resultCode == Activity.RESULT_OK) {
            onUnlocked();
        } else {
            cancelled();
            showFailed("Chưa mở khoá");
        }
        return true;
    }

    // ------------------------------------------------------------------ check

    private void prompt() {
        if (prompting || act.isFinishing()) {
            return;
        }
        prompting = true;
        if (message != null) {
            message.setText("Xác minh để xem tab ẩn danh");
        }
        if (Build.VERSION.SDK_INT >= 28) {
            biometric();
        } else {
            keyguard();
        }
    }

    @TargetApi(28)
    @SuppressWarnings("deprecation")
    private void biometric() {
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(act)
                .setTitle("Mở tab ẩn danh")
                .setSubtitle("Dùng vân tay, khuôn mặt hoặc mã khoá máy");
        if (Build.VERSION.SDK_INT >= 30) {
            // WEAK also lets phones whose face unlock is class 2 use it
            b.setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
                    | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        } else if (Build.VERSION.SDK_INT == 29) {
            b.setDeviceCredentialAllowed(true);
        } else {
            b.setNegativeButton("Dùng mã khoá máy", act.getMainExecutor(),
                    new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            prompting = false;
                            keyguard();
                        }
                    });
        }
        try {
            b.build().authenticate(new CancellationSignal(), act.getMainExecutor(),
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            prompting = false;
                            onUnlocked();
                        }

                        @Override
                        public void onAuthenticationError(int code, CharSequence msg) {
                            prompting = false;
                            if (code == BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT
                                    || code == BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE
                                    || code == BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS) {
                                keyguard(); // no usable fingerprint / face: the screen-lock PIN instead
                                return;
                            }
                            cancelled(); // the PIN screen pauses the activity: its resume must not ask again
                            showFailed(msg != null && msg.length() > 0 ? msg.toString() : "Chưa mở khoá");
                        }
                    });
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "BiometricPrompt failed", e);
            prompting = false;
            keyguard();
        }
    }

    @SuppressWarnings("deprecation")
    private void keyguard() {
        KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
        Intent i = km != null ? km.createConfirmDeviceCredentialIntent("Mở tab ẩn danh",
                "Nhập mã khoá máy để xem tab ẩn danh") : null;
        if (i == null) {
            onUnlocked(); // the phone has no screen lock any more: nothing to check against
            return;
        }
        try {
            prompting = true;
            act.startActivityForResult(i, REQ_CONFIRM);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "screen-lock check failed", e);
            prompting = false;
            showFailed("Không mở được màn hình xác minh");
        }
    }

    private void cancelled() {
        skipAutoPrompt = true;
        skipUntil = SystemClock.elapsedRealtime() + 1500L;
    }

    private void onUnlocked() {
        unlocked = true;
        stoppedAt = -1;
        hideCover();
    }

    private void showFailed(String why) {
        if (message != null) {
            message.setText(why);
        }
    }

    private void giveUp() {
        if (onGiveUp != null) {
            onGiveUp.run();
        }
    }

    // ------------------------------------------------------------------ cover

    private void showCover() {
        if (cover == null) {
            cover = buildCover();
            act.addContentView(cover, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        cover.animate().cancel();
        cover.setAlpha(1f);
        cover.setVisibility(View.VISIBLE);
        cover.bringToFront();
    }

    private void hideCover() {
        if (cover == null || cover.getVisibility() != View.VISIBLE) {
            return;
        }
        final View c = cover;
        c.animate().alpha(0f).setDuration(VeloMotion.duration(act, VeloMotion.SMALL_MS, true))
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        c.setVisibility(View.GONE);
                    }
                }).start();
    }

    private FrameLayout buildCover() {
        FrameLayout f = new FrameLayout(act);
        VeloGlass.room(f, true).meets(VeloTheme.INCOGNITO_BG);
        f.setClickable(true); // nothing under it can be touched
        f.setFocusable(true);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = VeloTheme.dp(act, 32);
        col.setPadding(pad, 0, pad, 0);

        ImageView icon = new ImageView(act);
        icon.setImageDrawable(VeloIcons.stroke(act, VeloIcons.INCOGNITO, 40, VeloTheme.accent(act, true)));
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setBackground(VeloTheme.panel(act, VeloTheme.INCOGNITO_ELEVATED, 999f, 0, 0));
        col.addView(icon, new LinearLayout.LayoutParams(VeloTheme.dp(act, 84), VeloTheme.dp(act, 84)));

        TextView title = VeloTheme.text(act, "Tab ẩn danh đang khoá", 19f, VeloTheme.DARK_TEXT, true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = VeloTheme.dp(act, 20);
        col.addView(title, tl);

        message = VeloTheme.text(act, "Xác minh để xem tab ẩn danh", 14f, VeloTheme.textSecondary(act, true), false);
        message.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ml.topMargin = VeloTheme.dp(act, 8);
        col.addView(message, ml);

        TextView unlock = VeloTheme.text(act, "Mở khoá", 15f, 0xFF0D1330, true);
        unlock.setGravity(Gravity.CENTER);
        unlock.setBackground(VeloTheme.ripple(act, VeloTheme.accent(act, true), 24f, true));
        unlock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                skipAutoPrompt = false;
                prompt();
            }
        });
        VeloMotion.pressFeedback(unlock);
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(VeloTheme.dp(act, 220), VeloTheme.dp(act, 48));
        ul.topMargin = VeloTheme.dp(act, 28);
        col.addView(unlock, ul);

        TextView back = VeloTheme.text(act, "Về tab thường", 14.5f, VeloTheme.accent(act, true), true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(VeloTheme.ripple(act, VeloTheme.lit(act, VeloTheme.INCOGNITO_OMNIBOX), 24f, true));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                giveUp();
            }
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(VeloTheme.dp(act, 220), VeloTheme.dp(act, 48));
        bl.topMargin = VeloTheme.dp(act, 6);
        col.addView(back, bl);

        f.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return f;
    }
}

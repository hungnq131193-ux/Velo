package com.velo.browser;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebView;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated Incognito Browser Activity running in dedicated {@code android:process=":incognito"}.
 * Uses {@code WebView.setDataDirectorySuffix("velo_incognito")} on Android 9+ so Normal-tab logins
 * and cookies are 100% untouched while Incognito cookies/storage are wiped clean on close.
 */
public final class VeloIncognitoActivity extends VeloBrowserActivity {

    private static final AtomicBoolean SUFFIX_APPLIED = new AtomicBoolean(false);

    @Override
    protected boolean isIncognitoMode() {
        return true;
    }

    public static boolean shouldScrubProcessWebStorage(int sdkInt) {
        return sdkInt >= Build.VERSION_CODES.P;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ShieldsEngine.setIncognitoProcess(true);
        if (shouldScrubProcessWebStorage(Build.VERSION.SDK_INT) && SUFFIX_APPLIED.compareAndSet(false, true)) {
            try {
                WebView.setDataDirectorySuffix("velo_incognito");
            } catch (IllegalStateException e) {
                VeloLog.w("VeloIncognito", "WebView data suffix already initialized", e);
            }
            if (!IncognitoSessionStore.hasSession(this)) {
                scrubIncognitoProcessStorage(); // 1.2.8: kept tabs keep their sign-ins until closed
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            boolean night = getIntent() != null && getIntent().getBooleanExtra(VeloPlayFx.EXTRA_ECLIPSE, false);
            if (night) {
                overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0); // the night is the transition
            } else {
                VeloMotion.onScreenCreated(this);
            }
        }
        super.onCreate(savedInstanceState);
        // 1.3.0: fingerprint / face / screen lock before the tabs show
        lock = new IncognitoLock(this);
        lock.onCreate(new Runnable() {
            @Override
            public void run() {
                switchToNormalTabs();
            }
        });
    }

    private IncognitoLock lock;

    @Override
    protected void onResume() {
        super.onResume();
        if (lock != null) {
            lock.onResume();
        }
    }

    @Override
    protected void onStop() {
        if (lock != null) {
            lock.onStop();
        }
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (lock != null && lock.onBackPressed()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (lock != null && lock.onActivityResult(requestCode, resultCode)) {
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    /** The user closed the incognito tabs: everything of the session goes. */
    @Override
    protected void wipeIncognitoAndFinish() {
        IncognitoSessionStore.wipe(this);
        BrowserStorage.clearIncognitoDownloads();
        scrubIncognitoProcessStorage();
        finish();
    }

    @Override
    protected void onDestroy() {
        // 1.2.8: leaving the app (or the system ending it) keeps the session; only closing the tabs ends it
        if (!IncognitoSessionStore.hasSession(this)) {
            if (isFinishing()) {
                BrowserStorage.clearIncognitoDownloads();
            }
            scrubIncognitoProcessStorage();
        }
        super.onDestroy();
    }

    private static void scrubIncognitoProcessStorage() {
        if (!shouldScrubProcessWebStorage(Build.VERSION.SDK_INT)) {
            return;
        }
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
            WebStorage.getInstance().deleteAllData();
        } catch (RuntimeException e) {
            VeloLog.w("VeloIncognito", "Incognito storage scrub warning", e);
        }
    }
}

package com.velo.browser;

/** 1.3.0 incognito lock: relock rule and the wiring into the incognito activity and settings. */
public final class IncognitoLockTest {

    public static void main(String[] args) throws Exception {
        relockRule();
        wiring();
        System.out.println("IncognitoLockTest: OK");
    }

    static void relockRule() {
        assert IncognitoLock.needsUnlock(false, -1, 1000L) : "never unlocked";
        assert !IncognitoLock.needsUnlock(true, -1, 1000L) : "unlocked, never left";
        assert !IncognitoLock.needsUnlock(true, 1000L, 1000L + IncognitoLock.RELOCK_AFTER_MS - 1) : "short trip";
        assert IncognitoLock.needsUnlock(true, 1000L, 1000L + IncognitoLock.RELOCK_AFTER_MS) : "long trip";
    }

    static void wiring() throws Exception {
        String inc = Velo113FeaturesTest.src("VeloIncognitoActivity.java");
        assert inc.contains("lock = new IncognitoLock(this)") && inc.contains("lock.onResume()")
                && inc.contains("lock.onStop()") && inc.contains("lock.onBackPressed()")
                && inc.contains("lock.onActivityResult(requestCode, resultCode)");
        String lock = Velo113FeaturesTest.src("IncognitoLock.java");
        assert lock.contains("BIOMETRIC_WEAK") && lock.contains("DEVICE_CREDENTIAL") : "fingerprint, face or PIN";
        assert lock.contains("createConfirmDeviceCredentialIntent") : "Android 7-8 fallback";
        assert lock.contains("BIOMETRIC_ERROR_NO_BIOMETRICS") : "no biometrics enrolled -> screen lock";
        assert lock.contains("skipAutoPrompt = true") && lock.split("cancelled\\(\\);").length >= 3 : "cancel (PIN screen or biometric) does not loop the prompt";
        assert lock.contains("FLAG_SECURE") : "Android 7-12 Recents preview";
        assert lock.contains("setRecentsScreenshotEnabled") : "no preview in Recents";
        String set = Velo113FeaturesTest.src("VeloSettingsActivity.java");
        assert set.contains("\"Khoá tab ẩn danh\"") && set.contains("IncognitoLock.setEnabled(a, checked)");
    }
}

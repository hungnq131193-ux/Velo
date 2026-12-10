package com.netease.cloudmusic;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Device keys in the Android Keystore (never exportable).
 *
 * <ul>
 *   <li>{@code velo_vault_device}: AES-256-GCM, user authentication required, invalidated when a new
 *       fingerprint is enrolled, StrongBox when available. It wraps the vault DEK for daily unlock.
 *       Android 9+: per-use key unlocked by BiometricPrompt + CryptoObject (Android 11+ also accepts the
 *       screen-lock PIN). Android 7-8, or no fingerprint enrolled: 15-second key unlocked by the
 *       screen-lock confirmation screen.</li>
 *   <li>{@code velo_vault_meta}: AES-256-GCM without user authentication; it only seals the origin +
 *       username index used to show the account picker before the fingerprint prompt.</li>
 * </ul>
 */
public final class VeloVaultKeystore {

    private static final String TAG = "VeloVaultKeystore";
    private static final String STORE = "AndroidKeyStore";
    static final String DEVICE_ALIAS = "velo_vault_device";
    static final String META_ALIAS = "velo_vault_meta";
    static final String DEVICE_WRAP_FILE = "velo_vault_device.dat";
    static final String META_FILE = "velo_vault_meta.dat";
    private static final String PREFS = "velo_vault";
    private static final String PREF_MODE = "device_mode";
    /** Device key that needs a BiometricPrompt CryptoObject for every use. */
    static final int MODE_BIOMETRIC = 1;
    /** Device key usable for 15 s after the screen-lock confirmation. */
    static final int MODE_KEYGUARD = 2;
    private static final int KEYGUARD_VALIDITY_S = 15;
    private static final byte[] DEVICE_AAD = VeloVaultCrypto.utf8("velo-vault-device|1");

    public interface UnlockCallback {
        void onUnlocked(byte[] dek);

        /** {@code invalidated} = a new fingerprint was added; the master password is needed again. */
        void onFailed(String message, boolean invalidated);
    }

    private VeloVaultKeystore() {
    }

    public static boolean isDeviceSecure(Context ctx) {
        KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isDeviceSecure();
    }

    public static boolean hasDeviceWrap(Context ctx) {
        return new File(ctx.getFilesDir(), DEVICE_WRAP_FILE).isFile() && getMode(ctx) != 0;
    }

    static int getMode(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(PREF_MODE, 0);
    }

    public static void forgetDeviceWrap(Context ctx) {
        File f = new File(ctx.getFilesDir(), DEVICE_WRAP_FILE);
        if (f.exists() && !f.delete()) {
            VeloLog.i(TAG, "device wrap delete pending");
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(PREF_MODE).apply();
        try {
            KeyStore ks = KeyStore.getInstance(STORE);
            ks.load(null);
            ks.deleteEntry(DEVICE_ALIAS);
        } catch (GeneralSecurityException | IOException e) {
            VeloLog.w(TAG, "device key delete failed", e);
        }
    }

    // ------------------------------------------------------------------ key generation

    private static SecretKey getKey(String alias) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance(STORE);
        ks.load(null);
        java.security.Key k = ks.getKey(alias, null);
        return k instanceof SecretKey ? (SecretKey) k : null;
    }

    private static SecretKey generate(KeyGenParameterSpec spec) throws GeneralSecurityException {
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        kg.init(spec);
        return kg.generateKey();
    }

    private static KeyGenParameterSpec.Builder baseSpec(String alias) {
        return new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE);
    }

    /** Creates the device key, trying StrongBox first, then the TEE. Returns the mode actually used. */
    private static int createDeviceKey(Context ctx) throws GeneralSecurityException {
        boolean bioCapable = Build.VERSION.SDK_INT >= 28 && hasEnrolledBiometric(ctx);
        int[] modes = bioCapable ? new int[]{MODE_BIOMETRIC, MODE_KEYGUARD} : new int[]{MODE_KEYGUARD};
        GeneralSecurityException last = null;
        for (int mode : modes) {
            for (int strongBox = 1; strongBox >= 0; strongBox--) {
                if (strongBox == 1 && (Build.VERSION.SDK_INT < 28
                        || !ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE))) {
                    continue;
                }
                try {
                    generate(deviceSpec(mode, strongBox == 1));
                    return mode;
                } catch (GeneralSecurityException | RuntimeException e) {
                    VeloLog.w(TAG, "device key mode=" + mode + " strongbox=" + strongBox + " failed", e);
                    last = e instanceof GeneralSecurityException ? (GeneralSecurityException) e
                            : new GeneralSecurityException(e);
                }
            }
        }
        throw last != null ? last : new GeneralSecurityException("device key unavailable");
    }

    @SuppressWarnings("deprecation")
    private static KeyGenParameterSpec deviceSpec(int mode, boolean strongBox) {
        KeyGenParameterSpec.Builder b = baseSpec(DEVICE_ALIAS).setUserAuthenticationRequired(true);
        if (mode == MODE_BIOMETRIC) {
            if (Build.VERSION.SDK_INT >= 30) {
                b.setUserAuthenticationParameters(0,
                        KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);
            }
            // API 28-29: the default (-1 validity) already means "biometric for every use".
        } else if (Build.VERSION.SDK_INT >= 30) {
            b.setUserAuthenticationParameters(KEYGUARD_VALIDITY_S,
                    KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL);
        } else {
            b.setUserAuthenticationValidityDurationSeconds(KEYGUARD_VALIDITY_S);
        }
        b.setInvalidatedByBiometricEnrollment(true);
        if (strongBox && Build.VERSION.SDK_INT >= 28) {
            b.setIsStrongBoxBacked(true);
        }
        return b.build();
    }

    @SuppressWarnings("deprecation")
    static boolean hasEnrolledBiometric(Context ctx) {
        if (Build.VERSION.SDK_INT >= 29) {
            android.hardware.biometrics.BiometricManager bm =
                    (android.hardware.biometrics.BiometricManager) ctx.getSystemService(Context.BIOMETRIC_SERVICE);
            if (bm == null) {
                return false;
            }
            int r = Build.VERSION.SDK_INT >= 30
                    ? bm.canAuthenticate(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    : bm.canAuthenticate();
            return r == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS;
        }
        try {
            android.hardware.fingerprint.FingerprintManager fm =
                    (android.hardware.fingerprint.FingerprintManager) ctx.getSystemService(Context.FINGERPRINT_SERVICE);
            return fm != null && fm.isHardwareDetected() && fm.hasEnrolledFingerprints();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Seals {@code plain} with the no-auth meta key (created on first use). */
    static byte[] sealMeta(byte[] plainKeyMaterialOrIndex) throws GeneralSecurityException, IOException {
        SecretKey k = getKey(META_ALIAS);
        if (k == null) {
            k = generate(baseSpec(META_ALIAS).build());
        }
        return VeloVaultCrypto.seal(k, plainKeyMaterialOrIndex, null);
    }

    static byte[] openMeta(byte[] sealed) throws GeneralSecurityException, IOException {
        SecretKey k = getKey(META_ALIAS);
        if (k == null) {
            throw new GeneralSecurityException("meta key missing");
        }
        return VeloVaultCrypto.open(k, sealed, null);
    }

    // ------------------------------------------------------------------ enrol (wrap DEK)

    /**
     * Wraps the DEK with a fresh device key. A per-use biometric key needs a prompt for this encryption
     * too, so the caller passes the activity; the time-bound key works right after the master password
     * screen only if the user confirmed the screen lock recently, so it also goes through the prompt.
     */
    public static void enrollDevice(final Activity act, final byte[] dek, final Runnable onDone,
                                    final UnlockCallback onError) {
        if (!isDeviceSecure(act)) {
            onError.onFailed("Máy chưa đặt khoá màn hình — chỉ mở được bằng mật khẩu chính.", false);
            return;
        }
        final int mode;
        try {
            forgetDeviceWrap(act);
            mode = createDeviceKey(act);
        } catch (GeneralSecurityException e) {
            onError.onFailed("Không tạo được khoá thiết bị: " + e.getMessage(), false);
            return;
        }
        final byte[] dekCopy = dek.clone();
        runWithCipher(act, Cipher.ENCRYPT_MODE, null, mode, "Bật mở kho bằng vân tay",
                new CipherCallback() {
                    @Override
                    public void onCipher(Cipher c) {
                        try {
                            c.updateAAD(DEVICE_AAD);
                            byte[] ct = c.doFinal(dekCopy);
                            byte[] iv = c.getIV();
                            byte[] out = new byte[iv.length + ct.length];
                            System.arraycopy(iv, 0, out, 0, iv.length);
                            System.arraycopy(ct, 0, out, iv.length, ct.length);
                            VeloVaultStore.writeAtomic(new File(act.getFilesDir(), DEVICE_WRAP_FILE), out);
                            act.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(PREF_MODE, mode).apply();
                            onDone.run();
                        } catch (GeneralSecurityException | IOException e) {
                            onError.onFailed("Không lưu được khoá thiết bị", false);
                        } finally {
                            VeloVaultCrypto.wipe(dekCopy);
                        }
                    }

                    @Override
                    public void onError(String msg, boolean invalidated) {
                        VeloVaultCrypto.wipe(dekCopy);
                        onError.onFailed(msg, invalidated);
                    }
                });
    }

    // ------------------------------------------------------------------ unlock (unwrap DEK)

    public static void unlock(final Activity act, String reason, final UnlockCallback cb) {
        final byte[] blob;
        try {
            blob = VeloVaultStore.readAll(new File(act.getFilesDir(), DEVICE_WRAP_FILE));
        } catch (IOException e) {
            cb.onFailed("Chưa bật mở bằng vân tay", false);
            return;
        }
        if (blob.length < VeloVaultCrypto.IV_BYTES + 16) {
            cb.onFailed("Khoá thiết bị hỏng", true);
            return;
        }
        runWithCipher(act, Cipher.DECRYPT_MODE, java.util.Arrays.copyOf(blob, VeloVaultCrypto.IV_BYTES),
                getMode(act), reason, new CipherCallback() {
                    @Override
                    public void onCipher(Cipher c) {
                        try {
                            c.updateAAD(DEVICE_AAD);
                            byte[] dek = c.doFinal(blob, VeloVaultCrypto.IV_BYTES, blob.length - VeloVaultCrypto.IV_BYTES);
                            cb.onUnlocked(dek);
                        } catch (GeneralSecurityException e) {
                            cb.onFailed("Không mở được kho bằng khoá thiết bị", true);
                        }
                    }

                    @Override
                    public void onError(String msg, boolean invalidated) {
                        cb.onFailed(msg, invalidated);
                    }
                });
    }

    private interface CipherCallback {
        void onCipher(Cipher c);

        void onError(String msg, boolean invalidated);
    }

    private static Cipher initCipher(int opMode, byte[] iv) throws GeneralSecurityException, IOException {
        SecretKey key = getKey(DEVICE_ALIAS);
        if (key == null) {
            throw new KeyPermanentlyInvalidatedException("device key missing");
        }
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        if (opMode == Cipher.ENCRYPT_MODE) {
            c.init(Cipher.ENCRYPT_MODE, key);
        } else {
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(VeloVaultCrypto.TAG_BITS, iv));
        }
        return c;
    }

    private static void runWithCipher(final Activity act, final int opMode, final byte[] iv, int mode,
                                      final String reason, final CipherCallback cb) {
        final Cipher cipher;
        try {
            cipher = initCipher(opMode, iv);
        } catch (KeyPermanentlyInvalidatedException e) {
            forgetDeviceWrap(act);
            cb.onError("Vân tay trên máy đã thay đổi. Hãy nhập mật khẩu chính để bật lại.", true);
            return;
        } catch (UserNotAuthenticatedException e) {
            // time-bound key: confirm the screen lock, then retry
            confirmKeyguard(act, reason, new Runnable() {
                @Override
                public void run() {
                    try {
                        cb.onCipher(initCipher(opMode, iv));
                    } catch (KeyPermanentlyInvalidatedException e2) {
                        forgetDeviceWrap(act);
                        cb.onError("Vân tay trên máy đã thay đổi. Hãy nhập mật khẩu chính để bật lại.", true);
                    } catch (GeneralSecurityException | IOException e2) {
                        cb.onError("Không dùng được khoá thiết bị", false);
                    }
                }
            }, cb);
            return;
        } catch (GeneralSecurityException | IOException e) {
            cb.onError("Không dùng được khoá thiết bị", false);
            return;
        }
        if (mode == MODE_BIOMETRIC && Build.VERSION.SDK_INT >= 28) {
            biometricPrompt(act, cipher, reason, cb);
        } else {
            // A time-bound key that initialised without error was confirmed moments ago.
            cb.onCipher(cipher);
        }
    }

    @TargetApi(28)
    @SuppressWarnings("deprecation")
    private static void biometricPrompt(final Activity act, final Cipher cipher, String reason,
                                        final CipherCallback cb) {
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(act)
                .setTitle("Kho mật khẩu Velo")
                .setSubtitle(reason);
        if (Build.VERSION.SDK_INT >= 30) {
            b.setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                    | android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        } else {
            b.setNegativeButton("Dùng mật khẩu chính", act.getMainExecutor(),
                    new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            cb.onError("Đã hủy", false);
                        }
                    });
        }
        try {
            b.build().authenticate(new BiometricPrompt.CryptoObject(cipher), new CancellationSignal(),
                    act.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            BiometricPrompt.CryptoObject co = result.getCryptoObject();
                            cb.onCipher(co != null && co.getCipher() != null ? co.getCipher() : cipher);
                        }

                        @Override
                        public void onAuthenticationError(int code, CharSequence msg) {
                            cb.onError(msg != null ? msg.toString() : "Đã hủy", false);
                        }
                    });
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "BiometricPrompt failed", e);
            cb.onError("Không mở được màn hình vân tay", false);
        }
    }

    // ------------------------------------------------------------------ screen-lock confirmation

    static final int REQ_CONFIRM = 0x7A11;
    private static Runnable pendingConfirmOk;
    private static CipherCallback pendingConfirmCb;

    @SuppressWarnings("deprecation")
    private static void confirmKeyguard(Activity act, String reason, Runnable onOk, CipherCallback cb) {
        KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
        Intent i = km != null ? km.createConfirmDeviceCredentialIntent("Kho mật khẩu Velo", reason) : null;
        if (i == null) {
            cb.onError("Máy chưa đặt khoá màn hình", false);
            return;
        }
        pendingConfirmOk = onOk;
        pendingConfirmCb = cb;
        try {
            act.startActivityForResult(i, REQ_CONFIRM);
        } catch (RuntimeException e) {
            pendingConfirmOk = null;
            pendingConfirmCb = null;
            cb.onError("Không mở được màn hình khoá", false);
        }
    }

    /** Activities that may unlock the vault forward {@code onActivityResult} here; returns true if handled. */
    public static boolean onActivityResult(int requestCode, int resultCode) {
        if (requestCode != REQ_CONFIRM) {
            return false;
        }
        Runnable ok = pendingConfirmOk;
        CipherCallback cb = pendingConfirmCb;
        pendingConfirmOk = null;
        pendingConfirmCb = null;
        if (resultCode == Activity.RESULT_OK && ok != null) {
            ok.run();
        } else if (cb != null) {
            cb.onError("Đã hủy", false);
        }
        return true;
    }
}

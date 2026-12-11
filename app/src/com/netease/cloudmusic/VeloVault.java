package com.netease.cloudmusic;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Unlocked-vault session. The DEK is only in memory while the vault is open; it is overwritten with zeros
 * when the vault locks (5 minutes without use, screen off, or explicitly).
 */
public final class VeloVault {

    private static final String TAG = "VeloVault";
    public static final long AUTO_LOCK_MS = 5L * 60L * 1000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = VeloExecutors.newThread("VeloVault", r);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        }
    });

    private static VeloVaultStore store;
    private static byte[] dek;
    private static List<VeloVaultStore.Entry> entries = Collections.emptyList();
    private static List<String[]> metaCache;
    private static boolean screenReceiverRegistered = false;

    private static final Runnable AUTO_LOCK = new Runnable() {
        @Override
        public void run() {
            lock();
        }
    };

    public interface Result<T> {
        void onResult(T value, String error);
    }

    private VeloVault() {
    }

    public static void runInBackground(Runnable r) {
        WORKER.execute(r);
    }

    public static void postMain(Runnable r) {
        MAIN.post(r);
    }

    public static boolean isSetUp(Context ctx) {
        return VeloVaultStore.exists(ctx.getFilesDir());
    }

    public static synchronized boolean isUnlocked() {
        return dek != null;
    }

    public static synchronized String getEmail(Context ctx) {
        if (store != null) {
            return store.getEmail();
        }
        try {
            return VeloVaultStore.load(ctx.getFilesDir()).getEmail();
        } catch (IOException e) {
            return "";
        }
    }

    /** Resets the 5-minute idle timer; call on every vault interaction. */
    public static void touch() {
        MAIN.removeCallbacks(AUTO_LOCK);
        if (isUnlocked()) {
            MAIN.postDelayed(AUTO_LOCK, AUTO_LOCK_MS);
        }
    }

    public static synchronized void lock() {
        VeloVaultCrypto.wipe(dek);
        dek = null;
        entries = Collections.emptyList();
        MAIN.removeCallbacks(AUTO_LOCK);
    }

    private static void ensureScreenOffLock(Context ctx) {
        if (screenReceiverRegistered) {
            return;
        }
        try {
            ctx.getApplicationContext().registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    lock();
                }
            }, new IntentFilter(Intent.ACTION_SCREEN_OFF));
            screenReceiverRegistered = true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "screen-off receiver unavailable", e);
        }
    }

    /** Takes ownership of {@code newDek}: loads and decrypts the vault, refreshes the account index. */
    static synchronized void openSession(Context ctx, byte[] newDek) throws IOException, GeneralSecurityException {
        VeloVaultStore s = VeloVaultStore.load(ctx.getFilesDir());
        List<VeloVaultStore.Entry> list = s.decryptAll(newDek);
        if (dek != null && dek != newDek) {
            VeloVaultCrypto.wipe(dek);
        }
        store = s;
        dek = newDek;
        entries = list;
        writeMetaIndex(ctx);
        ensureScreenOffLock(ctx);
        touch();
    }

    public static synchronized List<VeloVaultStore.Entry> getEntries() {
        touch();
        return new ArrayList<VeloVaultStore.Entry>(entries);
    }

    public static synchronized VeloVaultStore.Entry getEntry(String id) {
        for (VeloVaultStore.Entry e : entries) {
            if (e.id.equals(id)) {
                touch();
                return e;
            }
        }
        return null;
    }

    public static synchronized VeloVaultStore getStore() {
        return store;
    }

    static synchronized byte[] dekCopy() {
        return dek != null ? dek.clone() : null;
    }

    /** Adds or updates (same origin + username) an entry. Must be unlocked; runs file I/O on the caller. */
    public static synchronized VeloVaultStore.Entry save(Context ctx, VeloVaultStore.Entry e) throws IOException {
        if (dek == null || store == null) {
            throw new IOException("Kho đang khoá");
        }
        String id = e.id;
        for (VeloVaultStore.Entry ex : entries) {
            if (!ex.id.equals(e.id) && ex.origin.equals(e.origin) && ex.username.equals(e.username)) {
                id = ex.id;
            }
        }
        VeloVaultStore.Entry stored = store.put(dek, new VeloVaultStore.Entry(id, e.origin, e.username,
                e.password, e.note, e.updatedAt), System.currentTimeMillis());
        reloadEntries(ctx);
        return stored;
    }

    public static synchronized void delete(Context ctx, String id) throws IOException {
        if (dek == null || store == null) {
            throw new IOException("Kho đang khoá");
        }
        store.delete(dek, id, System.currentTimeMillis());
        reloadEntries(ctx);
    }

    public static synchronized int importAll(Context ctx, List<VeloVaultStore.Entry> incoming) throws IOException {
        if (dek == null || store == null) {
            throw new IOException("Kho đang khoá");
        }
        int n = 0;
        for (VeloVaultStore.Entry e : incoming) {
            boolean same = false;
            for (VeloVaultStore.Entry ex : entries) {
                if (ex.origin.equals(e.origin) && ex.username.equals(e.username) && ex.password.equals(e.password)) {
                    same = true;
                    break;
                }
            }
            if (!same) {
                save(ctx, e);
                n++;
            }
        }
        return n;
    }

    private static void reloadEntries(Context ctx) throws IOException {
        try {
            entries = store.decryptAll(dek);
        } catch (GeneralSecurityException ex) {
            throw new IOException("vault decrypt", ex);
        }
        writeMetaIndex(ctx);
        touch();
    }

    // ------------------------------------------------------------------ account index (no passwords)

    private static void writeMetaIndex(Context ctx) {
        byte[] plain = VeloVaultStore.encodeMetaIndex(entries);
        try {
            byte[] sealed = VeloVaultKeystore.sealMeta(plain);
            VeloVaultStore.writeAtomic(new File(ctx.getFilesDir(), VeloVaultKeystore.META_FILE), sealed);
            metaCache = VeloVaultStore.decodeMetaIndex(plain);
        } catch (GeneralSecurityException | IOException e) {
            VeloLog.w(TAG, "account index not written", e);
        } finally {
            VeloVaultCrypto.wipe(plain);
        }
    }

    /** {id, username} pairs saved for exactly this origin; readable while the vault is locked. */
    public static synchronized List<String[]> accountsFor(Context ctx, String origin) {
        List<String[]> out = new ArrayList<String[]>();
        if (origin == null || origin.isEmpty() || !isSetUp(ctx)) {
            return out;
        }
        if (metaCache == null) {
            try {
                File f = new File(ctx.getFilesDir(), VeloVaultKeystore.META_FILE);
                if (f.isFile()) {
                    byte[] plain = VeloVaultKeystore.openMeta(VeloVaultStore.readAll(f));
                    metaCache = VeloVaultStore.decodeMetaIndex(plain);
                    VeloVaultCrypto.wipe(plain);
                }
            } catch (GeneralSecurityException | IOException e) {
                VeloLog.w(TAG, "account index unreadable", e);
            }
        }
        if (metaCache == null) {
            VeloLog.i(TAG, "account index missing");
            return out;
        }
        for (String[] m : metaCache) {
            if (origin.equals(m[1])) {
                out.add(new String[]{m[0], m[2]});
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ unlock helpers

    /**
     * Opens the vault with the device key (fingerprint / screen lock). When that is impossible (not
     * enrolled, new fingerprint added) the vault screen is opened so the master password can be typed.
     */
    public static void unlockInteractive(final Activity act, String reason, final Result<Boolean> cb) {
        if (isUnlocked()) {
            touch();
            cb.onResult(true, null);
            return;
        }
        if (!VeloVaultKeystore.hasDeviceWrap(act)) {
            cb.onResult(false, "Hãy mở Kho mật khẩu bằng mật khẩu chính");
            VeloVaultActivity.launch(act);
            return;
        }
        VeloVaultKeystore.unlock(act, reason, new VeloVaultKeystore.UnlockCallback() {
            @Override
            public void onUnlocked(final byte[] newDek) {
                final long t0 = android.os.SystemClock.uptimeMillis();
                runInBackground(new Runnable() {
                    @Override
                    public void run() {
                        String err = null;
                        try {
                            openSession(act, newDek);
                        } catch (IOException | GeneralSecurityException e) {
                            VeloVaultCrypto.wipe(newDek);
                            err = "Không đọc được kho mật khẩu";
                        }
                        final String fErr = err;
                        VeloLog.i(TAG, "unlock after auth: " + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
                        postMain(new Runnable() {
                            @Override
                            public void run() {
                                cb.onResult(fErr == null, fErr);
                            }
                        });
                    }
                });
            }

            @Override
            public void onFailed(String message, boolean invalidated) {
                cb.onResult(false, message);
                if (invalidated) {
                    VeloVaultActivity.launch(act);
                }
            }
        });
    }
}

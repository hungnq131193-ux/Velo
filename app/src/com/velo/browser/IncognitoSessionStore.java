package com.velo.browser;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 1.2.8: incognito tabs survive leaving the app (Back, Home, swiping Velo away, the system ending
 * the process) until the user closes them.
 *
 * <p>Only the open incognito tabs (title, address, which one is active) are kept, in one file outside
 * backups, encrypted with an AES-256-GCM key held by the Android Keystore. Closing the last incognito tab
 * or "Đóng tất cả" deletes the file and the key ({@link #wipe}). History, search suggestions and tab
 * pictures are still never written in incognito ({@link BrowserStorage} refuses them).
 */
final class IncognitoSessionStore {

    private static final String TAG = "IncognitoSession";
    private static final String FILE = "velo_incog_session.bin";
    private static final String ALIAS = "velo_incog_session_v128";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final Object LOCK = new Object();
    /** Order of saves (the IO pool may run two at once: an older one must not overwrite a newer one). */
    private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong();
    /** Bumped by {@link #wipe}: saves queued before it are dropped. */
    private static final java.util.concurrent.atomic.AtomicInteger GEN = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long written;
    /** 1.2.9: whether the newest queued save keeps a session (the file may not be written yet). */
    private static volatile boolean queuedWorth;

    static final class Session {
        final List<BrowserStorage.TabState> tabs;
        final String activeId;

        Session(List<BrowserStorage.TabState> tabs, String activeId) {
            this.tabs = tabs;
            this.activeId = activeId;
        }
    }

    private IncognitoSessionStore() {
    }

    private static File file(Context ctx) {
        return new File(ctx.getNoBackupFilesDir(), FILE);
    }

    static boolean hasSession(Context ctx) {
        if (ctx == null) {
            return false;
        }
        if (SEQ.get() > written) {
            return queuedWorth; // a save is still on its way: judge by what it will write
        }
        return file(ctx).isFile();
    }

    /** Worth keeping: at least one tab that is not a blank New Tab page. */
    static boolean worthKeeping(List<BrowserStorage.TabState> tabs) {
        if (tabs == null) {
            return false;
        }
        for (BrowserStorage.TabState t : tabs) {
            if (t.url != null && !t.url.isEmpty() && !UrlClassifier.NTP_URL.equals(t.url)) {
                return true;
            }
        }
        return false;
    }

    static String encode(List<BrowserStorage.TabState> tabs, String activeId) throws JSONException {
        JSONArray arr = new JSONArray();
        for (BrowserStorage.TabState t : tabs) {
            arr.put(new JSONObject().put("id", t.id).put("t", t.title).put("u", t.url));
        }
        return new JSONObject().put("v", 1).put("a", activeId == null ? "" : activeId).put("tabs", arr).toString();
    }

    static Session decode(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        JSONArray arr = o.getJSONArray("tabs");
        List<BrowserStorage.TabState> out = new ArrayList<BrowserStorage.TabState>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.getJSONObject(i);
            String u = t.optString("u", "");
            if (!u.isEmpty()) {
                out.add(new BrowserStorage.TabState(t.optString("id", null), t.optString("t", ""), u));
            }
        }
        return new Session(out, o.optString("a", ""));
    }

    /** Writes the open incognito tabs off the UI thread (or deletes the file when nothing is worth keeping). */
    static void saveAsync(Context ctx, final List<BrowserStorage.TabState> tabs, final String activeId) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final int gen = GEN.get();
        queuedWorth = worthKeeping(tabs);
        final long seq = SEQ.incrementAndGet();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                synchronized (LOCK) {
                    if (gen != GEN.get() || seq < written) {
                        return; // wiped since, or a newer list is already on disk
                    }
                    written = seq;
                    if (!worthKeeping(tabs)) {
                        deleteFile(app);
                        return;
                    }
                    try {
                        byte[] plain = encode(tabs, activeId).getBytes(StandardCharsets.UTF_8);
                        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                        c.init(Cipher.ENCRYPT_MODE, key(true));
                        byte[] iv = c.getIV();
                        byte[] enc = c.doFinal(plain);
                        File tmp = new File(app.getNoBackupFilesDir(), FILE + ".tmp");
                        FileOutputStream out = new FileOutputStream(tmp);
                        try {
                            out.write(iv.length);
                            out.write(iv);
                            out.write(enc);
                        } finally {
                            out.close();
                        }
                        if (!tmp.renameTo(file(app))) {
                            VeloLog.w(TAG, "session file not replaced", null);
                        }
                    } catch (Exception e) {
                        VeloLog.w(TAG, "incognito session not saved", e);
                    }
                }
            }
        });
    }

    /** The kept incognito tabs, or null (none, or the key is gone). Small file: fine on the UI thread. */
    static Session load(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M || !hasSession(ctx)) {
            return null;
        }
        synchronized (LOCK) {
            try {
                byte[] all = readAll(file(ctx));
                int ivLen = all.length > 0 ? all[0] & 0xFF : 0;
                if (ivLen < 12 || all.length <= 1 + ivLen) {
                    return null;
                }
                SecretKey k = key(false);
                if (k == null) {
                    return null;
                }
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                byte[] iv = new byte[ivLen];
                System.arraycopy(all, 1, iv, 0, ivLen);
                c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, iv));
                byte[] plain = c.doFinal(all, 1 + ivLen, all.length - 1 - ivLen);
                return decode(new String(plain, StandardCharsets.UTF_8));
            } catch (Exception e) {
                VeloLog.w(TAG, "incognito session unreadable, dropped", e);
                deleteFile(ctx);
                return null;
            }
        }
    }

    /** Ends the incognito session for good: the file and its key. */
    static void wipe(Context ctx) {
        if (ctx == null) {
            return;
        }
        GEN.incrementAndGet();
        synchronized (LOCK) {
            queuedWorth = false;
            written = SEQ.get(); // saves queued before the wipe are dropped
            deleteFile(ctx);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    KeyStore ks = KeyStore.getInstance(KEYSTORE);
                    ks.load(null);
                    if (ks.containsAlias(ALIAS)) {
                        ks.deleteEntry(ALIAS);
                    }
                } catch (Exception e) {
                    VeloLog.w(TAG, "incognito key not deleted", e);
                }
            }
        }
    }

    private static void deleteFile(Context ctx) {
        File f = file(ctx);
        if (f.exists() && !f.delete()) {
            VeloLog.w(TAG, "incognito session file not deleted", null);
        }
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            return (SecretKey) ks.getKey(ALIAS, null);
        }
        if (!create) {
            return null;
        }
        KeyGenerator g = KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        g.init(new android.security.keystore.KeyGenParameterSpec.Builder(ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }

    private static byte[] readAll(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream((int) Math.min(f.length(), 1 << 20));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                b.write(buf, 0, n);
            }
            return b.toByteArray();
        } finally {
            in.close();
        }
    }
}

package com.netease.cloudmusic;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * On-disk password vault (pure Java, no Android APIs so it is unit-tested on the JVM).
 *
 * <p>Key design: a random 256-bit DEK encrypts every record with AES-256-GCM. The DEK itself is stored
 * wrapped by (a) a KEK = Argon2id(master password, 16 random bytes + normalised e-mail) and (b) a KEK
 * derived the same way from the one-time recovery code. The Android-Keystore (fingerprint) wrap lives in
 * a separate device-only file so it is never part of a backup. KDF parameters are stored in the header,
 * so stronger settings can be introduced later without breaking old vaults.</p>
 *
 * <p>File format (UTF-8 lines, tab separated, binary fields hex): {@code VELOVAULT 1}, {@code email},
 * {@code kdf argon2id m t p saltPw saltRc}, {@code wpw sealed}, {@code wrc sealed},
 * {@code e id updatedAt deleted sealed}. Writes go to a temp file that is fsync'ed and renamed, so a
 * crash mid-write leaves the previous vault intact.</p>
 */
public final class VeloVaultStore {

    public static final int FORMAT = 1;
    public static final String FILE_NAME = "velo_vault.dat";
    private static final String MAGIC = "VELOVAULT";

    public static final class Entry {
        public final String id;
        public final String origin;
        public final String username;
        public final String password;
        public final String note;
        public final long updatedAt;

        public Entry(String id, String origin, String username, String password, String note, long updatedAt) {
            this.id = id != null && !id.isEmpty() ? id : UUID.randomUUID().toString();
            this.origin = origin != null ? origin : "";
            this.username = username != null ? username : "";
            this.password = password != null ? password : "";
            this.note = note != null ? note : "";
            this.updatedAt = updatedAt;
        }

        public String displayHost() {
            String o = origin;
            int s = o.indexOf("://");
            return s >= 0 ? o.substring(s + 3) : o;
        }
    }

    /** Encrypted record as stored; merging two vaults never needs to decrypt it. */
    public static final class Record {
        public final String id;
        public final long updatedAt;
        public final boolean deleted;
        public final byte[] sealed;

        public Record(String id, long updatedAt, boolean deleted, byte[] sealed) {
            this.id = id;
            this.updatedAt = updatedAt;
            this.deleted = deleted;
            this.sealed = sealed;
        }
    }

    public static final class WrongSecretException extends Exception {
        public WrongSecretException(String msg) {
            super(msg);
        }
    }

    /** Thrown when the file exists but cannot be parsed (truncated/edited by hand). */
    public static final class CorruptVaultException extends IOException {
        public CorruptVaultException(String msg) {
            super(msg);
        }
    }

    public static final class Created {
        public final VeloVaultStore store;
        public final byte[] dek;
        public final String recoveryCode;

        Created(VeloVaultStore store, byte[] dek, String recoveryCode) {
            this.store = store;
            this.dek = dek;
            this.recoveryCode = recoveryCode;
        }
    }

    private final File file;
    private String email = "";
    private int mKiB = VeloVaultCrypto.DEFAULT_M_KIB;
    private int t = VeloVaultCrypto.DEFAULT_T;
    private int p = VeloVaultCrypto.DEFAULT_P;
    private byte[] saltPw = new byte[0];
    private byte[] saltRc = new byte[0];
    private byte[] wrapPw = new byte[0];
    private byte[] wrapRc = new byte[0];
    private final Map<String, Record> records = new LinkedHashMap<String, Record>();

    private VeloVaultStore(File file) {
        this.file = file;
    }

    public File getFile() {
        return file;
    }

    public String getEmail() {
        return email;
    }

    public int[] getKdfParams() {
        return new int[]{mKiB, t, p};
    }

    public static boolean exists(File dir) {
        return dir != null && new File(dir, FILE_NAME).isFile();
    }

    // ------------------------------------------------------------------ create / unlock

    public static Created create(File dir, String email, char[] masterPassword) throws IOException {
        return create(dir, email, masterPassword,
                VeloVaultCrypto.DEFAULT_M_KIB, VeloVaultCrypto.DEFAULT_T, VeloVaultCrypto.DEFAULT_P);
    }

    public static Created create(File dir, String email, char[] masterPassword, int mKiB, int t, int p)
            throws IOException {
        VeloVaultStore s = new VeloVaultStore(new File(dir, FILE_NAME));
        s.email = VeloVaultCrypto.normalizeEmail(email);
        s.mKiB = mKiB;
        s.t = t;
        s.p = p;
        s.saltPw = VeloVaultCrypto.randomBytes(16);
        s.saltRc = VeloVaultCrypto.randomBytes(16);
        byte[] dek = VeloVaultCrypto.randomBytes(VeloVaultCrypto.KEY_BYTES);
        String rc = VeloVaultCrypto.newRecoveryCode();
        byte[] kek = s.deriveKek(masterPassword, s.saltPw);
        char[] rcChars = rc.toCharArray();
        byte[] rck = s.deriveKek(rcChars, s.saltRc);
        VeloVaultCrypto.wipe(rcChars);
        try {
            s.wrapPw = VeloVaultCrypto.seal(kek, dek, s.aad("wpw"));
            s.wrapRc = VeloVaultCrypto.seal(rck, dek, s.aad("wrc"));
        } catch (GeneralSecurityException e) {
            throw new IOException("AES-GCM unavailable", e);
        } finally {
            VeloVaultCrypto.wipe(kek);
            VeloVaultCrypto.wipe(rck);
        }
        s.save();
        return new Created(s, dek, rc);
    }

    public static VeloVaultStore load(File dir) throws IOException {
        VeloVaultStore s = new VeloVaultStore(new File(dir, FILE_NAME));
        s.read();
        return s;
    }

    /** Derives the master-password KEK and unwraps the DEK; wrong e-mail or password fails here. */
    public byte[] unlockWithPassword(String typedEmail, char[] masterPassword) throws WrongSecretException {
        String norm = VeloVaultCrypto.normalizeEmail(typedEmail);
        byte[] kek = deriveKek(masterPassword, saltPw, norm);
        try {
            return VeloVaultCrypto.open(kek, wrapPw, aad("wpw", norm));
        } catch (GeneralSecurityException e) {
            throw new WrongSecretException("Sai email hoặc mật khẩu chính");
        } finally {
            VeloVaultCrypto.wipe(kek);
        }
    }

    public byte[] unlockWithRecoveryCode(String typedEmail, String code) throws WrongSecretException {
        String norm = VeloVaultCrypto.normalizeEmail(typedEmail);
        char[] c = VeloVaultCrypto.normalizeRecoveryCode(code).toCharArray();
        byte[] kek = deriveKek(c, saltRc, norm);
        VeloVaultCrypto.wipe(c);
        try {
            return VeloVaultCrypto.open(kek, wrapRc, aad("wrc", norm));
        } catch (GeneralSecurityException e) {
            throw new WrongSecretException("Sai email hoặc mã khôi phục");
        } finally {
            VeloVaultCrypto.wipe(kek);
        }
    }

    /** Re-wraps the DEK with a new master password (after recovery or a password change). */
    public void changeMasterPassword(byte[] dek, char[] newPassword) throws IOException {
        byte[] newSalt = VeloVaultCrypto.randomBytes(16);
        byte[] kek = deriveKek(newPassword, newSalt);
        try {
            byte[] w = VeloVaultCrypto.seal(kek, dek, aad("wpw"));
            saltPw = newSalt;
            wrapPw = w;
        } catch (GeneralSecurityException e) {
            throw new IOException("AES-GCM unavailable", e);
        } finally {
            VeloVaultCrypto.wipe(kek);
        }
        save();
    }

    private byte[] deriveKek(char[] secret, byte[] randomSalt) {
        return deriveKek(secret, randomSalt, email);
    }

    private byte[] deriveKek(char[] secret, byte[] randomSalt, String normEmail) {
        byte[] pw = VeloVaultCrypto.utf8(secret);
        byte[] em = VeloVaultCrypto.utf8(normEmail);
        byte[] salt = new byte[randomSalt.length + em.length];
        System.arraycopy(randomSalt, 0, salt, 0, randomSalt.length);
        System.arraycopy(em, 0, salt, randomSalt.length, em.length);
        try {
            return VeloVaultCrypto.argon2id(pw, salt, mKiB, t, p, VeloVaultCrypto.KEY_BYTES);
        } finally {
            VeloVaultCrypto.wipe(pw);
        }
    }

    private byte[] aad(String purpose) {
        return aad(purpose, email);
    }

    private static byte[] aad(String purpose, String normEmail) {
        return VeloVaultCrypto.utf8("velo-vault|" + FORMAT + "|" + purpose + "|" + normEmail);
    }

    private byte[] recordAad(String id, long updatedAt, boolean deleted) {
        return VeloVaultCrypto.utf8("velo-vault|" + FORMAT + "|" + email + "|" + id + "|" + updatedAt
                + "|" + (deleted ? 1 : 0));
    }

    // ------------------------------------------------------------------ records

    public List<Entry> decryptAll(byte[] dek) throws GeneralSecurityException {
        List<Entry> out = new ArrayList<Entry>();
        for (Record r : records.values()) {
            if (r.deleted) {
                continue;
            }
            out.add(decrypt(dek, r));
        }
        Collections.sort(out, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                int c = a.displayHost().compareToIgnoreCase(b.displayHost());
                return c != 0 ? c : a.username.compareToIgnoreCase(b.username);
            }
        });
        return out;
    }

    public Entry decrypt(byte[] dek, Record r) throws GeneralSecurityException {
        byte[] plain = VeloVaultCrypto.open(dek, r.sealed, recordAad(r.id, r.updatedAt, r.deleted));
        try {
            String[] f = new String(plain, StandardCharsets.UTF_8).split("\t", -1);
            if (f.length < 4) {
                throw new GeneralSecurityException("record fields");
            }
            return new Entry(r.id, unhexStr(f[0]), unhexStr(f[1]), unhexStr(f[2]), unhexStr(f[3]), r.updatedAt);
        } finally {
            VeloVaultCrypto.wipe(plain);
        }
    }

    /** Adds or replaces an entry (same id) and saves the vault. */
    public Entry put(byte[] dek, Entry e, long now) throws IOException {
        long ts = Math.max(now, e.updatedAt + 1);
        Record prev = records.get(e.id);
        if (prev != null && prev.updatedAt >= ts) {
            ts = prev.updatedAt + 1;
        }
        Entry stored = new Entry(e.id, e.origin, e.username, e.password, e.note, ts);
        String body = hexStr(stored.origin) + "\t" + hexStr(stored.username) + "\t"
                + hexStr(stored.password) + "\t" + hexStr(stored.note);
        byte[] plain = body.getBytes(StandardCharsets.UTF_8);
        try {
            records.put(stored.id, new Record(stored.id, ts, false,
                    VeloVaultCrypto.seal(dek, plain, recordAad(stored.id, ts, false))));
        } catch (GeneralSecurityException ex) {
            throw new IOException("AES-GCM unavailable", ex);
        } finally {
            VeloVaultCrypto.wipe(plain);
        }
        save();
        return stored;
    }

    /** Deletes by leaving an encrypted tombstone so a later merge does not bring the entry back. */
    public void delete(byte[] dek, String id, long now) throws IOException {
        Record prev = records.get(id);
        long ts = prev != null ? Math.max(now, prev.updatedAt + 1) : now;
        try {
            records.put(id, new Record(id, ts, true,
                    VeloVaultCrypto.seal(dek, new byte[0], recordAad(id, ts, true))));
        } catch (GeneralSecurityException ex) {
            throw new IOException("AES-GCM unavailable", ex);
        }
        save();
    }

    public List<Record> getRecords() {
        return new ArrayList<Record>(records.values());
    }

    public int liveCount() {
        int n = 0;
        for (Record r : records.values()) {
            if (!r.deleted) {
                n++;
            }
        }
        return n;
    }

    /**
     * Two-way merge by id + updatedAt (newest wins, tombstones included). Works on encrypted records only,
     * so it runs while the vault is locked. Returns the number of records taken from {@code other}.
     */
    public int mergeFrom(VeloVaultStore other) throws IOException {
        if (!email.equals(other.email)) {
            throw new IOException("Bản sao lưu thuộc tài khoản khác");
        }
        int taken = 0;
        for (Record r : other.records.values()) {
            Record mine = records.get(r.id);
            if (mine == null || r.updatedAt > mine.updatedAt) {
                records.put(r.id, r);
                taken++;
            }
        }
        if (taken > 0) {
            save();
        }
        return taken;
    }

    // ------------------------------------------------------------------ file I/O

    public void save() throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(MAGIC).append('\t').append(FORMAT).append('\n');
        sb.append("email\t").append(hexStr(email)).append('\n');
        sb.append("kdf\targon2id\t").append(mKiB).append('\t').append(t).append('\t').append(p).append('\t')
                .append(VeloVaultCrypto.hex(saltPw)).append('\t').append(VeloVaultCrypto.hex(saltRc)).append('\n');
        sb.append("wpw\t").append(VeloVaultCrypto.hex(wrapPw)).append('\n');
        sb.append("wrc\t").append(VeloVaultCrypto.hex(wrapRc)).append('\n');
        for (Record r : records.values()) {
            sb.append("e\t").append(r.id).append('\t').append(r.updatedAt).append('\t')
                    .append(r.deleted ? '1' : '0').append('\t').append(VeloVaultCrypto.hex(r.sealed)).append('\n');
        }
        writeAtomic(file, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    static void writeAtomic(File target, byte[] data) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create " + parent);
        }
        File tmp = new File(target.getPath() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
            fos.write(data);
            fos.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            if (!tmp.delete()) {
                tmp.deleteOnExit();
            }
            throw new IOException("rename failed for " + target.getName());
        }
    }

    private void read() throws IOException {
        if (!file.isFile()) {
            throw new IOException("vault missing");
        }
        boolean header = false;
        boolean kdf = false;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                String[] f = line.split("\t", -1);
                try {
                    if (!header) {
                        if (f.length < 2 || !MAGIC.equals(f[0])) {
                            throw new CorruptVaultException("not a Velo vault");
                        }
                        if (Integer.parseInt(f[1]) != FORMAT) {
                            throw new CorruptVaultException("unsupported vault format " + f[1]);
                        }
                        header = true;
                    } else if ("email".equals(f[0]) && f.length >= 2) {
                        email = unhexStr(f[1]);
                    } else if ("kdf".equals(f[0]) && f.length >= 7 && "argon2id".equals(f[1])) {
                        mKiB = Integer.parseInt(f[2]);
                        t = Integer.parseInt(f[3]);
                        p = Integer.parseInt(f[4]);
                        if (mKiB < 8 * p || t < 1 || p < 1 || mKiB > 1024 * 1024 || t > 64 || p > 16) {
                            throw new CorruptVaultException("bad kdf params");
                        }
                        saltPw = VeloVaultCrypto.unhex(f[5]);
                        saltRc = VeloVaultCrypto.unhex(f[6]);
                        kdf = true;
                    } else if ("wpw".equals(f[0]) && f.length >= 2) {
                        wrapPw = VeloVaultCrypto.unhex(f[1]);
                    } else if ("wrc".equals(f[0]) && f.length >= 2) {
                        wrapRc = VeloVaultCrypto.unhex(f[1]);
                    } else if ("e".equals(f[0]) && f.length >= 5) {
                        records.put(f[1], new Record(f[1], Long.parseLong(f[2]), "1".equals(f[3]),
                                VeloVaultCrypto.unhex(f[4])));
                    }
                } catch (IllegalArgumentException e) {
                    throw new CorruptVaultException("corrupt vault line: " + f[0]);
                }
            }
        }
        if (!header || !kdf || wrapPw.length == 0) {
            throw new CorruptVaultException("vault header incomplete");
        }
    }

    static String hexStr(String s) {
        return VeloVaultCrypto.hex(VeloVaultCrypto.utf8(s));
    }

    static String unhexStr(String h) {
        return new String(VeloVaultCrypto.unhex(h), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ origins / CSV import

    /** scheme://host[:port] in lower case (default ports dropped); empty when not http(s). */
    public static String originOf(String url) {
        if (url == null) {
            return "";
        }
        String u = url.trim();
        int s = u.indexOf("://");
        if (s <= 0) {
            return "";
        }
        String scheme = u.substring(0, s).toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            return "";
        }
        int end = u.length();
        for (int i = s + 3; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String hostPort = u.substring(s + 3, end);
        int at = hostPort.lastIndexOf('@');
        if (at >= 0) {
            hostPort = hostPort.substring(at + 1);
        }
        hostPort = hostPort.toLowerCase(Locale.ROOT);
        if (hostPort.isEmpty()) {
            return "";
        }
        if ("https".equals(scheme) && hostPort.endsWith(":443")) {
            hostPort = hostPort.substring(0, hostPort.length() - 4);
        } else if ("http".equals(scheme) && hostPort.endsWith(":80")) {
            hostPort = hostPort.substring(0, hostPort.length() - 3);
        }
        return scheme + "://" + hostPort;
    }

    /** Parses one CSV document (RFC 4180 quoting, CRLF or LF). */
    public static List<String[]> parseCsv(String text) {
        List<String[]> rows = new ArrayList<String[]>();
        if (text == null) {
            return rows;
        }
        List<String> cur = new ArrayList<String>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        int i = 0;
        if (!text.isEmpty() && text.charAt(0) == (char) 0xFEFF) {
            i = 1;
        }
        for (; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(c);
                }
                continue;
            }
            if (c == '"') {
                quoted = true;
                any = true;
            } else if (c == ',') {
                cur.add(field.toString());
                field.setLength(0);
                any = true;
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                if (any || field.length() > 0) {
                    cur.add(field.toString());
                    rows.add(cur.toArray(new String[0]));
                }
                cur = new ArrayList<String>();
                field.setLength(0);
                any = false;
            } else {
                field.append(c);
                any = true;
            }
        }
        if (any || field.length() > 0) {
            cur.add(field.toString());
            rows.add(cur.toArray(new String[0]));
        }
        return rows;
    }

    /**
     * Password CSV export (header {@code name,url,username,password[,note]}) to entries. Rows without an
     * http(s) URL or password are skipped.
     */
    public static List<Entry> entriesFromCsv(String text, long now) {
        List<String[]> rows = parseCsv(text);
        List<Entry> out = new ArrayList<Entry>();
        if (rows.isEmpty()) {
            return out;
        }
        String[] head = rows.get(0);
        int iUrl = -1, iUser = -1, iPass = -1, iNote = -1;
        for (int i = 0; i < head.length; i++) {
            String h = head[i].trim().toLowerCase(Locale.ROOT);
            if (h.equals("url") || h.equals("origin") || h.equals("website")) iUrl = i;
            else if (h.equals("username") || h.equals("login") || h.equals("user")) iUser = i;
            else if (h.equals("password")) iPass = i;
            else if (h.equals("note") || h.equals("notes")) iNote = i;
        }
        if (iUrl < 0 || iPass < 0) {
            return out;
        }
        for (int r = 1; r < rows.size(); r++) {
            String[] row = rows.get(r);
            String url = iUrl < row.length ? row[iUrl] : "";
            String pass = iPass < row.length ? row[iPass] : "";
            String origin = originOf(url);
            if (origin.isEmpty() || pass.isEmpty()) {
                continue;
            }
            out.add(new Entry(null, origin,
                    iUser >= 0 && iUser < row.length ? row[iUser] : "",
                    pass,
                    iNote >= 0 && iNote < row.length ? row[iNote] : "", now));
        }
        return out;
    }

    // ------------------------------------------------------------------ device-local metadata index

    /**
     * Origin + username list sealed with a device key that needs no user authentication, so the account
     * picker can be shown before the fingerprint prompt. Passwords are never in this index.
     */
    public static byte[] encodeMetaIndex(List<Entry> entries) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            sb.append(e.id).append('\t').append(hexStr(e.origin)).append('\t').append(hexStr(e.username)).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Returns {id, origin, username} triples. */
    public static List<String[]> decodeMetaIndex(byte[] plain) {
        List<String[]> out = new ArrayList<String[]>();
        for (String line : new String(plain, StandardCharsets.UTF_8).split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length >= 3) {
                try {
                    out.add(new String[]{f[0], unhexStr(f[1]), unhexStr(f[2])});
                } catch (IllegalArgumentException e) {
                    VeloLog.w("VeloVaultStore", "skipping damaged index line", e);
                }
            }
        }
        return out;
    }

    public static byte[] sealMetaIndex(byte[] metaKey, List<Entry> entries) throws GeneralSecurityException {
        byte[] plain = encodeMetaIndex(entries);
        try {
            return VeloVaultCrypto.seal(metaKey, plain, null);
        } finally {
            VeloVaultCrypto.wipe(plain);
        }
    }

    public static List<String[]> openMetaIndex(byte[] metaKey, byte[] sealed) throws GeneralSecurityException {
        byte[] plain = VeloVaultCrypto.open(metaKey, sealed, null);
        try {
            return decodeMetaIndex(plain);
        } finally {
            VeloVaultCrypto.wipe(plain);
        }
    }

    public static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 16L * 1024 * 1024)];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) {
                off += n;
            }
            return off == buf.length ? buf : Arrays.copyOf(buf, off);
        }
    }
}

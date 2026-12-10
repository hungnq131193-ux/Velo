package com.netease.cloudmusic;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;

/** Password vault: Argon2id / BLAKE2b / AES-GCM vectors, wrong secrets, tampering, crash safety, CSV. */
public class VeloVaultTest {

    // Small KDF cost keeps the suite fast; production uses m=19 MiB, t=2, p=1 (checked separately).
    private static final int M = 64;
    private static final int T = 1;
    private static final int P = 1;

    public static void main(String[] args) throws Exception {
        testArgon2Rfc9106Vectors();
        testBlake2bVector();
        testAesGcmVector();
        testOwaspDefaults();
        testCreateUnlockRoundTrip();
        testWrongEmailPasswordAndRecovery();
        testTamperingIsRejected();
        testCrashDuringWriteKeepsOldVault();
        testDeleteTombstoneAndMerge();
        testOriginRules();
        testCsvImport();
        testMetaIndexHasNoPasswords();
        testRecoveryCodeAndGenerator();
        System.out.println("ALL_VELO_VAULT_TESTS_PASSED");
    }

    private static byte[] fill(int n, int v) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) v);
        return b;
    }

    private static void testArgon2Rfc9106Vectors() {
        byte[] pw = fill(32, 1), salt = fill(16, 2), secret = fill(8, 3), ad = fill(12, 4);
        // RFC 9106 sections 5.1-5.3 (m=32 KiB, t=3, p=4, tag 32 bytes)
        assert VeloVaultCrypto.hex(VeloVaultCrypto.argon2(0, pw, salt, secret, ad, 32, 3, 4, 32)).equals(
                "512b391b6f1162975371d30919734294f868e3be3984f3c1a13a4db9fabe4acb") : "Argon2d";
        assert VeloVaultCrypto.hex(VeloVaultCrypto.argon2(1, pw, salt, secret, ad, 32, 3, 4, 32)).equals(
                "c814d9d1dc7f37aa13f0d77f2494bda1c8de6b016dd388d29952a4c4672b6ce8") : "Argon2i";
        assert VeloVaultCrypto.hex(VeloVaultCrypto.argon2(2, pw, salt, secret, ad, 32, 3, 4, 32)).equals(
                "0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659") : "Argon2id";
    }

    private static void testBlake2bVector() {
        // RFC 7693 Appendix A: BLAKE2b-512("abc")
        VeloVaultCrypto.Blake2b h = new VeloVaultCrypto.Blake2b(64);
        h.update("abc".getBytes(StandardCharsets.US_ASCII));
        assert VeloVaultCrypto.hex(h.digest()).equals(
                "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d1"
                        + "7d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923") : "blake2b";
    }

    private static void testAesGcmVector() throws Exception {
        // NIST GCM test case 14 (AES-256, zero key, zero IV, one zero block)
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(new byte[32], "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, new byte[12]));
        String out = VeloVaultCrypto.hex(c.doFinal(new byte[16]));
        assert out.equals("cea7403d4d606b6e074ec5d3baf39d18" + "d0d1c8a799996bf0265b98b5d48ab919") : out;

        byte[] key = VeloVaultCrypto.randomBytes(32);
        byte[] a = VeloVaultCrypto.seal(key, "x".getBytes(StandardCharsets.UTF_8), null);
        byte[] b = VeloVaultCrypto.seal(key, "x".getBytes(StandardCharsets.UTF_8), null);
        assert !Arrays.equals(Arrays.copyOf(a, 12), Arrays.copyOf(b, 12)) : "IV must be fresh per write";
        assert "x".equals(new String(VeloVaultCrypto.open(key, a, null), StandardCharsets.UTF_8));
        try {
            VeloVaultCrypto.open(key, a, "other".getBytes(StandardCharsets.UTF_8));
            assert false : "AAD mismatch must fail";
        } catch (GeneralSecurityException expected) {
            // ok
        }
    }

    private static void testOwaspDefaults() {
        assert VeloVaultCrypto.DEFAULT_M_KIB == 19456 && VeloVaultCrypto.DEFAULT_T == 2 && VeloVaultCrypto.DEFAULT_P == 1;
        long t0 = System.nanoTime();
        byte[] k = VeloVaultCrypto.argon2id("pw".getBytes(StandardCharsets.UTF_8), fill(16, 9),
                VeloVaultCrypto.DEFAULT_M_KIB, 2, 1, 32);
        long ms = (System.nanoTime() - t0) / 1000000L;
        assert k.length == 32;
        System.out.println("argon2id m=19MiB t=2 p=1 on build host: " + ms + " ms");
    }

    private static File tempDir() throws Exception {
        File d = Files.createTempDirectory("velo-vault-test").toFile();
        d.deleteOnExit();
        return d;
    }

    private static void testCreateUnlockRoundTrip() throws Exception {
        File dir = tempDir();
        VeloVaultStore.Created c = VeloVaultStore.create(dir, "  Hung@Example.COM ", "correct horse".toCharArray(), M, T, P);
        assert c.recoveryCode.length() == 24;
        c.store.put(c.dek, new VeloVaultStore.Entry(null, "https://shopee.vn", "hung", "s3cret!", "note", 0), 1000);
        c.store.put(c.dek, new VeloVaultStore.Entry(null, "https://github.com", "dev", "gh-pass", "", 0), 1001);

        String raw = new String(Files.readAllBytes(new File(dir, VeloVaultStore.FILE_NAME).toPath()), StandardCharsets.UTF_8);
        assert !raw.contains("s3cret") && !raw.contains("shopee") && !raw.contains(VeloVaultStore.hexStr("s3cret!"))
                : "vault file must not contain plaintext";

        VeloVaultStore loaded = VeloVaultStore.load(dir);
        assert loaded.getEmail().equals("hung@example.com");
        assert Arrays.equals(loaded.getKdfParams(), new int[]{M, T, P});
        byte[] dek = loaded.unlockWithPassword("hung@example.com", "correct horse".toCharArray());
        assert Arrays.equals(dek, c.dek);
        List<VeloVaultStore.Entry> all = loaded.decryptAll(dek);
        assert all.size() == 2 : all.size();
        assert all.get(0).origin.equals("https://github.com") && all.get(1).password.equals("s3cret!");

        // recovery code (formatted with dashes / lower case) unlocks too, then a new master password works
        byte[] dek2 = loaded.unlockWithRecoveryCode("HUNG@example.com",
                VeloVaultCrypto.formatRecoveryCode(c.recoveryCode).toLowerCase());
        assert Arrays.equals(dek2, c.dek);
        loaded.changeMasterPassword(dek2, "new master pw".toCharArray());
        VeloVaultStore again = VeloVaultStore.load(dir);
        assert Arrays.equals(again.unlockWithPassword("hung@example.com", "new master pw".toCharArray()), c.dek);
        try {
            again.unlockWithPassword("hung@example.com", "correct horse".toCharArray());
            assert false : "old master password must stop working";
        } catch (VeloVaultStore.WrongSecretException expected) {
            // ok
        }
    }

    private static void testWrongEmailPasswordAndRecovery() throws Exception {
        File dir = tempDir();
        VeloVaultStore.create(dir, "a@b.vn", "password-123".toCharArray(), M, T, P);
        VeloVaultStore s = VeloVaultStore.load(dir);
        String[][] bad = {{"x@b.vn", "password-123"}, {"a@b.vn", "password-124"}, {"", ""}};
        for (String[] b : bad) {
            try {
                s.unlockWithPassword(b[0], b[1].toCharArray());
                assert false : "must reject " + b[0];
            } catch (VeloVaultStore.WrongSecretException expected) {
                assert expected.getMessage().contains("Sai");
            }
        }
        try {
            s.unlockWithRecoveryCode("a@b.vn", "AAAABBBBCCCCDDDDEEEEFFFF");
            assert false;
        } catch (VeloVaultStore.WrongSecretException expected) {
            // ok
        }
    }

    private static void testTamperingIsRejected() throws Exception {
        File dir = tempDir();
        VeloVaultStore.Created c = VeloVaultStore.create(dir, "a@b.vn", "password-123".toCharArray(), M, T, P);
        c.store.put(c.dek, new VeloVaultStore.Entry("id1", "https://a.vn", "u", "p", "", 0), 5);
        File f = new File(dir, VeloVaultStore.FILE_NAME);
        String txt = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);

        // flip one hex digit inside the record ciphertext
        int eLine = txt.indexOf("\ne\t");
        int pos = txt.length() - 10;
        assert pos > eLine;
        char ch = txt.charAt(pos);
        String flipped = txt.substring(0, pos) + (ch == '0' ? '1' : '0') + txt.substring(pos + 1);
        Files.write(f.toPath(), flipped.getBytes(StandardCharsets.UTF_8));
        VeloVaultStore s = VeloVaultStore.load(dir);
        byte[] dek = s.unlockWithPassword("a@b.vn", "password-123".toCharArray());
        try {
            s.decryptAll(dek);
            assert false : "modified record must fail authentication";
        } catch (GeneralSecurityException expected) {
            // ok
        }

        // a record's timestamp is bound by AAD too (no silent rollback / resurrect)
        String moved = txt.replace("\tid1\t", "\tid1x\t");
        Files.write(f.toPath(), moved.getBytes(StandardCharsets.UTF_8));
        VeloVaultStore s2 = VeloVaultStore.load(dir);
        try {
            s2.decryptAll(s2.unlockWithPassword("a@b.vn", "password-123".toCharArray()));
            assert false : "renamed record id must fail";
        } catch (GeneralSecurityException expected) {
            // ok
        }

        // flip a byte inside the wrapped DEK
        String wpwFlip = txt.replaceFirst("\nwpw\t(.)", "\nwpw\t" + (txt.charAt(txt.indexOf("\nwpw\t") + 5) == 'a' ? "b" : "a"));
        Files.write(f.toPath(), wpwFlip.getBytes(StandardCharsets.UTF_8));
        try {
            VeloVaultStore.load(dir).unlockWithPassword("a@b.vn", "password-123".toCharArray());
            assert false : "tampered DEK wrap must fail";
        } catch (VeloVaultStore.WrongSecretException expected) {
            // ok
        }

        // truncated / garbage file -> controlled exception, never a crash
        Files.write(f.toPath(), "garbage".getBytes(StandardCharsets.UTF_8));
        try {
            VeloVaultStore.load(dir);
            assert false;
        } catch (VeloVaultStore.CorruptVaultException expected) {
            // ok
        }
        Files.write(f.toPath(), txt.substring(0, 40).getBytes(StandardCharsets.UTF_8));
        try {
            VeloVaultStore.load(dir);
            assert false;
        } catch (java.io.IOException expected) {
            // ok
        }
    }

    private static void testCrashDuringWriteKeepsOldVault() throws Exception {
        File dir = tempDir();
        VeloVaultStore.Created c = VeloVaultStore.create(dir, "a@b.vn", "password-123".toCharArray(), M, T, P);
        c.store.put(c.dek, new VeloVaultStore.Entry("k", "https://a.vn", "u", "p1", "", 0), 5);
        File f = new File(dir, VeloVaultStore.FILE_NAME);
        byte[] before = Files.readAllBytes(f.toPath());
        // simulate the app being killed after writing half of the temp file: the rename never happened
        File tmp = new File(f.getPath() + ".tmp");
        try (RandomAccessFile raf = new RandomAccessFile(tmp, "rw")) {
            raf.write(before, 0, before.length / 2);
        }
        VeloVaultStore s = VeloVaultStore.load(dir);
        byte[] dek = s.unlockWithPassword("a@b.vn", "password-123".toCharArray());
        assert s.decryptAll(dek).get(0).password.equals("p1");
        // the next successful save replaces the stale temp file
        s.put(dek, new VeloVaultStore.Entry("k", "https://a.vn", "u", "p2", "", 6), 7);
        assert VeloVaultStore.load(dir).decryptAll(dek).get(0).password.equals("p2");
        assert !tmp.exists();
    }

    private static void testDeleteTombstoneAndMerge() throws Exception {
        File d1 = tempDir();
        VeloVaultStore.Created c = VeloVaultStore.create(d1, "a@b.vn", "password-123".toCharArray(), M, T, P);
        c.store.put(c.dek, new VeloVaultStore.Entry("x", "https://a.vn", "u", "p", "", 0), 10);
        c.store.put(c.dek, new VeloVaultStore.Entry("y", "https://b.vn", "u", "p", "", 0), 10);
        // copy = "other phone"
        File d2 = tempDir();
        Files.copy(new File(d1, VeloVaultStore.FILE_NAME).toPath(), new File(d2, VeloVaultStore.FILE_NAME).toPath());
        VeloVaultStore other = VeloVaultStore.load(d2);
        other.delete(c.dek, "x", 20);
        other.put(c.dek, new VeloVaultStore.Entry("y", "https://b.vn", "u", "p-new", "", 11), 21);
        c.store.put(c.dek, new VeloVaultStore.Entry("z", "https://c.vn", "u", "p", "", 0), 22);

        assert c.store.mergeFrom(other) == 2;
        List<VeloVaultStore.Entry> all = VeloVaultStore.load(d1).decryptAll(c.dek);
        assert all.size() == 2 : all.size();
        assert all.get(0).id.equals("y") && all.get(0).password.equals("p-new");
        assert all.get(1).id.equals("z");
        assert other.mergeFrom(c.store) == 1; // z flows back
        assert other.liveCount() == 2;

        File d3 = tempDir();
        VeloVaultStore.Created foreign = VeloVaultStore.create(d3, "someone@else.vn", "password-123".toCharArray(), M, T, P);
        try {
            c.store.mergeFrom(foreign.store);
            assert false;
        } catch (java.io.IOException expected) {
            assert expected.getMessage().contains("tài khoản khác");
        }
    }

    private static void testOriginRules() {
        assert VeloVaultStore.originOf("https://Shopee.vn/buyer/login?next=1").equals("https://shopee.vn");
        assert VeloVaultStore.originOf("https://a.vn:443/x").equals("https://a.vn");
        assert VeloVaultStore.originOf("https://a.vn:8443/x").equals("https://a.vn:8443");
        assert VeloVaultStore.originOf("http://a.vn/").equals("http://a.vn");
        assert VeloVaultStore.originOf("https://user:pw@a.vn/").equals("https://a.vn");
        assert VeloVaultStore.originOf("javascript:alert(1)").isEmpty();
        assert VeloVaultStore.originOf("file:///sdcard/x").isEmpty();
        assert !VeloVaultStore.originOf("https://a.vn.evil.com").equals(VeloVaultStore.originOf("https://a.vn"));
        assert VeloPasswordBridge.canFill("https://a.vn", "https://a.vn/login", true);
        assert !VeloPasswordBridge.canFill("https://a.vn", "http://a.vn/login", true) : "no fill on HTTP";
        assert !VeloPasswordBridge.canFill("https://a.vn", "https://a.vn:8443/login", true) : "port must match";
        assert !VeloPasswordBridge.canFill("https://a.vn", "https://b.a.vn/login", true) : "host must match";
        assert !VeloPasswordBridge.canFill("https://a.vn", "https://a.vn/login", false) : "main frame only";
        assert VeloPasswordBridge.canOfferSave("https://a.vn/login", false);
        assert !VeloPasswordBridge.canOfferSave("http://a.vn/login", false);
        assert !VeloPasswordBridge.canOfferSave("https://a.vn/login", true) : "never in incognito";
    }

    private static void testCsvImport() {
        String csv = "\uFEFFname,url,username,password,note\r\n"
                + "shopee.vn,https://shopee.vn/buyer/login,hung,\"p,w\"\"1\",\"multi\nline\"\r\n"
                + "bad,ftp://x,u,p,\n"
                + "nopass,https://a.vn,u,,\n"
                + "gh,https://github.com/login,dev,ghp,\n";
        List<VeloVaultStore.Entry> es = VeloVaultStore.entriesFromCsv(csv, 99);
        assert es.size() == 2 : es.size();
        assert es.get(0).origin.equals("https://shopee.vn") && es.get(0).password.equals("p,w\"1")
                && es.get(0).note.equals("multi\nline") && es.get(0).username.equals("hung");
        assert es.get(1).origin.equals("https://github.com");
        assert VeloVaultStore.entriesFromCsv("a,b\n1,2\n", 1).isEmpty();
    }

    private static void testMetaIndexHasNoPasswords() throws Exception {
        byte[] metaKey = VeloVaultCrypto.randomBytes(32);
        List<VeloVaultStore.Entry> es = Arrays.asList(
                new VeloVaultStore.Entry("1", "https://a.vn", "user\tname", "TOPSECRET", "n", 1));
        byte[] sealed = VeloVaultStore.sealMetaIndex(metaKey, es);
        List<String[]> back = VeloVaultStore.openMetaIndex(metaKey, sealed);
        assert back.size() == 1 && back.get(0)[1].equals("https://a.vn") && back.get(0)[2].equals("user\tname");
        for (String[] r : back) {
            for (String f : r) {
                assert !f.contains("TOPSECRET");
            }
        }
    }

    private static void testRecoveryCodeAndGenerator() {
        String rc = VeloVaultCrypto.newRecoveryCode();
        assert rc.length() == 24;
        for (char ch : rc.toCharArray()) {
            assert VeloVaultCrypto.RECOVERY_ALPHABET.indexOf(ch) >= 0;
        }
        String f = VeloVaultCrypto.formatRecoveryCode(rc);
        assert f.length() == 29 && f.charAt(4) == '-';
        assert VeloVaultCrypto.normalizeRecoveryCode(f.toLowerCase()).equals(rc);
        for (int i = 0; i < 50; i++) {
            String p = VeloVaultCrypto.generatePassword(16);
            assert p.length() == 16;
            assert p.matches(".*[a-z].*") && p.matches(".*[A-Z].*") && p.matches(".*[0-9].*")
                    && p.matches(".*[!@#$%^&*\\-_=+?].*") : p;
        }
        assert !VeloVaultCrypto.generatePassword(20).equals(VeloVaultCrypto.generatePassword(20));
    }
}

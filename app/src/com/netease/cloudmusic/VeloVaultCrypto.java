package com.netease.cloudmusic;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Password vault cryptography without third-party libraries.
 *
 * <ul>
 *   <li>AES-256-GCM (platform {@link Cipher}), fresh 12-byte IV for every encryption, 128-bit tag.</li>
 *   <li>Argon2id (RFC 9106, version 0x13) in pure Java, incl. BLAKE2b (RFC 7693) and the variable-length
 *       hash H'. Verified against the RFC 9106 test vector in the unit tests.</li>
 * </ul>
 */
public final class VeloVaultCrypto {

    public static final int KEY_BYTES = 32;
    public static final int IV_BYTES = 12;
    public static final int TAG_BITS = 128;
    /** OWASP minimum for Argon2id: m = 19 MiB, t = 2, p = 1. */
    public static final int DEFAULT_M_KIB = 19 * 1024;
    public static final int DEFAULT_T = 2;
    public static final int DEFAULT_P = 1;

    private static final SecureRandom RNG = new SecureRandom();

    private VeloVaultCrypto() {
    }

    // ------------------------------------------------------------------ random / helpers

    public static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    public static void wipe(byte[] b) {
        if (b != null) {
            Arrays.fill(b, (byte) 0);
        }
    }

    public static void wipe(char[] c) {
        if (c != null) {
            Arrays.fill(c, '\0');
        }
    }

    /** Lower-case, trimmed e-mail; the same account always yields the same salt suffix. */
    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    public static byte[] utf8(String s) {
        return (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
    }

    /** UTF-8 bytes of a char[] password without creating an immutable String copy. */
    public static byte[] utf8(char[] chars) {
        java.nio.ByteBuffer bb = StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars));
        byte[] out = new byte[bb.remaining()];
        bb.get(out);
        if (bb.hasArray()) {
            Arrays.fill(bb.array(), (byte) 0);
        }
        return out;
    }

    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        int d = 0;
        for (int i = 0; i < a.length; i++) {
            d |= a[i] ^ b[i];
        }
        return d == 0;
    }

    // ------------------------------------------------------------------ AES-256-GCM

    /** Encrypts with a new random IV; returns IV || ciphertext || tag. */
    public static byte[] seal(byte[] key, byte[] plain, byte[] aad) throws GeneralSecurityException {
        return seal(new SecretKeySpec(key, "AES"), plain, aad);
    }

    public static byte[] seal(SecretKey key, byte[] plain, byte[] aad) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] iv;
        if (key instanceof SecretKeySpec) {
            iv = randomBytes(IV_BYTES);
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        } else {
            // Android Keystore keys refuse caller IVs (randomized encryption): the key store picks one.
            c.init(Cipher.ENCRYPT_MODE, key);
            iv = c.getIV();
            if (iv == null || iv.length != IV_BYTES) {
                throw new GeneralSecurityException("unexpected GCM IV length");
            }
        }
        if (aad != null) {
            c.updateAAD(aad);
        }
        byte[] ct = c.doFinal(plain);
        byte[] out = new byte[IV_BYTES + ct.length];
        System.arraycopy(iv, 0, out, 0, IV_BYTES);
        System.arraycopy(ct, 0, out, IV_BYTES, ct.length);
        return out;
    }

    /** Opens IV || ciphertext || tag; throws {@link GeneralSecurityException} on any tampering. */
    public static byte[] open(byte[] key, byte[] sealed, byte[] aad) throws GeneralSecurityException {
        return open(new SecretKeySpec(key, "AES"), sealed, aad);
    }

    public static byte[] open(SecretKey key, byte[] sealed, byte[] aad) throws GeneralSecurityException {
        if (sealed == null || sealed.length < IV_BYTES + TAG_BITS / 8) {
            throw new GeneralSecurityException("sealed blob too short");
        }
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES));
        if (aad != null) {
            c.updateAAD(aad);
        }
        return c.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
    }

    // ------------------------------------------------------------------ Argon2id

    /** Argon2id with the given cost parameters (memory in KiB). */
    public static byte[] argon2id(byte[] password, byte[] salt, int mKiB, int t, int p, int outLen) {
        return argon2(2, password, salt, null, null, mKiB, t, p, outLen);
    }

    /**
     * Full Argon2 (version 0x13). {@code type}: 0 = Argon2d, 1 = Argon2i, 2 = Argon2id.
     * Lanes are processed one after another inside each slice, which gives the same result as the
     * parallel reference implementation.
     */
    public static byte[] argon2(int type, byte[] password, byte[] salt, byte[] secret, byte[] ad,
                                int mKiB, int t, int p, int outLen) {
        if (p < 1 || t < 1 || outLen < 4 || mKiB < 8 * p) {
            throw new IllegalArgumentException("bad Argon2 parameters");
        }
        byte[] pw = password != null ? password : new byte[0];
        byte[] s = salt != null ? salt : new byte[0];
        byte[] k = secret != null ? secret : new byte[0];
        byte[] x = ad != null ? ad : new byte[0];

        Blake2b h = new Blake2b(64);
        h.update(le32(p));
        h.update(le32(outLen));
        h.update(le32(mKiB));
        h.update(le32(t));
        h.update(le32(0x13));
        h.update(le32(type));
        h.update(le32(pw.length));
        h.update(pw);
        h.update(le32(s.length));
        h.update(s);
        h.update(le32(k.length));
        h.update(k);
        h.update(le32(x.length));
        h.update(x);
        byte[] h0 = h.digest();

        int memBlocks = 4 * p * (mKiB / (4 * p));
        int laneLen = memBlocks / p;
        int segLen = laneLen / 4;
        long[] mem = new long[memBlocks * 128];

        byte[] seed = new byte[72];
        System.arraycopy(h0, 0, seed, 0, 64);
        for (int lane = 0; lane < p; lane++) {
            for (int j = 0; j < 2; j++) {
                writeLe32(seed, 64, j);
                writeLe32(seed, 68, lane);
                byte[] blk = hPrime(seed, 1024);
                int base = (lane * laneLen + j) * 128;
                for (int w = 0; w < 128; w++) {
                    mem[base + w] = readLe64(blk, w * 8);
                }
                wipe(blk);
            }
        }
        wipe(seed);
        wipe(h0);

        long[] r = new long[128];
        long[] tmp = new long[128];
        long[] addr = new long[128];
        long[] input = new long[128];
        long[] zero = new long[128];
        for (int pass = 0; pass < t; pass++) {
            for (int slice = 0; slice < 4; slice++) {
                for (int lane = 0; lane < p; lane++) {
                    boolean dataIndependent = type == 1 || (type == 2 && pass == 0 && slice < 2);
                    if (dataIndependent) {
                        Arrays.fill(input, 0L);
                        input[0] = pass;
                        input[1] = lane;
                        input[2] = slice;
                        input[3] = memBlocks;
                        input[4] = t;
                        input[5] = type;
                    }
                    int start = 0;
                    if (pass == 0 && slice == 0) {
                        start = 2;
                        if (dataIndependent) {
                            nextAddresses(addr, input, zero, r, tmp);
                        }
                    }
                    int curr = lane * laneLen + slice * segLen + start;
                    int prev = (curr % laneLen == 0) ? curr + laneLen - 1 : curr - 1;
                    for (int i = start; i < segLen; i++, curr++, prev++) {
                        if (curr % laneLen == 1) {
                            prev = curr - 1;
                        }
                        long rand;
                        if (dataIndependent) {
                            if (i % 128 == 0) {
                                nextAddresses(addr, input, zero, r, tmp);
                            }
                            rand = addr[i % 128];
                        } else {
                            rand = mem[prev * 128];
                        }
                        int refLane = (int) ((rand >>> 32) % p);
                        if (pass == 0 && slice == 0) {
                            refLane = lane;
                        }
                        int refIndex = indexAlpha(pass, slice, i, segLen, laneLen,
                                rand & 0xFFFFFFFFL, refLane == lane);
                        fillBlock(mem, prev * 128, mem, (refLane * laneLen + refIndex) * 128,
                                mem, curr * 128, pass != 0, r, tmp);
                    }
                }
            }
        }

        long[] c = new long[128];
        for (int lane = 0; lane < p; lane++) {
            int base = (lane * laneLen + laneLen - 1) * 128;
            for (int w = 0; w < 128; w++) {
                c[w] ^= mem[base + w];
            }
        }
        Arrays.fill(mem, 0L);
        byte[] cb = new byte[1024];
        for (int w = 0; w < 128; w++) {
            writeLe64(cb, w * 8, c[w]);
        }
        byte[] tag = hPrime(cb, outLen);
        wipe(cb);
        return tag;
    }

    private static int indexAlpha(int pass, int slice, int index, int segLen, int laneLen,
                                  long pseudoRand, boolean sameLane) {
        long area;
        if (pass == 0) {
            if (slice == 0) {
                area = index - 1;
            } else if (sameLane) {
                area = (long) slice * segLen + index - 1;
            } else {
                area = (long) slice * segLen + (index == 0 ? -1 : 0);
            }
        } else {
            if (sameLane) {
                area = (long) laneLen - segLen + index - 1;
            } else {
                area = (long) laneLen - segLen + (index == 0 ? -1 : 0);
            }
        }
        long rel = (pseudoRand * pseudoRand) >>> 32;
        rel = area - 1 - ((area * rel) >>> 32);
        long startPos = 0;
        if (pass != 0) {
            startPos = (slice == 3) ? 0 : (long) (slice + 1) * segLen;
        }
        return (int) ((startPos + rel) % laneLen);
    }

    private static void nextAddresses(long[] addr, long[] input, long[] zero, long[] r, long[] tmp) {
        input[6]++;
        fillBlock(zero, 0, input, 0, addr, 0, false, r, tmp);
        fillBlock(zero, 0, addr, 0, addr, 0, false, r, tmp);
    }

    /** next = G(prev, ref) (XORed into next when {@code withXor}). */
    private static void fillBlock(long[] prevA, int prevOff, long[] refA, int refOff,
                                  long[] nextA, int nextOff, boolean withXor, long[] r, long[] tmp) {
        for (int i = 0; i < 128; i++) {
            r[i] = prevA[prevOff + i] ^ refA[refOff + i];
            tmp[i] = withXor ? r[i] ^ nextA[nextOff + i] : r[i];
        }
        for (int i = 0; i < 8; i++) {
            int b = 16 * i;
            blamkaRound(r, b, b + 1, b + 2, b + 3, b + 4, b + 5, b + 6, b + 7,
                    b + 8, b + 9, b + 10, b + 11, b + 12, b + 13, b + 14, b + 15);
        }
        for (int i = 0; i < 8; i++) {
            int b = 2 * i;
            blamkaRound(r, b, b + 1, b + 16, b + 17, b + 32, b + 33, b + 48, b + 49,
                    b + 64, b + 65, b + 80, b + 81, b + 96, b + 97, b + 112, b + 113);
        }
        for (int i = 0; i < 128; i++) {
            nextA[nextOff + i] = tmp[i] ^ r[i];
        }
    }

    private static void blamkaRound(long[] v, int i0, int i1, int i2, int i3, int i4, int i5, int i6, int i7,
                                    int i8, int i9, int i10, int i11, int i12, int i13, int i14, int i15) {
        gb(v, i0, i4, i8, i12);
        gb(v, i1, i5, i9, i13);
        gb(v, i2, i6, i10, i14);
        gb(v, i3, i7, i11, i15);
        gb(v, i0, i5, i10, i15);
        gb(v, i1, i6, i11, i12);
        gb(v, i2, i7, i8, i13);
        gb(v, i3, i4, i9, i14);
    }

    private static void gb(long[] v, int a, int b, int c, int d) {
        long va = v[a], vb = v[b], vc = v[c], vd = v[d];
        va = va + vb + 2L * (va & 0xFFFFFFFFL) * (vb & 0xFFFFFFFFL);
        vd = Long.rotateRight(vd ^ va, 32);
        vc = vc + vd + 2L * (vc & 0xFFFFFFFFL) * (vd & 0xFFFFFFFFL);
        vb = Long.rotateRight(vb ^ vc, 24);
        va = va + vb + 2L * (va & 0xFFFFFFFFL) * (vb & 0xFFFFFFFFL);
        vd = Long.rotateRight(vd ^ va, 16);
        vc = vc + vd + 2L * (vc & 0xFFFFFFFFL) * (vd & 0xFFFFFFFFL);
        vb = Long.rotateRight(vb ^ vc, 63);
        v[a] = va;
        v[b] = vb;
        v[c] = vc;
        v[d] = vd;
    }

    /** Variable-length hash H' from RFC 9106 section 3.3. */
    static byte[] hPrime(byte[] in, int outLen) {
        if (outLen <= 64) {
            Blake2b h = new Blake2b(outLen);
            h.update(le32(outLen));
            h.update(in);
            return h.digest();
        }
        byte[] out = new byte[outLen];
        int r = (outLen + 31) / 32 - 2;
        Blake2b h = new Blake2b(64);
        h.update(le32(outLen));
        h.update(in);
        byte[] v = h.digest();
        System.arraycopy(v, 0, out, 0, 32);
        int pos = 32;
        for (int i = 2; i <= r; i++) {
            Blake2b hi = new Blake2b(64);
            hi.update(v);
            v = hi.digest();
            System.arraycopy(v, 0, out, pos, 32);
            pos += 32;
        }
        Blake2b last = new Blake2b(outLen - 32 * r);
        last.update(v);
        byte[] lv = last.digest();
        System.arraycopy(lv, 0, out, pos, lv.length);
        return out;
    }

    private static byte[] le32(int v) {
        byte[] b = new byte[4];
        writeLe32(b, 0, v);
        return b;
    }

    private static void writeLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    private static void writeLe64(byte[] b, int off, long v) {
        for (int i = 0; i < 8; i++) {
            b[off + i] = (byte) (v >>> (8 * i));
        }
    }

    private static long readLe64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xFFL);
        }
        return v;
    }

    // ------------------------------------------------------------------ BLAKE2b (RFC 7693), unkeyed

    static final class Blake2b {
        private static final long[] IV = {
                0x6a09e667f3bcc908L, 0xbb67ae8584caa73bL, 0x3c6ef372fe94f82bL, 0xa54ff53a5f1d36f1L,
                0x510e527fade682d1L, 0x9b05688c2b3e6c1fL, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L
        };
        private static final byte[][] SIGMA = {
                {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
                {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3},
                {11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4},
                {7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8},
                {9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13},
                {2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9},
                {12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11},
                {13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10},
                {6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5},
                {10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0}
        };

        private final long[] h = new long[8];
        private final byte[] buf = new byte[128];
        private final long[] m = new long[16];
        private final long[] v = new long[16];
        private int bufLen = 0;
        private long counter = 0;
        private final int outLen;

        Blake2b(int outLen) {
            if (outLen < 1 || outLen > 64) {
                throw new IllegalArgumentException("BLAKE2b output 1..64");
            }
            this.outLen = outLen;
            System.arraycopy(IV, 0, h, 0, 8);
            h[0] ^= 0x01010000L ^ outLen;
        }

        void update(byte[] data) {
            update(data, 0, data.length);
        }

        void update(byte[] data, int off, int len) {
            while (len > 0) {
                if (bufLen == 128) {
                    counter += 128;
                    compress(false);
                    bufLen = 0;
                }
                int n = Math.min(128 - bufLen, len);
                System.arraycopy(data, off, buf, bufLen, n);
                bufLen += n;
                off += n;
                len -= n;
            }
        }

        byte[] digest() {
            counter += bufLen;
            Arrays.fill(buf, bufLen, 128, (byte) 0);
            compress(true);
            byte[] full = new byte[64];
            for (int i = 0; i < 8; i++) {
                writeLe64(full, i * 8, h[i]);
            }
            byte[] out = Arrays.copyOf(full, outLen);
            wipe(full);
            wipe(buf);
            return out;
        }

        private void compress(boolean last) {
            for (int i = 0; i < 16; i++) {
                m[i] = readLe64(buf, i * 8);
            }
            System.arraycopy(h, 0, v, 0, 8);
            System.arraycopy(IV, 0, v, 8, 8);
            v[12] ^= counter;
            if (last) {
                v[14] = ~v[14];
            }
            for (int round = 0; round < 12; round++) {
                byte[] s = SIGMA[round % 10];
                g(0, 4, 8, 12, m[s[0]], m[s[1]]);
                g(1, 5, 9, 13, m[s[2]], m[s[3]]);
                g(2, 6, 10, 14, m[s[4]], m[s[5]]);
                g(3, 7, 11, 15, m[s[6]], m[s[7]]);
                g(0, 5, 10, 15, m[s[8]], m[s[9]]);
                g(1, 6, 11, 12, m[s[10]], m[s[11]]);
                g(2, 7, 8, 13, m[s[12]], m[s[13]]);
                g(3, 4, 9, 14, m[s[14]], m[s[15]]);
            }
            for (int i = 0; i < 8; i++) {
                h[i] ^= v[i] ^ v[i + 8];
            }
        }

        private void g(int a, int b, int c, int d, long x, long y) {
            v[a] = v[a] + v[b] + x;
            v[d] = Long.rotateRight(v[d] ^ v[a], 32);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 24);
            v[a] = v[a] + v[b] + y;
            v[d] = Long.rotateRight(v[d] ^ v[a], 16);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 63);
        }
    }

    // ------------------------------------------------------------------ encoding

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public static String hex(byte[] b) {
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            out[2 * i] = HEX[(b[i] >>> 4) & 0xF];
            out[2 * i + 1] = HEX[b[i] & 0xF];
        }
        return new String(out);
    }

    public static byte[] unhex(String s) {
        if (s == null || (s.length() & 1) != 0) {
            throw new IllegalArgumentException("hex");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16);
            int lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("hex");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** Recovery code alphabet without look-alike characters (no 0/O, 1/I/L). */
    public static final String RECOVERY_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

    public static String newRecoveryCode() {
        StringBuilder sb = new StringBuilder(24);
        for (int i = 0; i < 24; i++) {
            sb.append(RECOVERY_ALPHABET.charAt(RNG.nextInt(RECOVERY_ALPHABET.length())));
        }
        return sb.toString();
    }

    /** Upper-cases and drops spaces/dashes so "abcd-efgh ..." is accepted. */
    public static String normalizeRecoveryCode(String code) {
        if (code == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < code.length(); i++) {
            char ch = Character.toUpperCase(code.charAt(i));
            if (ch == ' ' || ch == '-') {
                continue;
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    public static String formatRecoveryCode(String code) {
        String c = normalizeRecoveryCode(code);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < c.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(c.charAt(i));
        }
        return sb.toString();
    }

    private static final String GEN_LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String GEN_UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String GEN_DIGIT = "23456789";
    private static final String GEN_SYMBOL = "!@#$%^&*-_=+?";

    /** Strong random password with at least one of each character class. */
    public static String generatePassword(int length) {
        int n = Math.max(8, Math.min(64, length));
        String all = GEN_LOWER + GEN_UPPER + GEN_DIGIT + GEN_SYMBOL;
        char[] out = new char[n];
        out[0] = GEN_LOWER.charAt(RNG.nextInt(GEN_LOWER.length()));
        out[1] = GEN_UPPER.charAt(RNG.nextInt(GEN_UPPER.length()));
        out[2] = GEN_DIGIT.charAt(RNG.nextInt(GEN_DIGIT.length()));
        out[3] = GEN_SYMBOL.charAt(RNG.nextInt(GEN_SYMBOL.length()));
        for (int i = 4; i < n; i++) {
            out[i] = all.charAt(RNG.nextInt(all.length()));
        }
        for (int i = n - 1; i > 0; i--) {
            int j = RNG.nextInt(i + 1);
            char t = out[i];
            out[i] = out[j];
            out[j] = t;
        }
        return new String(out);
    }
}

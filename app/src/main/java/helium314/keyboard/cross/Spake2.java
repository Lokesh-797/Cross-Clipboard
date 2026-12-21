// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java RFC 9382 SPAKE2 over NIST P-256 (secp256r1).
 * Zero external dependencies; works on Android API 21+ and standard JDK 17+.
 * Defeats offline dictionary / brute-force attacks against 6-digit pairing PINs.
 */
public final class Spake2 {
    private static final BigInteger P = new BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16);
    private static final BigInteger A = P.subtract(BigInteger.valueOf(3));
    private static final BigInteger B = new BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16);
    private static final BigInteger N = new BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16);
    private static final BigInteger GX = new BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16);
    private static final BigInteger GY = new BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16);
    // RFC 9382 P-256 generator points M and N
    private static final BigInteger MX = new BigInteger("886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f", 16);
    private static final BigInteger MY = new BigInteger("5ff355163e43ce224e0b0e65ff02ac8e5c7be09419c785e0ca547d55a12e2d20", 16);
    private static final BigInteger NX = new BigInteger("d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292949", 16);
    private static final BigInteger NY = new BigInteger("71820c05636a089525cf8ebd7c96bdf95921d6b7c8ad2ab2a8c32db99f32a6b9", 16);

    private static final byte[] ID_A = "crossclip-client".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ID_B = "crossclip-host".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SALT = "crossclip-spake2-v1".getBytes(StandardCharsets.UTF_8);
    private static final SecureRandom RNG = new SecureRandom();

    public static final class Point {
        final BigInteger x, y;
        final boolean inf;
        static final Point INF = new Point(null, null, true);
        Point(BigInteger x, BigInteger y, boolean inf) { this.x = x; this.y = y; this.inf = inf; }
        Point(BigInteger x, BigInteger y) { this(x, y, false); }

        public byte[] encode() {
            byte[] out = new byte[65];
            out[0] = 0x04;
            System.arraycopy(toFixed32(x), 0, out, 1, 32);
            System.arraycopy(toFixed32(y), 0, out, 33, 32);
            return out;
        }

        public static Point decode(byte[] data, int off) {
            if (data == null || data.length - off < 65 || data[off] != 0x04) return null;
            BigInteger x = new BigInteger(1, Arrays.copyOfRange(data, off + 1, off + 33));
            BigInteger y = new BigInteger(1, Arrays.copyOfRange(data, off + 33, off + 65));
            if (x.signum() < 0 || x.compareTo(P) >= 0 || y.signum() < 0 || y.compareTo(P) >= 0) return null;
            BigInteger lhs = y.multiply(y).mod(P);
            BigInteger rhs = x.modPow(BigInteger.valueOf(3), P).add(A.multiply(x)).add(B).mod(P);
            if (!lhs.equals(rhs)) return null;
            return new Point(x, y);
        }
    }

    private static final Point G = new Point(GX, GY);
    private static final Point M = new Point(MX, MY);
    private static final Point N_PT = new Point(NX, NY);

    private static Point neg(Point p) { return p.inf ? p : new Point(p.x, P.subtract(p.y).mod(P)); }

    private static Point add(Point p, Point q) {
        if (p.inf) return q;
        if (q.inf) return p;
        if (p.x.equals(q.x)) {
            if (!p.y.equals(q.y) || p.y.signum() == 0) return Point.INF;
            BigInteger num = BigInteger.valueOf(3).multiply(p.x).multiply(p.x).add(A).mod(P);
            BigInteger den = BigInteger.valueOf(2).multiply(p.y).mod(P).modInverse(P);
            BigInteger lam = num.multiply(den).mod(P);
            BigInteger rx = lam.multiply(lam).subtract(BigInteger.valueOf(2).multiply(p.x)).mod(P);
            BigInteger ry = lam.multiply(p.x.subtract(rx)).subtract(p.y).mod(P);
            return new Point(rx, ry);
        }
        BigInteger lam = q.y.subtract(p.y).multiply(q.x.subtract(p.x).mod(P).modInverse(P)).mod(P);
        BigInteger rx = lam.multiply(lam).subtract(p.x).subtract(q.x).mod(P);
        BigInteger ry = lam.multiply(p.x.subtract(rx)).subtract(p.y).mod(P);
        return new Point(rx, ry);
    }

    private static Point mul(BigInteger k, Point p) {
        k = k.mod(N);
        Point res = Point.INF;
        Point cur = p;
        int bits = k.bitLength();
        for (int i = 0; i < bits; i++) {
            if (k.testBit(i)) res = add(res, cur);
            cur = add(cur, cur);
        }
        return res;
    }

    private static byte[] toFixed32(BigInteger v) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[32];
        if (raw.length > 32) {
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }

    private static BigInteger randomScalar() {
        byte[] b = new byte[32];
        while (true) {
            RNG.nextBytes(b);
            BigInteger k = new BigInteger(1, b).mod(N);
            if (k.signum() > 0) return k;
        }
    }

    public static BigInteger pinScalar(String pin) throws GeneralSecurityException {
        String digits = pin.replaceAll("[^0-9]", "");
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(SALT);
        byte[] h = md.digest(digits.getBytes(StandardCharsets.UTF_8));
        BigInteger w = new BigInteger(1, h).mod(N);
        return w.signum() == 0 ? BigInteger.ONE : w;
    }

    private static void putField(ByteArrayOutputStream out, byte[] data) {
        long len = data.length;
        for (int i = 0; i < 8; i++) out.write((int) ((len >>> (8 * i)) & 0xFF));
        out.write(data, 0, data.length);
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] hkdfExpand32(byte[] prk, byte[] info) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 1);
        return mac.doFinal();
    }

    public static final class Keys {
        public final byte[] ke; // 32-byte AES-256-GCM key for encrypting the per-device key
        public final byte[] kc; // 32-byte HMAC confirmation key
        Keys(byte[] ke, byte[] kc) { this.ke = ke; this.kc = kc; }

        public byte[] mac(String label, byte[] sid) throws GeneralSecurityException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] lb = label.getBytes(StandardCharsets.UTF_8);
            bos.write(lb, 0, lb.length);
            bos.write(sid, 0, sid.length);
            return hmacSha256(kc, bos.toByteArray());
        }

        public byte[] sealKey(byte[] peerKey) throws GeneralSecurityException {
            byte[] nonce = new byte[12];
            RNG.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(ke, "AES"), new GCMParameterSpec(128, nonce));
            byte[] ct = c.doFinal(peerKey);
            byte[] out = new byte[12 + ct.length];
            System.arraycopy(nonce, 0, out, 0, 12);
            System.arraycopy(ct, 0, out, 12, ct.length);
            return out;
        }

        public byte[] openKey(byte[] sealed, int off, int len) {
            if (len < 12 + 16) return null;
            try {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(ke, "AES"), new GCMParameterSpec(128, sealed, off, 12));
                byte[] pt = c.doFinal(sealed, off + 12, len - 12);
                return pt.length == 32 ? pt : null;
            } catch (GeneralSecurityException e) {
                return null;
            }
        }
    }

    private static Keys deriveKeys(byte[] pA, byte[] pB, byte[] z, byte[] wBytes) throws GeneralSecurityException {
        ByteArrayOutputStream tt = new ByteArrayOutputStream();
        putField(tt, ID_A);
        putField(tt, ID_B);
        putField(tt, pA);
        putField(tt, pB);
        putField(tt, z);
        putField(tt, wBytes);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(tt.toByteArray());
        byte[] prk = hmacSha256(SALT, hash);
        return new Keys(
            hkdfExpand32(prk, "Ke".getBytes(StandardCharsets.UTF_8)),
            hkdfExpand32(prk, "Kc".getBytes(StandardCharsets.UTF_8))
        );
    }

    public static final class Client {
        private final BigInteger w, x;
        public final byte[] pA;
        public Client(String pin) throws GeneralSecurityException {
            this.w = pinScalar(pin);
            this.x = randomScalar();
            this.pA = add(mul(x, G), mul(w, M)).encode();
        }
        public Keys finish(byte[] pBBytes) throws GeneralSecurityException {
            Point pB = Point.decode(pBBytes, 0);
            if (pB == null) return null;
            Point zPt = mul(x, add(pB, neg(mul(w, N_PT))));
            if (zPt.inf) return null;
            return deriveKeys(pA, pBBytes, zPt.encode(), toFixed32(w));
        }
    }

    public static final class Host {
        private final BigInteger w;
        public Host(String pin) throws GeneralSecurityException {
            this.w = pinScalar(pin);
        }
        public static final class Reply {
            public final byte[] pB;
            public final Keys keys;
            Reply(byte[] pB, Keys keys) { this.pB = pB; this.keys = keys; }
        }
        public Reply respond(byte[] pABytes) throws GeneralSecurityException {
            Point pA = Point.decode(pABytes, 0);
            if (pA == null) return null;
            BigInteger y = randomScalar();
            Point pB = add(mul(y, G), mul(w, N_PT));
            Point zPt = mul(y, add(pA, neg(mul(w, M))));
            if (zPt.inf) return null;
            byte[] pBBytes = pB.encode();
            Keys keys = deriveKeys(pABytes, pBBytes, zPt.encode(), toFixed32(w));
            return new Reply(pBBytes, keys);
        }
    }

    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        return a != null && b != null && MessageDigest.isEqual(a, b);
    }
}

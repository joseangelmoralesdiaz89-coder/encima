package com.encima.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Toda la criptografía de Encima, solo con APIs estándar (JCA):
 * identidad = par de claves ECDSA P-256; el ID del nodo es el hash de la clave pública (no se puede suplantar).
 * Canal = ECDH efímero firmado + HKDF + AES-256-GCM. Mensajes directos = sellados de extremo a extremo.
 */
public final class Crypto {
    private Crypto() {}

    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public static final class Identity {
        public final PrivateKey priv;
        public final byte[] pub;     // X.509
        public final String id;

        Identity(PrivateKey priv, byte[] pub) {
            this.priv = priv;
            this.pub = pub;
            this.id = idOf(pub);
        }

        public byte[] encode() {      // [u16 len priv][priv][pub]
            byte[] p = priv.getEncoded();
            byte[] o = new byte[2 + p.length + pub.length];
            o[0] = (byte) (p.length >> 8);
            o[1] = (byte) p.length;
            System.arraycopy(p, 0, o, 2, p.length);
            System.arraycopy(pub, 0, o, 2 + p.length, pub.length);
            return o;
        }
    }

    public static Identity newIdentity() throws GeneralSecurityException {
        KeyPair kp = ec();
        return new Identity(kp.getPrivate(), kp.getPublic().getEncoded());
    }

    public static Identity decode(byte[] b) throws GeneralSecurityException {
        int pl = ((b[0] & 0xff) << 8) | (b[1] & 0xff);
        byte[] p = new byte[pl];
        byte[] u = new byte[b.length - 2 - pl];
        System.arraycopy(b, 2, p, 0, pl);
        System.arraycopy(b, 2 + pl, u, 0, u.length);
        PrivateKey k = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(p));
        return new Identity(k, u);
    }

    public static KeyPair ec() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), RNG);
        return g.generateKeyPair();
    }

    public static String idOf(byte[] pub) {
        return hex(sha256(pub)).substring(0, 16);
    }

    public static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            for (byte[] p : parts) d.update(p);
            return d.digest();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] sign(PrivateKey k, byte[] data) throws GeneralSecurityException {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(k, RNG);
        s.update(data);
        return s.sign();
    }

    public static boolean verify(byte[] pub, byte[] data, byte[] sig) {
        try {
            PublicKey k = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(pub));
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(k);
            s.update(data);
            return s.verify(sig);
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    public static byte[] ecdh(PrivateKey priv, byte[] peerPub) throws GeneralSecurityException {
        PublicKey k = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(peerPub));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(priv);
        ka.doPhase(k, true);
        return ka.generateSecret();
    }

    public static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key.length == 0 ? new byte[32] : key, "HmacSHA256"));
        return m.doFinal(data);
    }

    /** HKDF-SHA256 (RFC 5869). */
    public static byte[] hkdf(byte[] ikm, byte[] salt, String info, int len) throws GeneralSecurityException {
        byte[] prk = hmac(salt, ikm);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] t = new byte[0];
        byte[] inf = info.getBytes(StandardCharsets.UTF_8);
        for (int i = 1; out.size() < len; i++) {
            ByteArrayOutputStream in = new ByteArrayOutputStream();
            in.write(t, 0, t.length);
            in.write(inf, 0, inf.length);
            in.write(i);
            t = hmac(prk, in.toByteArray());
            out.write(t, 0, t.length);
        }
        byte[] r = new byte[len];
        System.arraycopy(out.toByteArray(), 0, r, 0, len);
        return r;
    }

    public static byte[] gcm(boolean enc, byte[] key, byte[] iv, byte[] data, int off, int len) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return c.doFinal(data, off, len);
    }

    public static byte[] rand(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    /** Sellado extremo a extremo: solo el emisor y el destinatario pueden abrirlo. */
    public static byte[] seal(Identity me, byte[] peerPub, byte[] plain) throws GeneralSecurityException {
        byte[] key = e2eKey(me, peerPub);
        byte[] iv = rand(12);
        byte[] ct = gcm(true, key, iv, plain, 0, plain.length);
        byte[] o = new byte[12 + ct.length];
        System.arraycopy(iv, 0, o, 0, 12);
        System.arraycopy(ct, 0, o, 12, ct.length);
        return o;
    }

    public static byte[] open(Identity me, byte[] peerPub, byte[] blob) throws GeneralSecurityException {
        if (blob.length < 29) throw new GeneralSecurityException("sello corto");
        byte[] iv = new byte[12];
        System.arraycopy(blob, 0, iv, 0, 12);
        return gcm(false, e2eKey(me, peerPub), iv, blob, 12, blob.length - 12);
    }

    private static byte[] e2eKey(Identity me, byte[] peerPub) throws GeneralSecurityException {
        byte[] shared = ecdh(me.priv, peerPub);
        // misma clave en ambos sentidos: el salt ordena los dos ids
        String a = me.id, b = idOf(peerPub);
        String salt = a.compareTo(b) < 0 ? a + b : b + a;
        return hkdf(shared, salt.getBytes(StandardCharsets.UTF_8), "encima-e2e-v1", 32);
    }

    // ---- hex / base64 portables (java.util.Base64 no existe en Android < 8) ----
    public static String hex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            c[2 * i] = HEX[(b[i] >> 4) & 15];
            c[2 * i + 1] = HEX[b[i] & 15];
        }
        return new String(c);
    }

    private static final String B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

    public static String b64(byte[] d) {
        StringBuilder s = new StringBuilder((d.length + 2) / 3 * 4);
        for (int i = 0; i < d.length; i += 3) {
            int v = (d[i] & 0xff) << 16 | (i + 1 < d.length ? (d[i + 1] & 0xff) << 8 : 0) | (i + 2 < d.length ? d[i + 2] & 0xff : 0);
            s.append(B64.charAt(v >> 18 & 63)).append(B64.charAt(v >> 12 & 63));
            s.append(i + 1 < d.length ? B64.charAt(v >> 6 & 63) : '=').append(i + 2 < d.length ? B64.charAt(v & 63) : '=');
        }
        return s.toString();
    }

    public static byte[] unb64(String s) {
        int pad = s.endsWith("==") ? 2 : s.endsWith("=") ? 1 : 0;
        if (s.length() % 4 != 0) throw new IllegalArgumentException("base64 inválido");
        byte[] o = new byte[s.length() / 4 * 3 - pad];
        int p = 0;
        for (int i = 0; i < s.length(); i += 4) {
            int v = 0;
            for (int j = 0; j < 4; j++) {
                char c = s.charAt(i + j);
                int x = c == '=' ? 0 : B64.indexOf(c);
                if (x < 0) throw new IllegalArgumentException("base64 inválido");
                v = v << 6 | x;
            }
            if (p < o.length) o[p++] = (byte) (v >> 16);
            if (p < o.length) o[p++] = (byte) (v >> 8);
            if (p < o.length) o[p++] = (byte) v;
        }
        return o;
    }
}

package com.encima.core;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.Map;

/**
 * Canal seguro entre dos nodos. Apretón de manos tipo SIGMA:
 *   ambos lados mandan una clave efímera ECDH y firman la transcripción con su identidad (ECDSA),
 *   así se autentican (el ID es el hash de la clave pública) y derivan claves AES-GCM distintas por sentido.
 * Después cada trama va cifrada y numerada (anti-repetición, anti-manipulación).
 */
public final class Chan implements Closeable {
    public static final byte T_JSON = 'J', T_DATA = 'D', T_END = 'E';
    static final int MAX_FRAME = 1 << 20;

    private final Socket sock;
    private final DataInputStream in;
    private final DataOutputStream out;
    private byte[] kSend, kRecv;
    private long sSeq = 0, rSeq = 0;
    public String peerId = "";
    public byte[] peerPub = new byte[0];

    private Chan(Socket s) throws IOException {
        sock = s;
        in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream(), 1 << 16));
        out = new DataOutputStream(new java.io.BufferedOutputStream(s.getOutputStream(), 1 << 16));
    }

    public static Chan connect(String host, int port, Crypto.Identity me, String expectId, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(Math.max(timeoutMs, 15000));
            s.setTcpNoDelay(true);
            Chan c = new Chan(s);
            c.handshake(me, true, expectId);
            return c;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignore) { /* nada */ }
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
    }

    public static Chan accept(Socket s, Crypto.Identity me) throws IOException {
        try {
            s.setSoTimeout(15000);
            s.setTcpNoDelay(true);
            Chan c = new Chan(s);
            c.handshake(me, false, null);
            return c;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignore) { /* nada */ }
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
    }

    public String remoteHost() {
        return sock.getInetAddress().getHostAddress();
    }

    private static void wl(DataOutputStream o, byte[] b) throws IOException {
        o.writeShort(b.length);
        o.write(b);
    }

    private static byte[] rl(DataInputStream i) throws IOException {
        int n = i.readUnsignedShort();
        byte[] b = new byte[n];
        i.readFully(b);
        return b;
    }

    private static byte[] cat(byte[]... p) {
        int n = 0;
        for (byte[] x : p) n += x.length;
        byte[] o = new byte[n];
        int k = 0;
        for (byte[] x : p) {
            System.arraycopy(x, 0, o, k, x.length);
            k += x.length;
        }
        return o;
    }

    private void handshake(Crypto.Identity me, boolean client, String expectId) throws IOException {
        try {
            KeyPair eph = Crypto.ec();
            byte[] myEph = eph.getPublic().getEncoded(), myNonce = Crypto.rand(16);
            byte[] cEph, cNonce, sEph, sNonce;
            if (client) {
                out.write(new byte[]{'E', 'N', '1'});
                wl(out, myEph);
                wl(out, myNonce);
                out.flush();
                sEph = rl(in);
                sNonce = rl(in);
                byte[] sPub = rl(in), sSig = rl(in);
                cEph = myEph;
                cNonce = myNonce;
                byte[] tr = cat("ENC-S".getBytes(StandardCharsets.UTF_8), cEph, cNonce, sEph, sNonce);
                if (!Crypto.verify(sPub, tr, sSig)) throw new IOException("firma del vecino inválida");
                peerPub = sPub;
                peerId = Crypto.idOf(sPub);
                if (expectId != null && !expectId.isEmpty() && !expectId.equals(peerId)) throw new IOException("ese no es el vecino esperado");
                byte[] trC = cat("ENC-C".getBytes(StandardCharsets.UTF_8), cEph, cNonce, sEph, sNonce);
                wl(out, me.pub);
                wl(out, Crypto.sign(me.priv, trC));
                out.flush();
                keys(Crypto.ecdh(eph.getPrivate(), sEph), cat(cEph, cNonce, sEph, sNonce), true);
            } else {
                byte[] magic = new byte[3];
                in.readFully(magic);
                if (magic[0] != 'E' || magic[1] != 'N' || magic[2] != '1') throw new IOException("protocolo desconocido");
                cEph = rl(in);
                cNonce = rl(in);
                sEph = myEph;
                sNonce = myNonce;
                byte[] tr = cat("ENC-S".getBytes(StandardCharsets.UTF_8), cEph, cNonce, sEph, sNonce);
                wl(out, sEph);
                wl(out, sNonce);
                wl(out, me.pub);
                wl(out, Crypto.sign(me.priv, tr));
                out.flush();
                byte[] cPub = rl(in), cSig = rl(in);
                byte[] trC = cat("ENC-C".getBytes(StandardCharsets.UTF_8), cEph, cNonce, sEph, sNonce);
                if (!Crypto.verify(cPub, trC, cSig)) throw new IOException("firma del cliente inválida");
                peerPub = cPub;
                peerId = Crypto.idOf(cPub);
                keys(Crypto.ecdh(eph.getPrivate(), cEph), cat(cEph, cNonce, sEph, sNonce), false);
            }
        } catch (GeneralSecurityException e) {
            throw new IOException("falló el apretón de manos: " + e.getMessage());
        }
    }

    private void keys(byte[] shared, byte[] transcript, boolean client) throws GeneralSecurityException {
        byte[] okm = Crypto.hkdf(shared, Crypto.sha256(transcript), "encima-chan-v1", 64);
        byte[] a = new byte[32], b = new byte[32];
        System.arraycopy(okm, 0, a, 0, 32);
        System.arraycopy(okm, 32, b, 0, 32);
        kSend = client ? a : b;
        kRecv = client ? b : a;
    }

    private static byte[] iv(long seq) {
        byte[] iv = new byte[12];
        for (int i = 0; i < 8; i++) iv[11 - i] = (byte) (seq >>> (8 * i));
        return iv;
    }

    public synchronized void send(byte type, byte[] d, int off, int len) throws IOException {
        if (len + 1 > MAX_FRAME) throw new IOException("trama muy grande");
        byte[] p = new byte[len + 1];
        p[0] = type;
        System.arraycopy(d, off, p, 1, len);
        try {
            byte[] ct = Crypto.gcm(true, kSend, iv(sSeq++), p, 0, p.length);
            out.writeInt(ct.length);
            out.write(ct);
            out.flush();
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    /** Devuelve [tipo, datos...] o null si el otro lado cerró. */
    public byte[] recv() throws IOException {
        int n;
        try {
            n = in.readInt();
        } catch (java.io.EOFException e) {
            return null;
        }
        if (n < 17 || n > MAX_FRAME + 32) throw new IOException("trama inválida");
        byte[] ct = new byte[n];
        in.readFully(ct);
        try {
            return Crypto.gcm(false, kRecv, iv(rSeq++), ct, 0, n);
        } catch (GeneralSecurityException e) {
            throw new IOException("canal corrupto o manipulado");
        }
    }

    public void sendJson(Map<String, Object> m) throws IOException {
        byte[] b = Json.str(m).getBytes(StandardCharsets.UTF_8);
        send(T_JSON, b, 0, b.length);
    }

    public Map<String, Object> recvJson() throws IOException {
        byte[] p = recv();
        if (p == null) throw new IOException("el vecino cerró la conexión");
        if (p[0] != T_JSON) throw new IOException("se esperaba JSON");
        return Json.obj(new String(p, 1, p.length - 1, StandardCharsets.UTF_8));
    }

    public Map<String, Object> rpc(Map<String, Object> req) throws IOException {
        sendJson(req);
        return recvJson();
    }

    public void setTimeout(int ms) throws IOException {
        sock.setSoTimeout(ms);
    }

    @Override
    public void close() {
        try { sock.close(); } catch (IOException ignore) { /* nada */ }
    }
}

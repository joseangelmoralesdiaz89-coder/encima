package com.encima.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Carpeta compartida + transferencias (enviar y traer) con progreso y reanudación, todo por el canal cifrado. */
public final class Files {
    static final long MAX_FILE = 4L << 30;
    static final int CHUNK = 60 * 1024;

    private final Node node;
    private Net net;
    private Rules rules;
    public final File shared, tmp;
    private final Map<String, Map<String, Object>> tr = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> apkCache = new HashMap<>();

    public Files(Node node, File shared, File tmp) {
        this.node = node;
        this.shared = shared;
        this.tmp = tmp;
        shared.mkdirs();
        tmp.mkdirs();
    }

    void bind(Net n, Rules r) {
        net = n;
        rules = r;
    }

    public static String safe(String name) {
        String n = name == null ? "" : name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).trim();
        if (n.isEmpty() || n.startsWith(".") || n.endsWith(".part") || n.length() > 120) throw new IllegalArgumentException("nombre de archivo inválido");
        return n;
    }

    public File fileOf(String name) {
        return new File(shared, safe(name));
    }

    public synchronized Map<String, Object> inspect(String name) {
        File f = fileOf(name);
        if (!f.isFile()) throw new IllegalArgumentException("no existe");
        String key = name + "|" + f.lastModified() + "|" + f.length();
        Map<String, Object> r = apkCache.get(key);
        if (r == null) {
            r = Apk.inspect(f, node.host, tmp);
            apkCache.clear();
            apkCache.put(key, r);
        }
        return r;
    }

    public List<Map<String, Object>> list(boolean withVerdicts) {
        File[] fs = shared.listFiles();
        List<Map<String, Object>> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : fs) {
            String n = f.getName();
            if (!f.isFile() || n.startsWith(".") || n.endsWith(".part")) continue;
            Map<String, Object> e = Json.of("name", n, "size", f.length(), "mtime", f.lastModified() / 1000);
            if (withVerdicts && Apk.isApkFile(n)) {
                Map<String, Object> r = inspect(n);
                e.put("apk", Json.of("verdict", r.get("verdict"), "reasons", r.get("reasons"), "package", r.get("package"),
                        "version", r.get("versionName"), "kind", r.get("kind")));
            }
            out.add(e);
        }
        return out;
    }

    public void arrived(String name) {
        File f = fileOf(name);
        Map<String, Object> ctx = Json.of("file", name, "size", f.length());
        if (rules != null) rules.fire("file", ctx);
        if (rules != null && Apk.isApkFile(name)) {
            Map<String, Object> r = inspect(name);
            Map<String, Object> c2 = new LinkedHashMap<>(ctx);
            c2.put("verdict", r.get("verdict"));
            c2.put("package", r.get("package"));
            c2.put("version", r.get("versionName"));
            rules.fire("apk", c2);
        }
    }

    /** Copia un archivo que el usuario eligió en el teléfono hacia la carpeta compartida. */
    public String importStream(String name, InputStream in) throws IOException {
        String n = safe(name);
        File dst = new File(shared, n), part = new File(shared, n + ".part");
        try (InputStream i = in; FileOutputStream o = new FileOutputStream(part)) {
            byte[] b = new byte[65536];
            int k;
            while ((k = i.read(b)) > 0) o.write(b, 0, k);
        }
        dst.delete();
        if (!part.renameTo(dst)) throw new IOException("no pude guardar " + n);
        arrived(n);
        return n;
    }

    // ---------- progreso ----------
    public synchronized String trNew(String kind, String name, String peer) {
        String id = Crypto.hex(Crypto.rand(3));
        tr.put(id, Json.of("id", id, "kind", kind, "name", name, "peer", peer, "done", 0L, "total", 0L, "state", "run", "err", "", "t", System.currentTimeMillis()));
        while (tr.size() > 15) tr.remove(tr.keySet().iterator().next());
        return id;
    }

    synchronized void trSet(String id, Object... kv) {
        Map<String, Object> m = tr.get(id);
        if (m == null) return;
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
    }

    public synchronized List<Map<String, Object>> trList() {
        List<Map<String, Object>> o = new ArrayList<>();
        for (Map<String, Object> m : tr.values()) o.add(new LinkedHashMap<>(m));
        Collections.reverse(o);
        return o;
    }

    // ---------- lado servidor ----------
    void serveGet(Chan c, Map<String, Object> req) throws IOException {
        File f;
        try {
            f = fileOf(Json.s(req, "name"));
        } catch (IllegalArgumentException e) {
            c.sendJson(Json.of("error", e.getMessage()));
            return;
        }
        if (!f.isFile()) {
            c.sendJson(Json.of("error", "no existe"));
            return;
        }
        long size = f.length(), off = Math.max(0, Math.min(Json.n(req, "offset", 0), size));
        String tid = trNew("send", f.getName(), c.peerId);
        trSet(tid, "total", size, "done", off);
        c.sendJson(Json.of("ok", true, "size", size, "offset", off));
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.seek(off);
            byte[] b = new byte[CHUNK];
            long done = off;
            int n;
            while ((n = r.read(b)) > 0) {
                c.send(Chan.T_DATA, b, 0, n);
                done += n;
                trSet(tid, "done", done);
            }
            c.send(Chan.T_END, b, 0, 0);
            trSet(tid, "state", "ok");
        } catch (IOException e) {
            trSet(tid, "state", "err", "err", "se cortó el enlace");
            throw e;
        }
    }

    void recvPut(Chan c, Map<String, Object> req) throws IOException {
        long size = Json.n(req, "size", -1);
        String name;
        try {
            name = safe(Json.s(req, "name"));
        } catch (IllegalArgumentException e) {
            c.sendJson(Json.of("error", e.getMessage()));
            return;
        }
        if (!node.accept) {
            c.sendJson(Json.of("error", "recepción apagada"));
            return;
        }
        if (size < 0 || size > MAX_FILE) {
            c.sendJson(Json.of("error", "tamaño inválido"));
            return;
        }
        File dst = new File(shared, name), part = new File(shared, name + ".part");
        String tid = trNew("recv", name, c.peerId);
        trSet(tid, "total", size);
        c.sendJson(Json.of("ok", true));
        long done = 0;
        try (FileOutputStream o = new FileOutputStream(part)) {
            while (true) {
                byte[] p = c.recv();
                if (p == null) throw new IOException("se cortó el enlace");
                if (p[0] == Chan.T_END) break;
                if (p[0] != Chan.T_DATA) throw new IOException("trama inesperada");
                done += p.length - 1;
                if (done > size) throw new IOException("llegó más de lo anunciado");
                o.write(p, 1, p.length - 1);
                trSet(tid, "done", done);
            }
        } catch (IOException e) {
            part.delete();
            trSet(tid, "state", "err", "err", "se cortó el enlace");
            throw e;
        }
        if (done != size) {
            part.delete();
            trSet(tid, "state", "err", "err", "archivo incompleto");
            c.sendJson(Json.of("error", "incompleto"));
            return;
        }
        dst.delete();
        part.renameTo(dst);
        trSet(tid, "state", "ok");
        c.sendJson(Json.of("ok", true, "size", size));
        arrived(name);
    }

    // ---------- lado cliente ----------
    public long fetch(Map<String, Object> peer, String name, String tid) throws IOException {
        name = safe(name);
        File dst = new File(shared, name), part = new File(shared, name + ".part");
        long have = part.exists() ? part.length() : 0;
        try (Chan c = net.open(peer)) {
            Map<String, Object> h = c.rpc(Json.of("op", "get", "name", name, "offset", have));
            if (h.containsKey("error")) throw new IOException(Json.s(h, "error"));
            long size = Json.n(h, "size", 0), off = Json.n(h, "offset", 0);
            if (off != have) {                                            // el vecino no pudo reanudar: de cero
                part.delete();
                have = 0;
            }
            trSet(tid, "total", size, "done", have);
            long done = have;
            try (FileOutputStream o = new FileOutputStream(part, have > 0)) {
                while (true) {
                    byte[] p = c.recv();
                    if (p == null) throw new IOException("enlace cortado; reintenta para reanudar");
                    if (p[0] == Chan.T_END) break;
                    o.write(p, 1, p.length - 1);
                    done += p.length - 1;
                    trSet(tid, "done", done);
                }
            }
            if (done != size) throw new IOException("enlace cortado; reintenta para reanudar");
        }
        dst.delete();
        if (!part.renameTo(dst)) throw new IOException("no pude guardar el archivo");
        arrived(name);
        return dst.length();
    }

    public long push(Map<String, Object> peer, String name, String tid) throws IOException {
        File f = fileOf(name);
        if (!f.isFile()) throw new IOException("no existe");
        long size = f.length();
        try (Chan c = net.open(peer)) {
            Map<String, Object> h = c.rpc(Json.of("op", "put", "name", f.getName(), "size", size));
            if (h.containsKey("error")) {
                String e = Json.s(h, "error");
                throw new IOException(e.contains("apagada") ? "El vecino tiene la recepción apagada" : e);
            }
            trSet(tid, "total", size, "done", 0L);
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] b = new byte[CHUNK];
                long done = 0;
                int n;
                while ((n = in.read(b)) > 0) {
                    c.send(Chan.T_DATA, b, 0, n);
                    done += n;
                    trSet(tid, "done", done);
                }
                c.send(Chan.T_END, b, 0, 0);
            }
            Map<String, Object> r = c.recvJson();
            if (r.containsKey("error")) throw new IOException(Json.s(r, "error"));
        }
        return size;
    }

    public String spawn(final boolean fetch, final Map<String, Object> peer, String name) {
        final String n = safe(name);
        final String tid = trNew(fetch ? "recv" : "send", n, Json.s(peer, "id"));
        Thread t = new Thread(() -> {
            try {
                if (fetch) fetch(peer, n, tid);
                else push(peer, n, tid);
                trSet(tid, "state", "ok");
            } catch (IOException | RuntimeException e) {
                String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                trSet(tid, "state", "err", "err", m.length() > 80 ? m.substring(0, 80) : m);
            }
        }, "encima-xfer");
        t.setDaemon(true);
        t.start();
        return tid;
    }
}

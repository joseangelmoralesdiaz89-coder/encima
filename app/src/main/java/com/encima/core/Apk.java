package com.encima.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Inspector estricto de APKs: versión, ABI, firma y splits -> Compatible / Actualizar / No compatible.
 * Lee el ZIP y el AndroidManifest binario (AXML) sin aapt ni librerías.
 */
public final class Apk {
    private Apk() {}

    public static final String OK = "Compatible", UPD = "Actualizar", BAD = "No compatible";
    private static final byte[] MAGIC = "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);

    public static boolean isApkFile(String n) {
        n = n.toLowerCase();
        return n.endsWith(".apk") || n.endsWith(".apks") || n.endsWith(".xapk") || n.endsWith(".apkm");
    }

    static final class Info {
        String pkg = "", versionName = "", split = "";
        long versionCode;
        int minSdk = 1, targetSdk;
        boolean splitRequired, v1, v2;
        Set<String> abis = new TreeSet<>();
        String sha = "";
    }

    // ---------------- AXML ----------------
    private static List<String> pool(ByteBuffer b, int p) {
        int hs = b.getShort(p + 2) & 0xffff;
        int n = b.getInt(p + 8), flags = b.getInt(p + 16), sstart = b.getInt(p + 20);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int o = p + sstart + b.getInt(p + hs + 4 * i);
            if ((flags & 0x100) != 0) {                            // UTF-8
                int[] r = vl8(b, o);
                o = r[1];
                r = vl8(b, o);
                byte[] s = new byte[r[0]];
                for (int k = 0; k < s.length; k++) s[k] = b.get(r[1] + k);
                out.add(new String(s, StandardCharsets.UTF_8));
            } else {                                               // UTF-16
                int ln = b.getShort(o) & 0xffff;
                o += 2;
                if ((ln & 0x8000) != 0) {
                    ln = ((ln & 0x7fff) << 16) | (b.getShort(o) & 0xffff);
                    o += 2;
                }
                char[] c = new char[ln];
                for (int k = 0; k < ln; k++) c[k] = (char) (b.getShort(o + 2 * k) & 0xffff);
                out.add(new String(c));
            }
        }
        return out;
    }

    private static int[] vl8(ByteBuffer b, int o) {
        int v = b.get(o) & 0xff;
        if ((v & 0x80) != 0) return new int[]{((v & 0x7f) << 8) | (b.get(o + 1) & 0xff), o + 2};
        return new int[]{v, o + 1};
    }

    /** Cada elemento: [tag, atributos]. */
    @SuppressWarnings("unchecked")
    static List<Object[]> parseManifest(byte[] data) {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if ((b.getShort(0) & 0xffff) != 3) throw new IllegalArgumentException("AndroidManifest no es AXML binario");
        int pos = b.getShort(2) & 0xffff;
        List<String> strings = new ArrayList<>();
        List<Object[]> els = new ArrayList<>();
        while (pos + 8 <= data.length) {
            int ct = b.getShort(pos) & 0xffff;
            long csz = b.getInt(pos + 4) & 0xffffffffL;
            if (csz < 8) break;
            if (ct == 1) strings = pool(b, pos);
            else if (ct == 0x102) {
                int name = b.getInt(pos + 20), astart = b.getShort(pos + 24) & 0xffff, asize = b.getShort(pos + 26) & 0xffff, n = b.getShort(pos + 28) & 0xffff;
                Map<String, Object> attrs = new LinkedHashMap<>();
                for (int i = 0; i < n; i++) {
                    int a = pos + 16 + astart + i * asize;
                    int an = b.getInt(a + 4), raw = b.getInt(a + 8), t = b.get(a + 15) & 0xff, d = b.getInt(a + 16);
                    String key = an >= 0 && an < strings.size() ? strings.get(an) : String.valueOf(an);
                    Object val;
                    if (t == 3) val = raw >= 0 && raw < strings.size() ? strings.get(raw) : "";
                    else if (t == 0x12) val = d != 0;
                    else val = (long) d & 0xffffffffL;
                    attrs.put(key, val);
                }
                els.add(new Object[]{name >= 0 && name < strings.size() ? strings.get(name) : "", attrs});
            }
            pos += (int) csz;
        }
        return els;
    }

    private static long num(Object o, long def) {
        if (o instanceof Number) return ((Number) o).longValue();
        try { return Long.parseLong(String.valueOf(o)); } catch (NumberFormatException e) { return def; }
    }

    @SuppressWarnings("unchecked")
    private static void meta(List<Object[]> els, Info i) {
        for (Object[] e : els) {
            Map<String, Object> a = (Map<String, Object>) e[1];
            String tag = (String) e[0];
            if (tag.equals("manifest")) {
                i.pkg = String.valueOf(a.getOrDefault("package", ""));
                i.versionCode = num(a.get("versionCode"), 0);
                i.versionName = String.valueOf(a.getOrDefault("versionName", ""));
                i.split = String.valueOf(a.getOrDefault("split", ""));
            } else if (tag.equals("uses-sdk")) {
                i.minSdk = (int) num(a.get("minSdkVersion"), 1);
                i.targetSdk = (int) num(a.get("targetSdkVersion"), 0);
            } else if (tag.equals("application") && Boolean.TRUE.equals(a.get("isSplitRequired"))) i.splitRequired = true;
        }
    }

    // ---------------- firma ----------------
    private static int[] der(byte[] b, int i) {       // {tag, inicioContenido, fin}
        int tag = b[i] & 0xff, ln = b[i + 1] & 0xff;
        i += 2;
        if ((ln & 0x80) != 0) {
            int k = ln & 0x7f;
            ln = 0;
            for (int j = 0; j < k; j++) ln = (ln << 8) | (b[i + j] & 0xff);
            i += k;
        }
        return new int[]{tag, i, i + ln};
    }

    static byte[] v1Cert(byte[] p7) {
        int[] ci = der(p7, 0);
        int[] oid = der(p7, ci[1]);
        int[] ex = der(p7, oid[2]);
        int[] sd = der(p7, ex[1]);
        int i = sd[1];
        while (i < sd[2]) {
            int[] t = der(p7, i);
            if (t[0] == 0xA0) {
                int[] c = der(p7, t[1]);
                return java.util.Arrays.copyOfRange(p7, t[1], c[2]);
            }
            i = t[2];
        }
        return null;
    }

    private static int[] lp(ByteBuffer b, int o) {
        int n = b.getInt(o);
        return new int[]{o + 4, o + 4 + n};
    }

    /** {presente, cert?}: bloque de firma v2/v3 antes del directorio central. */
    static Object[] v2Cert(File f) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long size = r.length();
            int tail = (int) Math.min(size, 65557);
            byte[] t = new byte[tail];
            r.seek(size - tail);
            r.readFully(t);
            int ei = -1;
            for (int i = tail - 22; i >= 0; i--) {
                if (t[i] == 'P' && t[i + 1] == 'K' && t[i + 2] == 5 && t[i + 3] == 6) { ei = i; break; }
            }
            if (ei < 0) return new Object[]{false, null};
            long cd = ByteBuffer.wrap(t, ei + 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt() & 0xffffffffL;
            if (cd < 32) return new Object[]{false, null};
            byte[] hdr = new byte[24];
            r.seek(cd - 24);
            r.readFully(hdr);
            for (int i = 0; i < 16; i++) if (hdr[8 + i] != MAGIC[i]) return new Object[]{false, null};
            long bs = ByteBuffer.wrap(hdr, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            if (bs > (64 << 20) || bs + 8 > cd) return new Object[]{false, null};
            byte[] blk = new byte[(int) bs + 8];
            r.seek(cd - bs - 8);
            r.readFully(blk);
            ByteBuffer bb = ByteBuffer.wrap(blk).order(ByteOrder.LITTLE_ENDIAN);
            int p = 8, end = 8 + (int) bs - 24;
            while (p + 12 <= end) {
                long ln = bb.getLong(p);
                int pid = bb.getInt(p + 8);
                if (pid == 0x7109871a || pid == 0xf05368c0) {
                    try {
                        ByteBuffer v = ByteBuffer.wrap(blk, p + 12, (int) ln - 4).slice().order(ByteOrder.LITTLE_ENDIAN);
                        int[] s1 = lp(v, 0), s2 = lp(v, s1[0]), s3 = lp(v, s2[0]), dg = lp(v, s3[0]), cs = lp(v, dg[1]), c1 = lp(v, cs[0]);
                        byte[] cert = new byte[c1[1] - c1[0]];
                        for (int i = 0; i < cert.length; i++) cert[i] = v.get(c1[0] + i);
                        return new Object[]{true, cert};
                    } catch (RuntimeException e) {
                        return new Object[]{true, null};
                    }
                }
                p += 8 + (int) ln;
            }
            return new Object[]{false, null};
        }
    }

    static Info analyze(File f) throws IOException {
        Info i = new Info();
        try (ZipFile z = new ZipFile(f)) {
            ZipEntry m = z.getEntry("AndroidManifest.xml");
            if (m == null) throw new IllegalArgumentException("no tiene AndroidManifest.xml");
            meta(parseManifest(readAll(z.getInputStream(m))), i);
            byte[] cert = null;
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.startsWith("lib/") && n.indexOf('/', 4) > 0) i.abis.add(n.substring(4, n.indexOf('/', 4)));
                String u = n.toUpperCase();
                if (n.startsWith("META-INF/") && (u.endsWith(".RSA") || u.endsWith(".DSA") || u.endsWith(".EC"))) {
                    i.v1 = true;
                    try { cert = v1Cert(readAll(z.getInputStream(e))); } catch (RuntimeException ex) { /* sin cert legible */ }
                }
            }
            Object[] v2 = v2Cert(f);
            i.v2 = (Boolean) v2[0];
            if (v2[1] != null) cert = (byte[]) v2[1];
            if (cert != null) i.sha = Crypto.hex(Crypto.sha256(cert));
        }
        return i;
    }

    static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = i.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    // ---------------- veredicto ----------------
    private static void judge(Info a, Host h, boolean baseOfBundle, List<String> bad, List<String> upd, List<String> ok) {
        if (!a.split.isEmpty() && !baseOfBundle) bad.add("Es un split suelto (" + a.split + "): falta el APK base");
        if (a.splitRequired && !baseOfBundle) bad.add("Requiere splits: instala el bundle completo");
        if (!(a.v1 || a.v2)) bad.add("Sin firma: Android la rechaza");
        int sdk = h.sdk();
        if (sdk > 0 && a.minSdk > sdk) bad.add("Pide Android SDK " + a.minSdk + " y este equipo tiene " + sdk);
        if (sdk >= 34 && a.targetSdk > 0 && a.targetSdk < 23) bad.add("Android 14+ no instala apps tan viejas (target " + a.targetSdk + ")");
        List<String> dev = h.abis();
        if (!a.abis.isEmpty() && !dev.isEmpty()) {
            boolean any = false;
            for (String x : a.abis) if (dev.contains(x)) any = true;
            if (!any) bad.add("ABI " + String.join("/", a.abis) + " no corre en " + String.join("/", dev));
        }
        Map<String, Object> inst = !a.pkg.isEmpty() && a.split.isEmpty() ? h.installed(a.pkg) : null;
        if (inst != null && inst.containsKey("versionCode")) {
            long iv = Json.n(inst, "versionCode", 0);
            if (a.versionCode > iv) upd.add("Actualiza " + iv + " → " + a.versionCode);
            else if (a.versionCode == iv) ok.add("Ya instalada (misma versión)");
            else bad.add("Versión " + a.versionCode + " es más vieja que la instalada (" + iv + ")");
            String isha = Json.s(inst, "sha256");
            if (!isha.isEmpty() && !a.sha.isEmpty() && !isha.equals(a.sha)) bad.add("Firma distinta a la instalada: no se puede actualizar encima");
        }
    }

    /** Veredicto para una app que está en OTRO teléfono, antes de descargarla. */
    public static Map<String, Object> judgeMeta(Map<String, Object> m, Host h) {
        Info a = new Info();
        a.pkg = Json.s(m, "package");
        a.versionCode = Json.n(m, "versionCode", 0);
        a.minSdk = (int) Json.n(m, "minSdk", 1);
        a.targetSdk = (int) Json.n(m, "targetSdk", 0);
        a.sha = Json.s(m, "sha256");
        a.v1 = true;                                    // lo instalado siempre está firmado
        for (Object o : Json.list(m, "abis")) a.abis.add(String.valueOf(o));
        List<String> bad = new ArrayList<>(), upd = new ArrayList<>(), ok = new ArrayList<>();
        judge(a, h, false, bad, upd, ok);
        boolean same = false;
        for (String s : ok) if (s.startsWith("Ya instalada")) same = true;
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("verdict", verdict(bad, upd));
        r.put("reasons", all(bad, upd, ok));
        r.put("same", same);
        return r;
    }

    private static String verdict(List<String> bad, List<String> upd) {
        return !bad.isEmpty() ? BAD : !upd.isEmpty() ? UPD : OK;
    }

    private static void pub(Map<String, Object> r, Info a) {
        r.put("package", a.pkg);
        r.put("versionCode", a.versionCode);
        r.put("versionName", a.versionName);
        r.put("minSdk", a.minSdk);
        r.put("abis", new ArrayList<Object>(a.abis));
        r.put("signed", a.v1 || a.v2);
    }

    private static List<Object> all(List<String> a, List<String> b, List<String> c) {
        List<Object> o = new ArrayList<>(a);
        o.addAll(b);
        o.addAll(c);
        return o;
    }

    private static final String[][] ABI_SPLIT = {{"arm64_v8a", "arm64-v8a"}, {"armeabi_v7a", "armeabi-v7a"}, {"x86_64", "x86_64"}, {"x86", "x86"}, {"armeabi", "armeabi"}};

    public static Map<String, Object> inspect(File f, Host h, File tmp) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("file", f.getName());
        try (ZipFile z = new ZipFile(f)) {
            List<String> bad = new ArrayList<>(), upd = new ArrayList<>(), ok = new ArrayList<>();
            if (z.getEntry("AndroidManifest.xml") != null) {
                Info a = analyze(f);
                judge(a, h, false, bad, upd, ok);
                r.put("kind", "apk");
                pub(r, a);
                r.put("verdict", verdict(bad, upd));
                r.put("reasons", all(bad, upd, ok));
                return r;
            }
            List<ZipEntry> inner = new ArrayList<>();
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.getName().toLowerCase().endsWith(".apk")) inner.add(e);
            }
            if (inner.isEmpty()) throw new IllegalArgumentException("no es un APK ni un bundle");
            tmp.mkdirs();
            List<Info> parts = new ArrayList<>();
            for (ZipEntry e : inner) {
                File t = File.createTempFile("part", ".apk", tmp);
                try (InputStream in = z.getInputStream(e); OutputStream out = new FileOutputStream(t)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                try { parts.add(analyze(t)); } finally { t.delete(); }
            }
            Info base = null;
            for (Info p : parts) if (p.split.isEmpty()) { base = p; break; }
            r.put("kind", "bundle");
            if (base == null) {
                r.put("verdict", BAD);
                r.put("reasons", Collections.singletonList("El bundle no trae APK base"));
                return r;
            }
            judge(base, h, true, bad, upd, ok);
            Set<String> abiSplits = new HashSet<>();
            for (Info p : parts) {
                if (p.split.startsWith("config.")) {
                    String s = p.split.substring(7);
                    for (String[] m : ABI_SPLIT) if (m[0].equals(s)) abiSplits.add(m[1]);
                }
            }
            List<String> dev = h.abis();
            if (!abiSplits.isEmpty() && !dev.isEmpty()) {
                boolean any = false;
                for (String x : abiSplits) if (dev.contains(x)) any = true;
                if (!any) bad.add("Ningún split de ABI (" + String.join(", ", abiSplits) + ") sirve para " + String.join("/", dev));
            }
            Set<String> shas = new HashSet<>();
            for (Info p : parts) {
                if (!p.sha.isEmpty()) shas.add(p.sha);
                if (!(p.v1 || p.v2) && !bad.contains("Hay un split sin firma")) bad.add("Hay un split sin firma");
            }
            if (shas.size() > 1) bad.add("Los splits están firmados con certificados distintos");
            ok.add("Bundle de " + parts.size() + " piezas: se instala con el instalador de splits de Android");
            pub(r, base);
            r.put("verdict", verdict(bad, upd));
            r.put("reasons", all(bad, upd, ok));
            return r;
        } catch (IOException | RuntimeException e) {
            r.put("kind", "?");
            r.put("verdict", BAD);
            r.put("reasons", Collections.singletonList("Archivo ilegible: " + e.getMessage()));
            return r;
        }
    }
}

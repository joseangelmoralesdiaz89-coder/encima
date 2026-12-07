package com.encima.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * El nodo: identidad, perfil, contactos y mensajes con relevo (store-and-forward).
 * Cada instalación es una persona: perfil propio, ID = hash de su clave pública.
 */
public class Node {
    public static final int MAXLEN = 280, MAX_HOPS_CAP = 16, MAX_PHOTO = 16000;
    public static final long MAX_TTL = 7L * 86400;
    static final Pattern ID_RE = Pattern.compile("^[0-9a-f]{8,16}$");
    static final Pattern DST_RE = Pattern.compile("^[\\w*-]{1,32}$");
    static final Pattern COLOR_RE = Pattern.compile("^#[0-9a-fA-F]{6}$");
    static final String[] EMOJIS = {"😎", "🦊", "🐯", "🦁", "🐼", "🐸", "🦄", "🐙", "🚀", "🔥", "⚡", "🌴"};
    static final String[] COLORS = {"#ff4d6d", "#ffd23f", "#29d3c2", "#7c5cff", "#3ddc84", "#ff8a3d", "#38bdf8", "#f472b6"};

    public interface Listener {
        void onMessage(Map<String, Object> m);
    }

    public final File dir;
    public final Host host;
    public final Crypto.Identity id;
    public final Store st;
    public final Calls calls = new Calls();
    public final List<Listener> listeners = new CopyOnWriteArrayList<>();
    public volatile boolean accept = true;

    public Node(File dir, Host host) throws IOException, GeneralSecurityException {
        this.dir = dir;
        this.host = host;
        dir.mkdirs();
        File kf = new File(dir, "identity.key");
        if (kf.exists()) id = Crypto.decode(Store.readAll(kf));
        else {
            id = Crypto.newIdentity();
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(kf)) {
                o.write(id.encode());
            }
            kf.setReadable(false, false);
            kf.setReadable(true, true);
        }
        st = Store.open(new File(dir, "state.json"));
        synchronized (st) {
            if (st.m("name", "").isEmpty()) {
                int r = (int) (Math.abs(java.util.Arrays.hashCode(id.pub)) % 1000);
                st.meta.put("name", "encima-" + id.id.substring(0, 4));
                st.meta.put("emoji", EMOJIS[r % EMOJIS.length]);
                st.meta.put("color", COLORS[(r / 7) % COLORS.length]);
                st.meta.put("set", "0");
                st.meta.put("rev", "1");
                st.touch();
            }
        }
    }

    // ================= perfil =================
    public Map<String, Object> profile(boolean photo) {
        synchronized (st) {
            Map<String, Object> d = Json.of("node", id.id, "name", st.m("name", ""), "emoji", st.m("emoji", "🙂"),
                    "color", st.m("color", "#ffd23f"), "status", st.m("status", ""), "set", "1".equals(st.m("set", "0")),
                    "pub", Crypto.b64(id.pub));
            if (photo) d.put("photo", st.m("photo", ""));
            return d;
        }
    }

    public String rev() {
        synchronized (st) { return st.m("rev", "1"); }
    }

    public void setProfile(Map<String, Object> d) {
        String name = Json.s(d, "name").trim();
        if (name.isEmpty()) throw new IllegalArgumentException("pon tu nombre");
        if (name.length() > 24) name = name.substring(0, 24);
        synchronized (st) {
            String color = Json.s(d, "color", st.m("color", "#ffd23f"));
            if (!COLOR_RE.matcher(color).matches()) throw new IllegalArgumentException("color inválido");
            if (d.containsKey("photo")) {
                String ph = Json.s(d, "photo");
                if (!ph.isEmpty() && !(ph.startsWith("data:image/jpeg;base64,") && ph.length() <= MAX_PHOTO))
                    throw new IllegalArgumentException("foto inválida o muy grande");
                st.meta.put("photo", ph);
            }
            String emoji = Json.s(d, "emoji", st.m("emoji", "🙂"));
            st.meta.put("name", name);
            st.meta.put("emoji", emoji.length() > 4 ? emoji.substring(0, 4) : emoji);
            st.meta.put("color", color);
            String status = Json.s(d, "status");
            st.meta.put("status", status.length() > 60 ? status.substring(0, 60) : status);
            st.meta.put("set", "1");
            st.meta.put("rev", String.valueOf(Long.parseLong(st.m("rev", "1")) + 1));
            st.touch();
        }
        announce();
    }

    String avatar() {
        synchronized (st) { return st.m("emoji", "🙂") + "|" + st.m("color", "#ffd23f"); }
    }

    /** Cada contacto que conocemos (cuando llega su perfil o un paquete firmado suyo). */
    void learn(String nodeId, byte[] pub, String name, String av, String status) {
        if (nodeId.equals(id.id)) return;
        synchronized (st) {
            Map<String, Object> c = st.contacts.get(nodeId);
            if (c == null) {
                c = new LinkedHashMap<>();
                st.contacts.put(nodeId, c);
            }
            c.put("pub", Crypto.b64(pub));
            if (!name.isEmpty()) c.put("name", name);
            String[] a = av.split("\\|");
            if (a.length == 2 && COLOR_RE.matcher(a[1]).matches()) {
                c.put("emoji", a[0]);
                c.put("color", a[1]);
            }
            if (status != null) c.put("status", status);
            c.put("seen", System.currentTimeMillis() / 1000);
            st.touch();
        }
    }

    /** Perfil completo (con foto) recibido directo de un vecino por el canal seguro. */
    public void saveContactProfile(String nodeId, byte[] pub, Map<String, Object> p) {
        if (!Crypto.idOf(pub).equals(nodeId)) return;
        String ph = Json.s(p, "photo");
        if (!(ph.startsWith("data:image/jpeg;base64,") && ph.length() <= MAX_PHOTO)) ph = "";
        String color = Json.s(p, "color");
        learn(nodeId, pub, Json.s(p, "name"), Json.s(p, "emoji") + "|" + (COLOR_RE.matcher(color).matches() ? color : "#ffd23f"), Json.s(p, "status"));
        synchronized (st) {
            st.contacts.get(nodeId).put("photo", ph);
            st.touch();
        }
    }

    public Map<String, Object> contactsMap() {
        synchronized (st) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Map<String, Object>> e : st.contacts.entrySet()) {
                Map<String, Object> c = new LinkedHashMap<>(e.getValue());
                c.remove("pub");
                m.put(e.getKey(), c);
            }
            return m;
        }
    }

    // ================= mensajes =================
    private static String canon(Map<String, Object> r) {
        return Json.s(r, "id") + "|" + Json.s(r, "src") + "|" + Json.s(r, "dst") + "|" + Json.s(r, "kind") + "|" + Json.s(r, "wire")
                + "|" + Json.s(r, "enc") + "|" + Json.n(r, "created", 0) + "|" + Json.n(r, "max", 0) + "|" + Json.s(r, "fname")
                + "|" + Json.s(r, "av");
    }

    private Map<String, Object> author(String kind, String to, String wire, String enc, String plain, long ttl, int maxHops) throws GeneralSecurityException {
        long now = System.currentTimeMillis();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", Crypto.hex(Crypto.rand(6)));
        r.put("src", id.id);
        synchronized (st) {
            r.put("fname", st.m("name", ""));
            r.put("av", avatar());
        }
        r.put("kind", kind);
        r.put("dst", to);
        r.put("wire", wire);
        r.put("enc", enc);
        r.put("plain", plain);
        r.put("ttl", ttl);
        r.put("hops", 0L);
        r.put("max", (long) maxHops);
        r.put("created", now / 1000);
        r.put("recv", now);
        r.put("mine", true);
        r.put("pub", Crypto.b64(id.pub));
        r.put("sig", Crypto.b64(Crypto.sign(id.priv, canon(r).getBytes(StandardCharsets.UTF_8))));
        return r;
    }

    public String send(String to, String text, long ttl, int maxHops) {
        to = to == null || to.trim().isEmpty() ? "*" : to.trim();
        text = text == null ? "" : text.trim();
        if (text.isEmpty() || text.length() > MAXLEN) throw new IllegalArgumentException("texto vacío o de más de " + MAXLEN + " caracteres");
        if (!DST_RE.matcher(to).matches()) throw new IllegalArgumentException("destino inválido");
        ttl = Math.max(1, Math.min(ttl, MAX_TTL));
        maxHops = Math.max(1, Math.min(maxHops, MAX_HOPS_CAP));
        try {
            Map<String, Object> r;
            if ("*".equals(to)) r = author("m", to, text, "", text, ttl, maxHops);
            else {
                byte[] pub;
                synchronized (st) {
                    Map<String, Object> c = st.contacts.get(to);
                    if (c == null || Json.s(c, "pub").isEmpty()) throw new IllegalArgumentException("todavía no tengo la clave de ese contacto");
                    pub = Crypto.unb64(Json.s(c, "pub"));
                }
                r = author("m", to, "", Crypto.b64(Crypto.seal(id, pub, text.getBytes(StandardCharsets.UTF_8))), text, ttl, maxHops);
            }
            synchronized (st) {
                st.msgs.put(Json.s(r, "id"), r);
                st.touch();
            }
            return Json.s(r, "id");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Presencia: un paquete firmado que viaja por la malla para que todos conozcan tu clave y tu perfil. */
    public void announce() {
        try {
            String status;
            synchronized (st) { status = st.m("status", ""); }
            Map<String, Object> r = author("p", "*", status, "", "", 86400, 8);
            synchronized (st) {
                for (java.util.Iterator<Map<String, Object>> it = st.msgs.values().iterator(); it.hasNext(); ) {
                    Map<String, Object> o = it.next();
                    if (Json.b(o, "mine", false) && "p".equals(Json.s(o, "kind"))) it.remove();   // solo la última
                }
                st.msgs.put(Json.s(r, "id"), r);
                st.touch();
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public String receive(Map<String, Object> p) {
        try {
            String mid = Json.s(p, "id"), src = Json.s(p, "from"), dst = Json.s(p, "to"), kind = Json.s(p, "kind", "m");
            String wire = Json.s(p, "text"), enc = Json.s(p, "enc"), fname = Json.s(p, "fname"), av = Json.s(p, "av");
            long ttl = Json.n(p, "ttl", 0), hops = Json.n(p, "hops", 0), mh = Json.n(p, "max_hops", 8), created = Json.n(p, "created", 0);
            if (!ID_RE.matcher(mid).matches() || !DST_RE.matcher(dst).matches() || !ID_RE.matcher(src).matches()) return "bad";
            if (!("m".equals(kind) || "p".equals(kind)) || wire.length() > MAXLEN || enc.length() > 1000 || fname.length() > 32 || av.length() > 20) return "bad";
            if ("m".equals(kind) && wire.isEmpty() && enc.isEmpty()) return "bad";
            byte[] pub = Crypto.unb64(Json.s(p, "pub"));
            if (!Crypto.idOf(pub).equals(src)) return "bad";                       // el ID es el hash de la clave
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", mid); r.put("src", src); r.put("dst", dst); r.put("kind", kind); r.put("wire", wire); r.put("enc", enc);
            r.put("created", created); r.put("max", mh); r.put("fname", fname); r.put("av", av);
            byte[] sig = Crypto.unb64(Json.s(p, "sig"));
            if (!Crypto.verify(pub, canon(r).getBytes(StandardCharsets.UTF_8), sig)) return "bad";   // autoría comprobada
            if (ttl <= 0) return "expired";
            if (mh > MAX_HOPS_CAP || hops > mh) return "hops";
            String plain = wire;
            if (!enc.isEmpty() && dst.equals(id.id)) {
                try {
                    plain = new String(Crypto.open(id, pub, Crypto.unb64(enc)), StandardCharsets.UTF_8);
                } catch (GeneralSecurityException e) {
                    return "bad";
                }
            } else if (!enc.isEmpty()) plain = "";
            r.put("plain", plain); r.put("ttl", Math.min(ttl, MAX_TTL)); r.put("hops", hops); r.put("recv", System.currentTimeMillis());
            r.put("mine", false); r.put("pub", Json.s(p, "pub")); r.put("sig", Json.s(p, "sig"));
            synchronized (st) {
                if (st.msgs.containsKey(mid)) return "dup";
                st.msgs.put(mid, r);
                st.touch();
            }
            learn(src, pub, fname, av, "p".equals(kind) ? wire : null);
            if ("m".equals(kind) && (dst.equals(id.id) || "*".equals(dst))) {
                Map<String, Object> ev = Json.of("id", mid, "from", src, "fname", fname, "to", dst, "text", plain, "hops", hops);
                for (Listener l : listeners) {
                    try { l.onMessage(ev); } catch (RuntimeException ignore) { /* una jugada rota no frena el relevo */ }
                }
            }
            return "new";
        } catch (RuntimeException e) {
            return "bad";
        }
    }

    private Map<String, Object> packet(Map<String, Object> r, long now) {
        long left = Json.n(r, "ttl", 0) - (now - Json.n(r, "recv", 0)) / 1000;
        return Json.of("id", r.get("id"), "from", r.get("src"), "fname", r.get("fname"), "av", r.get("av"), "kind", r.get("kind"),
                "to", r.get("dst"), "text", r.get("wire"), "enc", r.get("enc"), "ttl", left, "hops", Json.n(r, "hops", 0) + 1,
                "max_hops", r.get("max"), "created", r.get("created"), "pub", r.get("pub"), "sig", r.get("sig"));
    }

    private boolean forwardable(Map<String, Object> r, long now) {
        return Json.n(r, "recv", 0) + Json.n(r, "ttl", 0) * 1000 > now + 1000 && !id.id.equals(Json.s(r, "dst"))
                && Json.n(r, "hops", 0) + 1 <= Json.n(r, "max", 8);
    }

    public List<Map<String, Object>> outgoing() {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (st) {
            for (Map<String, Object> r : st.msgs.values()) {
                if (out.size() >= 500) break;
                if (forwardable(r, now)) out.add(packet(r, now));
            }
        }
        return out;
    }

    public List<String> ids() {
        long now = System.currentTimeMillis();
        List<String> out = new ArrayList<>();
        synchronized (st) {
            for (Map<String, Object> r : st.msgs.values()) if (out.size() < 2000 && forwardable(r, now)) out.add(Json.s(r, "id"));
        }
        return out;
    }

    public List<Map<String, Object>> getPackets(List<Object> ids) {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (st) {
            for (Object o : ids) {
                if (out.size() >= 50) break;
                Map<String, Object> r = st.msgs.get(String.valueOf(o));
                if (r != null && forwardable(r, now)) out.add(packet(r, now));
            }
        }
        return out;
    }

    public boolean has(String mid) {
        synchronized (st) { return st.msgs.containsKey(mid); }
    }

    public List<Map<String, Object>> inbox() {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        synchronized (st) {
            for (Map<String, Object> r : st.msgs.values()) {
                if (!"m".equals(Json.s(r, "kind"))) continue;
                boolean mine = Json.b(r, "mine", false);
                String dst = Json.s(r, "dst");
                if (!(mine || dst.equals(id.id) || "*".equals(dst))) continue;
                rows.add(Json.of("id", r.get("id"), "from", r.get("src"), "fname", r.get("fname"), "av", r.get("av"), "to", dst,
                        "text", r.get("plain"), "hops", r.get("hops"), "mine", mine, "e2e", !Json.s(r, "enc").isEmpty(),
                        "age", (now - Json.n(r, "recv", 0)) / 1000, "recv", Json.n(r, "recv", 0)));
            }
        }
        Collections.sort(rows, (a, b) -> Long.compare(Json.n(a, "recv", 0), Json.n(b, "recv", 0)));
        return rows.size() > 150 ? rows.subList(rows.size() - 150, rows.size()) : rows;
    }

    public Map<String, Object> stats() {
        int total;
        synchronized (st) { total = st.msgs.size(); }
        return Json.of("total", total, "queue", ids().size());
    }

    public void purge() {
        long now = System.currentTimeMillis();
        synchronized (st) {
            for (java.util.Iterator<Map<String, Object>> it = st.msgs.values().iterator(); it.hasNext(); ) {
                Map<String, Object> r = it.next();
                if (Json.n(r, "recv", 0) + Json.n(r, "ttl", 0) * 1000 < now - 60000) it.remove();
            }
            st.touch();
        }
    }

    // ================= respaldo =================
    public String exportBackup() {
        synchronized (st) {
            return Json.str(Json.of("version", 2, "node", id.id, "msgs", st.msgs, "contacts", st.contacts, "peers", st.peers, "rules", st.rules));
        }
    }

    public int importBackup(Map<String, Object> d) {
        int n = 0;
        synchronized (st) {
            for (Map.Entry<String, Object> e : Json.map(d.get("msgs")).entrySet()) {
                if (!st.msgs.containsKey(e.getKey())) {
                    Map<String, Object> r = Json.map(e.getValue());
                    if (!Json.b(r, "mine", false) || id.id.equals(Json.s(r, "src"))) {
                        st.msgs.put(e.getKey(), r);
                        n++;
                    }
                }
            }
            for (Map.Entry<String, Object> e : Json.map(d.get("contacts")).entrySet()) if (!st.contacts.containsKey(e.getKey())) st.contacts.put(e.getKey(), Json.map(e.getValue()));
            st.touch();
        }
        return n;
    }

    public String shortId() { return id.id; }
}

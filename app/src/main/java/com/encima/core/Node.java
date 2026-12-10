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

    /** Registrar (o quitar) a un amigo: queda guardado y se le puede escribir aunque no esté cerca. */
    public void setFriend(String nodeId, boolean on) {
        synchronized (st) {
            Map<String, Object> c = st.contacts.get(nodeId);
            if (c == null) throw new IllegalArgumentException("todavía no conozco a esa persona");
            c.put("friend", on);
            st.touch();
        }
    }

    public Map<String, Object> contactsMap() {
        synchronized (st) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Map<String, Object>> e : st.contacts.entrySet()) {
                Map<String, Object> c = new LinkedHashMap<>(e.getValue());
                c.put("ready", !Json.s(e.getValue(), "pub").isEmpty());
                c.put("friend", Json.b(e.getValue(), "friend", false));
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
                + "|" + Json.s(r, "av") + "|" + Json.s(r, "mid") + "|" + Json.s(r, "grp") + "|" + Json.s(r, "gname") + "|" + Json.s(r, "gmem");
    }

    private Map<String, Object> author(String kind, String to, String wire, String enc, String plain, long ttl, int maxHops,
                                       String mid, String grp, String gname, String gmem) throws GeneralSecurityException {
        long now = System.currentTimeMillis();
        Map<String, Object> r = new LinkedHashMap<>();
        String mid0 = Crypto.hex(Crypto.rand(6));
        r.put("id", mid0);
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
        r.put("mid", mid == null || mid.isEmpty() ? mid0 : mid);
        r.put("grp", grp);
        r.put("gname", gname);
        r.put("gmem", gmem);
        r.put("pub", Crypto.b64(id.pub));
        r.put("sig", Crypto.b64(Crypto.sign(id.priv, canon(r).getBytes(StandardCharsets.UTF_8))));
        return r;
    }

    private byte[] contactPub(String nodeId) {
        synchronized (st) {
            Map<String, Object> c = st.contacts.get(nodeId);
            if (c == null || Json.s(c, "pub").isEmpty()) return null;
            return Crypto.unb64(Json.s(c, "pub"));
        }
    }

    public String contactName(String nodeId) {
        synchronized (st) {
            Map<String, Object> c = st.contacts.get(nodeId);
            String n = c == null ? "" : Json.s(c, "name");
            return n.isEmpty() ? nodeId.substring(0, Math.min(6, nodeId.length())) : n;
        }
    }

    /** Presencia: un paquete firmado que viaja por la malla para que todos conozcan tu clave y tu perfil. */
    public void announce() {
        try {
            String status;
            synchronized (st) { status = st.m("status", ""); }
            Map<String, Object> r = author("p", "*", status, "", "", 86400, 8, "", "", "", "");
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

    /** to: "*" (todos), id de contacto (privado) o "g:<grupo>" (grupo). */
    public String send(String to, String text, long ttl, int maxHops) {
        to = to == null || to.trim().isEmpty() ? "*" : to.trim();
        text = text == null ? "" : text.trim();
        if (text.isEmpty() || text.length() > MAXLEN) throw new IllegalArgumentException("texto vacío o de más de " + MAXLEN + " caracteres");
        ttl = Math.max(1, Math.min(ttl, MAX_TTL));
        maxHops = Math.max(1, Math.min(maxHops, MAX_HOPS_CAP));
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            if (to.startsWith("g:")) {
                String gid = to.substring(2);
                Map<String, Object> g;
                synchronized (st) { g = st.groups.get(gid); }
                if (g == null || Json.b(g, "left", false)) throw new IllegalArgumentException("ese grupo ya no existe");
                List<String> mem = new ArrayList<>();
                for (Object o : Json.list(g, "members")) mem.add(String.valueOf(o));
                String gmem = String.join(",", mem), gname = Json.s(g, "name"), mid = Crypto.hex(Crypto.rand(6));
                for (String m : mem) {
                    if (m.equals(id.id)) continue;
                    byte[] pub = contactPub(m);
                    if (pub == null) throw new IllegalArgumentException("todavía no tengo la clave de " + contactName(m));
                    out.add(author("m", m, "", Crypto.b64(Crypto.seal(id, pub, text.getBytes(StandardCharsets.UTF_8))), text, ttl, maxHops, mid, gid, gname, gmem));
                }
            } else {
                if (!DST_RE.matcher(to).matches()) throw new IllegalArgumentException("destino inválido");
                if ("*".equals(to)) out.add(author("m", to, text, "", text, ttl, maxHops, "", "", "", ""));
                else {
                    byte[] pub = contactPub(to);
                    if (pub == null) throw new IllegalArgumentException("todavía no tengo la clave de ese contacto");
                    out.add(author("m", to, "", Crypto.b64(Crypto.seal(id, pub, text.getBytes(StandardCharsets.UTF_8))), text, ttl, maxHops, "", "", "", ""));
                }
            }
            synchronized (st) {
                for (Map<String, Object> r : out) st.msgs.put(Json.s(r, "id"), r);
                st.touch();
            }
            return Json.s(out.get(0), "mid");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- grupos ----
    public String createGroup(String name, List<Object> members) {
        name = name == null ? "" : name.trim();
        if (name.isEmpty() || name.length() > 30) throw new IllegalArgumentException("ponle un nombre al grupo (hasta 30 letras)");
        List<Object> mem = new ArrayList<>();
        mem.add(id.id);
        for (Object o : members) {
            String m = String.valueOf(o);
            if (m.equals(id.id) || mem.contains(m)) continue;
            if (contactPub(m) == null) throw new IllegalArgumentException("todavía no tengo la clave de " + contactName(m));
            mem.add(m);
        }
        if (mem.size() < 2) throw new IllegalArgumentException("elige al menos una persona");
        if (mem.size() > 10) throw new IllegalArgumentException("un grupo admite hasta 10 personas");
        String gid = Crypto.hex(Crypto.rand(6));
        synchronized (st) {
            st.groups.put(gid, Json.of("name", name, "members", mem, "owner", id.id, "created", System.currentTimeMillis() / 1000));
            st.touch();
        }
        send("g:" + gid, "👋 Creé el grupo «" + name + "»", 7 * 86400, 8);      // así les llega a los demás
        return "g:" + gid;
    }

    public void leaveGroup(String gid) {
        synchronized (st) {
            Map<String, Object> g = st.groups.get(gid);
            if (g != null) g.put("left", true);
            st.touch();
        }
    }

    private void updateGroup(String gid, String gname, String gmem, String src) {
        List<Object> mem = new ArrayList<>();
        for (String m : gmem.split(",")) mem.add(m);
        if (!mem.contains(id.id) || !mem.contains(src)) return;
        synchronized (st) {
            Map<String, Object> g = st.groups.get(gid);
            if (g != null && Json.b(g, "left", false)) return;
            if (g == null) st.groups.put(gid, Json.of("name", gname, "members", mem, "owner", src, "created", System.currentTimeMillis() / 1000));
            else if (Json.s(g, "owner").equals(src)) { g.put("name", gname); g.put("members", mem); }
            st.touch();
        }
    }

    public String receive(Map<String, Object> p) {
        try {
            String mid = Json.s(p, "id"), src = Json.s(p, "from"), dst = Json.s(p, "to"), kind = Json.s(p, "kind", "m");
            String wire = Json.s(p, "text"), enc = Json.s(p, "enc"), fname = Json.s(p, "fname"), av = Json.s(p, "av");
            String lmid = Json.s(p, "mid"), grp = Json.s(p, "g"), gname = Json.s(p, "gn"), gmem = Json.s(p, "gm");
            long ttl = Json.n(p, "ttl", 0), hops = Json.n(p, "hops", 0), mh = Json.n(p, "max_hops", 8), created = Json.n(p, "created", 0);
            if (!ID_RE.matcher(mid).matches() || !DST_RE.matcher(dst).matches() || !ID_RE.matcher(src).matches() || !ID_RE.matcher(lmid).matches()) return "bad";
            if (!("m".equals(kind) || "p".equals(kind)) || wire.length() > MAXLEN || enc.length() > 1000 || fname.length() > 32 || av.length() > 20) return "bad";
            if ("m".equals(kind) && wire.isEmpty() && enc.isEmpty()) return "bad";
            if (!grp.isEmpty()) {
                if (!ID_RE.matcher(grp).matches() || gname.length() > 30 || gmem.length() > 200) return "bad";
                String[] ms = gmem.split(",");
                if (ms.length > 10) return "bad";
                for (String m : ms) if (!ID_RE.matcher(m).matches()) return "bad";
            }
            byte[] pub = Crypto.unb64(Json.s(p, "pub"));
            if (!Crypto.idOf(pub).equals(src)) return "bad";                       // el ID es el hash de la clave
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", mid); r.put("src", src); r.put("dst", dst); r.put("kind", kind); r.put("wire", wire); r.put("enc", enc);
            r.put("created", created); r.put("max", mh); r.put("fname", fname); r.put("av", av);
            r.put("mid", lmid); r.put("grp", grp); r.put("gname", gname); r.put("gmem", gmem);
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
            if ("m".equals(kind) && dst.equals(id.id) && !grp.isEmpty()) updateGroup(grp, gname, gmem, src);
            if ("m".equals(kind) && (dst.equals(id.id) || "*".equals(dst))) {
                Map<String, Object> ev = Json.of("id", mid, "from", src, "fname", fname, "to", dst, "text", plain, "hops", hops, "grp", grp, "gname", gname);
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
                "max_hops", r.get("max"), "created", r.get("created"), "pub", r.get("pub"), "sig", r.get("sig"),
                "mid", r.get("mid"), "g", r.get("grp"), "gn", r.get("gname"), "gm", r.get("gmem"));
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

    // ================= conversaciones =================
    /** "*" = todos, g:<id> = grupo, <id> = privado. null si el mensaje no es de chat para mí. */
    private String convKey(Map<String, Object> r) {
        if (!"m".equals(Json.s(r, "kind"))) return null;
        boolean mine = Json.b(r, "mine", false);
        String dst = Json.s(r, "dst"), grp = Json.s(r, "grp");
        if (!grp.isEmpty()) return mine || dst.equals(id.id) ? "g:" + grp : null;
        if ("*".equals(dst)) return "*";
        if (mine) return dst;
        return dst.equals(id.id) ? Json.s(r, "src") : null;
    }

    private Map<String, Object> msgView(Map<String, Object> r, long now) {
        boolean mine = Json.b(r, "mine", false);
        return Json.of("id", r.get("id"), "from", r.get("src"), "fname", r.get("fname"), "av", r.get("av"), "to", r.get("dst"),
                "text", r.get("plain"), "hops", r.get("hops"), "mine", mine, "e2e", !Json.s(r, "enc").isEmpty(),
                "age", (now - Json.n(r, "recv", 0)) / 1000, "recv", Json.n(r, "recv", 0));
    }

    public List<Map<String, Object>> chats() {
        long now = System.currentTimeMillis();
        Map<String, Map<String, Object>> by = new LinkedHashMap<>();
        Map<String, Boolean> seen = new java.util.HashMap<>();
        synchronized (st) {
            for (Map<String, Object> r : st.msgs.values()) {
                String key = convKey(r);
                if (key == null) continue;
                boolean mine = Json.b(r, "mine", false);
                if (mine && key.startsWith("g:")) {                                // un grupo se manda N veces: contar una
                    if (seen.containsKey(Json.s(r, "mid"))) continue;
                    seen.put(Json.s(r, "mid"), true);
                }
                Map<String, Object> c = by.get(key);
                if (c == null) {
                    c = Json.of("key", key, "unread", 0L, "last", null, "t", 0L);
                    by.put(key, c);
                }
                long t = Json.n(r, "recv", 0);
                if (t >= Json.n(c, "t", 0)) { c.put("t", t); c.put("last", Json.of("text", r.get("plain"), "mine", mine, "from", Json.s(r, "fname"))); }
                if (!mine && t > Json.n(st.reads, key, 0)) c.put("unread", Json.n(c, "unread", 0) + 1);
            }
            if (!by.containsKey("*")) by.put("*", Json.of("key", "*", "unread", 0L, "last", null, "t", 0L));
            for (Map.Entry<String, Map<String, Object>> g : st.groups.entrySet()) {
                if (Json.b(g.getValue(), "left", false)) continue;
                String key = "g:" + g.getKey();
                if (!by.containsKey(key)) by.put(key, Json.of("key", key, "unread", 0L, "last", null, "t", Json.n(g.getValue(), "created", 0) * 1000));
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> c : by.values()) {
                String key = Json.s(c, "key");
                if (key.startsWith("g:") && (!st.groups.containsKey(key.substring(2)) || Json.b(st.groups.get(key.substring(2)), "left", false))) continue;
                decorate(c, key);
                out.add(c);
            }
            Collections.sort(out, (a, b) -> {
                if ("*".equals(a.get("key"))) return -1;
                if ("*".equals(b.get("key"))) return 1;
                return Long.compare(Json.n(b, "t", 0), Json.n(a, "t", 0));
            });
            return out;
        }
    }

    private void decorate(Map<String, Object> c, String key) {
        if ("*".equals(key)) { c.put("type", "all"); c.put("title", "Todos los cercanos"); c.put("emoji", "📢"); c.put("color", "#7c5cff"); return; }
        if (key.startsWith("g:")) {
            Map<String, Object> g = st.groups.get(key.substring(2));
            c.put("type", "group"); c.put("title", Json.s(g, "name")); c.put("emoji", "👥"); c.put("color", "#29d3c2");
            c.put("count", Json.list(g, "members").size());
            return;
        }
        Map<String, Object> ct = st.contacts.get(key);
        c.put("type", "dm"); c.put("title", contactName(key));
        c.put("emoji", ct == null ? "" : Json.s(ct, "emoji")); c.put("color", ct == null ? "" : Json.s(ct, "color")); c.put("photo", ct == null ? "" : Json.s(ct, "photo"));
        c.put("ready", ct != null && !Json.s(ct, "pub").isEmpty());
    }

    public Map<String, Object> chat(String key) {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Boolean> seen = new java.util.HashMap<>();
        Map<String, Object> head = Json.of("key", key, "unread", 0L);
        synchronized (st) {
            if (key.startsWith("g:") && (!st.groups.containsKey(key.substring(2)))) throw new IllegalArgumentException("ese grupo no existe");
            for (Map<String, Object> r : st.msgs.values()) {
                if (!key.equals(convKey(r))) continue;
                if (Json.b(r, "mine", false) && key.startsWith("g:")) {
                    if (seen.containsKey(Json.s(r, "mid"))) continue;
                    seen.put(Json.s(r, "mid"), true);
                }
                rows.add(msgView(r, now));
            }
            decorate(head, key);
            if (key.startsWith("g:")) {
                List<Object> mem = new ArrayList<>();
                for (Object o : Json.list(st.groups.get(key.substring(2)), "members")) {
                    String m = String.valueOf(o);
                    Map<String, Object> ct = st.contacts.get(m);
                    mem.add(Json.of("id", m, "name", m.equals(id.id) ? "Tú" : contactName(m), "emoji", ct == null ? "" : Json.s(ct, "emoji"), "color", ct == null ? "" : Json.s(ct, "color")));
                }
                head.put("members", mem);
            }
        }
        Collections.sort(rows, (a, b) -> Long.compare(Json.n(a, "recv", 0), Json.n(b, "recv", 0)));
        head.put("msgs", rows.size() > 200 ? rows.subList(rows.size() - 200, rows.size()) : rows);
        return head;
    }

    public void markRead(String key) {
        synchronized (st) {
            st.reads.put(key, System.currentTimeMillis());
            st.touch();
        }
    }

    public long unreadTotal() {
        long n = 0;
        for (Map<String, Object> c : chats()) n += Json.n(c, "unread", 0);
        return n;
    }

    public List<Map<String, Object>> inbox() {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> rows = new ArrayList<>();
        synchronized (st) {
            for (Map<String, Object> r : st.msgs.values()) if (convKey(r) != null) rows.add(msgView(r, now));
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

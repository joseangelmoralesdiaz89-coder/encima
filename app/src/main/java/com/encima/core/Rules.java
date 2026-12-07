package com.encima.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Jugadas: automatizaciones offline tipo Zapier (cuando pasa X -> haz Y). Sin shell, sin internet. */
public final class Rules {
    public static final String AUTO = "⚙ ";
    static final int LIMIT = 10;
    static final long WINDOW_MS = 60000;
    static final Pattern NAME_RE = Pattern.compile("^[\\w-]{1,32}$");
    static final String[] TRIGGERS = {"msg", "file", "apk", "peer", "hook", "timer"};
    static final String[] ACTIONS = {"send", "notify", "vibrate", "hook"};

    private final Node node;
    private Net net;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "encima-rule");
        t.setDaemon(true);
        return t;
    });
    private final Map<Long, java.util.ArrayDeque<Long>> hist = new HashMap<>();

    public Rules(Node node) {
        this.node = node;
        node.listeners.add(m -> fire("msg", m));
    }

    void bind(Net n) {
        this.net = n;
    }

    static String render(String tpl, Map<String, Object> ctx) {
        Matcher m = Pattern.compile("\\{(\\w+)\\}").matcher(tpl == null ? "" : tpl);
        StringBuffer sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf(ctx.getOrDefault(m.group(1), ""))));
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean in(String[] a, String v) {
        for (String x : a) if (x.equals(v)) return true;
        return false;
    }

    // ---- CRUD ----
    @SuppressWarnings("unchecked")
    public void save(Map<String, Object> d) {
        Map<String, Object> t = Json.map(d.get("trigger"));
        String type = Json.s(t, "type");
        if (!in(TRIGGERS, type)) throw new IllegalArgumentException("disparador desconocido");
        Map<String, Object> trig = new LinkedHashMap<>();
        trig.put("type", type);
        for (String k : new String[]{"from", "contains", "ext", "verdict", "state", "name"}) {
            String v = Json.s(t, k).trim();
            if (!v.isEmpty()) trig.put(k, v.length() > 80 ? v.substring(0, 80) : v);
        }
        if (Json.b(t, "auto", false)) trig.put("auto", true);
        if (type.equals("timer")) {
            long every = Json.n(t, "every", 0);
            if (every < 10) throw new IllegalArgumentException("el mínimo son 10 segundos");
            trig.put("every", every);
        }
        if (type.equals("hook") && !NAME_RE.matcher(Json.s(trig, "name")).matches())
            throw new IllegalArgumentException("el aviso necesita un nombre (letras, números, - o _)");
        List<Object> acts = Json.list(d, "actions");
        if (acts.isEmpty() || acts.size() > 5) throw new IllegalArgumentException("pon entre 1 y 5 acciones");
        List<Object> clean = new ArrayList<>();
        for (Object o : acts) {
            Map<String, Object> a = Json.map(o), x = new LinkedHashMap<>();
            String at = Json.s(a, "type");
            if (!in(ACTIONS, at)) throw new IllegalArgumentException("acción no permitida: " + at);
            x.put("type", at);
            for (String k : new String[]{"to", "title", "text", "peer", "name"}) {
                String v = Json.s(a, k).trim();
                if (!v.isEmpty()) x.put(k, v.length() > 280 ? v.substring(0, 280) : v);
            }
            if (at.equals("hook") && !NAME_RE.matcher(Json.s(x, "name")).matches()) throw new IllegalArgumentException("el aviso necesita un nombre");
            clean.add(x);
        }
        String name = Json.s(d, "name", "Jugada").trim();
        if (name.isEmpty()) name = "Jugada";
        synchronized (node.st) {
            long id = Json.n(d, "id", 0);
            Map<String, Object> r = null;
            for (Map<String, Object> x : node.st.rules) if (Json.n(x, "id", -1) == id && id != 0) r = x;
            if (r == null) {
                r = new LinkedHashMap<>();
                id = Long.parseLong(node.st.m("rule_seq", "0")) + 1;
                node.st.meta.put("rule_seq", String.valueOf(id));
                r.put("id", id);
                r.put("enabled", true);
                r.put("runs", 0L);
                r.put("last_run", System.currentTimeMillis());
                node.st.rules.add(r);
            }
            r.put("name", name.length() > 40 ? name.substring(0, 40) : name);
            r.put("trigger", trig);
            r.put("actions", clean);
            node.st.touch();
        }
    }

    public List<Map<String, Object>> list() {
        synchronized (node.st) {
            List<Map<String, Object>> o = new ArrayList<>();
            for (Map<String, Object> r : node.st.rules) o.add(new LinkedHashMap<>(r));
            return o;
        }
    }

    public Map<String, Object> get(long id) {
        for (Map<String, Object> r : list()) if (Json.n(r, "id", -1) == id) return r;
        return null;
    }

    public void delete(long id) {
        synchronized (node.st) {
            for (java.util.Iterator<Map<String, Object>> it = node.st.rules.iterator(); it.hasNext(); ) if (Json.n(it.next(), "id", -1) == id) it.remove();
            node.st.touch();
        }
    }

    public void toggle(long id, boolean on) {
        synchronized (node.st) {
            for (Map<String, Object> r : node.st.rules) if (Json.n(r, "id", -1) == id) r.put("enabled", on);
            node.st.touch();
        }
    }

    public List<Map<String, Object>> log() {
        synchronized (node.st) {
            List<Map<String, Object>> o = new ArrayList<>(node.st.runs);
            Collections.reverse(o);
            return o.size() > 30 ? o.subList(0, 30) : o;
        }
    }

    // ---- disparo ----
    static boolean match(Map<String, Object> t, String event, Map<String, Object> c) {
        if (!Json.s(t, "type").equals(event)) return false;
        switch (event) {
            case "msg": {
                String txt = Json.s(c, "text");
                if (txt.startsWith(AUTO) && !Json.b(t, "auto", false)) return false;
                if (!Json.s(t, "from").isEmpty() && !Json.s(t, "from").equals(Json.s(c, "from"))) return false;
                return txt.toLowerCase().contains(Json.s(t, "contains").toLowerCase());
            }
            case "file":
                return Json.s(c, "file").toLowerCase().endsWith(Json.s(t, "ext").toLowerCase());
            case "apk":
                return Json.s(t, "verdict").isEmpty() || Json.s(t, "verdict").equalsIgnoreCase(Json.s(c, "verdict"));
            case "peer":
                return Json.s(t, "state").isEmpty() || Json.s(t, "state").equals(Json.s(c, "state"));
            case "hook":
                return Json.s(t, "name").equals(Json.s(c, "name"));
            default:
                return false;
        }
    }

    public void fire(String event, Map<String, Object> ctx) {
        for (Map<String, Object> r : list()) {
            if (Json.b(r, "enabled", true) && match(Json.map(r.get("trigger")), event, ctx)) pool.execute(() -> run(r, ctx));
        }
    }

    /** Jugadas de reloj: llamar cada pocos segundos. */
    public void tick() {
        long now = System.currentTimeMillis();
        for (Map<String, Object> r : list()) {
            Map<String, Object> t = Json.map(r.get("trigger"));
            if (!Json.b(r, "enabled", true) || !"timer".equals(Json.s(t, "type"))) continue;
            if (now - Json.n(r, "last_run", 0) >= Json.n(t, "every", 3600) * 1000) {
                synchronized (node.st) {
                    for (Map<String, Object> x : node.st.rules) if (Json.n(x, "id", -1) == Json.n(r, "id", -2)) x.put("last_run", now);
                }
                Map<String, Object> ctx = Json.of("time", new java.text.SimpleDateFormat("HH:mm").format(new java.util.Date()));
                pool.execute(() -> run(r, ctx));
            }
        }
    }

    public Map<String, Object> run(Map<String, Object> r, Map<String, Object> ctx) {
        long id = Json.n(r, "id", 0), now = System.currentTimeMillis();
        synchronized (hist) {
            java.util.ArrayDeque<Long> h = hist.get(id);
            if (h == null) hist.put(id, h = new java.util.ArrayDeque<>());
            while (!h.isEmpty() && now - h.peekFirst() > WINDOW_MS) h.pollFirst();
            if (h.size() >= LIMIT) return log(r, false, "limitada: más de " + LIMIT + " por minuto");
            h.addLast(now);
        }
        List<String> res = new ArrayList<>();
        for (Object o : Json.list(r, "actions")) {
            Map<String, Object> a = Json.map(o);
            try {
                res.add(act(a, ctx));
            } catch (RuntimeException e) {
                return log(r, false, Json.s(a, "type") + ": " + e.getMessage());
            }
        }
        return log(r, true, String.join(" · ", res));
    }

    private Map<String, Object> log(Map<String, Object> r, boolean ok, String info) {
        synchronized (node.st) {
            node.st.runs.add(Json.of("rule_id", r.get("id"), "name", r.get("name"), "at", System.currentTimeMillis() / 1000, "ok", ok,
                    "info", info.length() > 200 ? info.substring(0, 200) : info));
            while (node.st.runs.size() > 100) node.st.runs.remove(0);
            for (Map<String, Object> x : node.st.rules) {
                if (Json.n(x, "id", -1) == Json.n(r, "id", -2)) {
                    x.put("runs", Json.n(x, "runs", 0) + 1);
                    x.put("last_run", System.currentTimeMillis());
                }
            }
            node.st.touch();
        }
        return Json.of("ok", ok, "info", info);
    }

    private String act(Map<String, Object> a, Map<String, Object> ctx) {
        switch (Json.s(a, "type")) {
            case "send": {
                String to = render(Json.s(a, "to", "*"), ctx).trim();
                if (to.isEmpty()) to = "*";
                String text = AUTO + render(Json.s(a, "text"), ctx);
                node.send(to, text.length() > Node.MAXLEN ? text.substring(0, Node.MAXLEN) : text, 86400, 8);
                return "mensaje en cola para " + to;
            }
            case "notify":
                node.host.notify(render(Json.s(a, "title", "Encima"), ctx), render(Json.s(a, "text"), ctx));
                return "notificación";
            case "vibrate":
                node.host.vibrate(300);
                return "vibración";
            default: {
                if (net == null) throw new IllegalStateException("sin red");
                int n = net.hookPeers(Json.s(a, "peer", "all"), Json.s(a, "name"), render(Json.s(a, "text"), ctx));
                return "aviso entregado a " + n + " vecino(s)";
            }
        }
    }
}

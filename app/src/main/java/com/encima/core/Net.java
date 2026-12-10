package com.encima.core;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Red entre nodos: servidor cifrado, relevo con vecinos (pasamanos), descubrimiento por baliza UDP. */
public final class Net {
    public interface PeerListener {
        void onPeer(String id, String state);
    }

    static final int BEACON_PORT = 45454;

    private final Node node;
    private final Files files;
    private final Rules rules;
    public volatile int port;
    private ServerSocket ss;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "encima-net");
        t.setDaemon(true);
        return t;
    });
    public final List<PeerListener> peerListeners = new CopyOnWriteArrayList<>();
    private final Map<String, Set<String>> sent = new HashMap<>();
    private final Map<String, Boolean> state = new HashMap<>();
    private final Map<String, Long> tried = new HashMap<>();
    private volatile boolean stop = false;
    public volatile long intervalMs = 5000;
    public volatile boolean discover = true;     // baliza UDP automática (las pruebas la apagan para fijar la topología)
    private final Object kickLock = new Object();
    private boolean kicked = false;
    private volatile int burst = 0;
    private final Map<String, Long> lastReply = new HashMap<>();

    /** Despierta la sincronización ya (cuando aparece un vecino nuevo no hay que esperar). */
    public void kick() {
        synchronized (kickLock) {
            kicked = true;
            kickLock.notifyAll();
        }
    }

    /** Manda balizas rápidas durante unos segundos (al abrir "Unirse a grupo", al cambiar de red...). */
    public void burst() {
        burst = 12;
    }

    public Net(Node node, Files files, Rules rules) {
        this.node = node;
        this.files = files;
        this.rules = rules;
        files.bind(this, rules);
        rules.bind(this);
    }

    // ================= arranque =================
    public int start(int preferred) throws IOException {
        IOException last = null;
        for (int p = preferred; p < preferred + 10; p++) {
            try {
                ss = new ServerSocket(p);
                port = ss.getLocalPort();
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (ss == null) throw last != null ? last : new IOException("sin puerto libre");
        thread("encima-accept", this::acceptLoop);
        thread("encima-sync", this::syncLoop);
        if (discover) {
            thread("encima-beacon", this::beacon);
            thread("encima-listen", this::listen);
            thread("encima-scan", this::scanLoop);
        }
        return port;
    }

    public void stop() {
        stop = true;
        try { if (ss != null) ss.close(); } catch (IOException ignore) { /* nada */ }
    }

    private void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private void acceptLoop() {
        while (!stop) {
            try {
                final Socket s = ss.accept();
                pool.execute(() -> serve(s));
            } catch (IOException e) {
                if (stop) return;
            }
        }
    }

    // ================= servidor =================
    private void serve(Socket s) {
        try (Chan c = Chan.accept(s, node.id)) {
            c.setTimeout(30000);
            while (true) {
                byte[] p = c.recv();
                if (p == null || p[0] != Chan.T_JSON) return;
                Map<String, Object> req = Json.obj(new String(p, 1, p.length - 1, StandardCharsets.UTF_8));
                if (!handle(c, req)) return;
            }
        } catch (IOException | RuntimeException e) {
            /* conexión cerrada o rechazada */
        }
    }

    private boolean handle(Chan c, Map<String, Object> q) throws IOException {
        String op = Json.s(q, "op");
        switch (op) {
            case "hello": {
                long p = Json.n(q, "port", 0);
                if (p > 0 && p < 65536) addPeer(c.remoteHost(), (int) p, c.peerId);
                c.sendJson(Json.of("id", node.id.id, "name", node.profile(false).get("name"), "rev", node.rev(), "accept", node.accept, "v", Core.PROTO));
                return true;
            }
            case "ids":
                c.sendJson(Json.of("ids", node.ids(), "rev", node.rev()));
                return true;
            case "msgs": {
                List<Object> r = new ArrayList<>();
                List<Object> pk = Json.list(q, "pkts");
                for (int i = 0; i < pk.size() && i < 50; i++) r.add(node.receive(Json.map(pk.get(i))));
                c.sendJson(Json.of("r", r));
                return true;
            }
            case "getmsgs":
                c.sendJson(Json.of("pkts", node.getPackets(Json.list(q, "ids"))));
                return true;
            case "profile":
                c.sendJson(node.profile(true));
                return true;
            case "files":
                c.sendJson(Json.of("files", files.list(false)));
                return true;
            case "get":
                files.serveGet(c, q);
                return true;
            case "apps":
                c.sendJson(Json.of("apps", node.host.isAndroid() ? node.host.appsDetailed() : new ArrayList<Object>()));
                return true;
            case "icons": {
                Map<String, Object> out = new LinkedHashMap<>();
                List<Object> pk = Json.list(q, "packages");
                for (int i = 0; i < pk.size() && i < 20; i++) out.put(String.valueOf(pk.get(i)), node.host.icon(String.valueOf(pk.get(i))));
                c.sendJson(Json.of("icons", out));
                return true;
            }
            case "getapp":
                files.serveApp(c, q);
                return true;
            case "put":
                files.recvPut(c, q);
                return true;
            case "hook": {
                String name = Json.s(q, "name");
                if (Rules.NAME_RE.matcher(name).matches())
                    rules.fire("hook", Json.of("name", name, "payload", Json.s(q, "payload"), "from", c.peerId));
                c.sendJson(Json.of("ok", true));
                return true;
            }
            case "call.join":
                node.calls.join(Json.s(q, "room"), c.peerId, Json.s(q, "name"));
                c.sendJson(Json.of("ok", true));
                return true;
            case "call.leave":
                node.calls.leave(Json.s(q, "room"), c.peerId);
                c.sendJson(Json.of("ok", true));
                return true;
            case "call.signal":
                c.sendJson(Json.of("seq", node.calls.signal(Json.s(q, "room"), c.peerId, Json.s(q, "to"), q.get("data"))));
                return true;
            case "call.poll":
                c.sendJson(node.calls.poll(Json.s(q, "room"), c.peerId, Json.n(q, "since", 0)));
                return true;
            default:
                c.sendJson(Json.of("error", "operación desconocida"));
                return true;
        }
    }

    // ================= vecinos =================
    public void addPeer(String host, int p, String id) {
        addPeer(host, p, id, "");
    }

    /** @return true si es un vecino nuevo (o cambió de dirección). */
    public boolean addPeer(String host, int p, String id, String name) {
        if (id != null && id.equals(node.id.id)) return false;
        synchronized (node.st) {
            for (Map<String, Object> x : node.st.peers) {
                boolean sameId = id != null && !id.isEmpty() && id.equals(Json.s(x, "id"));
                boolean sameAddr = host.equals(Json.s(x, "host")) && p == Json.n(x, "port", 0);
                if (sameId || sameAddr) {
                    boolean moved = !host.equals(Json.s(x, "host")) || p != Json.n(x, "port", 0);
                    x.put("host", host);
                    x.put("port", (long) p);
                    if (id != null && !id.isEmpty()) x.put("id", id);
                    if (name != null && !name.isEmpty() && Json.s(x, "name").isEmpty()) x.put("name", name);
                    if (moved) x.put("fails", 0L);                 // cambió de IP: darle otra oportunidad ya
                    node.st.touch();
                    return moved;
                }
            }
            node.st.peers.add(Json.of("id", id == null ? "" : id, "host", host, "port", (long) p, "name", name == null ? "" : name, "last_ok", 0L, "fails", 0L, "rev", ""));
            node.st.touch();
            return true;
        }
    }

    public void delPeer(String key) {
        synchronized (node.st) {
            for (java.util.Iterator<Map<String, Object>> it = node.st.peers.iterator(); it.hasNext(); ) {
                Map<String, Object> x = it.next();
                if (key.equals(Json.s(x, "id")) || key.equals(Json.s(x, "host") + ":" + Json.n(x, "port", 0))) it.remove();
            }
            node.st.touch();
        }
    }

    /** "ip:puerto" o "ip" (puerto 8080). */
    public void addManual(String hostport) {
        String s = hostport.trim().replace("http://", "").replace("/", "");
        if (s.isEmpty()) throw new IllegalArgumentException("escribe la dirección del vecino");
        int i = s.lastIndexOf(':');
        String h = i > 0 ? s.substring(0, i) : s;
        int p = 8080;
        try {
            if (i > 0) p = Integer.parseInt(s.substring(i + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("puerto inválido");
        }
        addPeer(h, p, "");
    }

    public Map<String, Object> findPeer(String idOrAddr) {
        synchronized (node.st) {
            for (Map<String, Object> x : node.st.peers) {
                if (idOrAddr.equals(Json.s(x, "id")) || idOrAddr.equals(Json.s(x, "host") + ":" + Json.n(x, "port", 0))) return new LinkedHashMap<>(x);
            }
        }
        throw new IllegalArgumentException("vecino desconocido");
    }

    public List<Map<String, Object>> peersView() {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> contacts;
        synchronized (node.st) { contacts = new LinkedHashMap<String, Object>(node.st.contacts); }
        synchronized (node.st) {
            for (Map<String, Object> x : node.st.peers) {
                Map<String, Object> v = new LinkedHashMap<>(x);
                Map<String, Object> c = Json.map(contacts.get(Json.s(x, "id")));
                for (String k : new String[]{"emoji", "color", "status", "photo"}) v.put(k, Json.s(c, k));
                v.put("friend", Json.b(c, "friend", false));
                if (Json.s(c, "name").length() > 0) v.put("name", Json.s(c, "name"));
                v.put("online", Json.n(x, "last_ok", 0) > 0 && Json.n(x, "fails", 0) < 3);
                out.add(v);
            }
        }
        return out;
    }

    private void mark(Map<String, Object> peer, boolean ok) {
        synchronized (node.st) {
            for (Map<String, Object> x : node.st.peers) {
                if (Json.s(x, "host").equals(Json.s(peer, "host")) && Json.n(x, "port", 0) == Json.n(peer, "port", 0)) {
                    if (ok) {
                        x.put("last_ok", System.currentTimeMillis());
                        x.put("fails", 0L);
                    } else x.put("fails", Json.n(x, "fails", 0) + 1);
                    node.st.touch();
                }
            }
        }
    }

    // ================= cliente =================
    /** Abre un canal cifrado con un vecino (y le dice nuestro puerto). */
    public Chan open(Map<String, Object> peer) throws IOException {
        return open(peer, 4000);
    }

    public Chan open(Map<String, Object> peer, int timeoutMs) throws IOException {
        Chan c = Chan.connect(Json.s(peer, "host"), (int) Json.n(peer, "port", 8080), node.id, Json.s(peer, "id"), timeoutMs);
        try {
            Map<String, Object> h = c.rpc(Json.of("op", "hello", "port", port));
            if (c.peerId.equals(node.id.id)) throw new IOException("soy yo mismo");
            addPeer(Json.s(peer, "host"), (int) Json.n(peer, "port", 8080), c.peerId);
            peer.put("id", c.peerId);
            peer.put("name", Json.s(h, "name"));
            long pv = Json.n(h, "v", 1);
            peer.put("proto", pv);
            synchronized (node.st) {
                for (Map<String, Object> x : node.st.peers) if (c.peerId.equals(Json.s(x, "id"))) x.put("proto", pv);
            }
            return c;
        } catch (IOException | RuntimeException e) {
            c.close();
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
    }

    public Map<String, Object> rpcPeer(String idOrAddr, Map<String, Object> req) throws IOException {
        try (Chan c = open(findPeer(idOrAddr))) {
            return c.rpc(req);
        }
    }

    public int hookPeers(String target, String name, String payload) {
        List<Map<String, Object>> targets = new ArrayList<>();
        if ("all".equals(target) || target.isEmpty()) {
            for (Map<String, Object> p : peersView()) targets.add(p);
        } else targets.add(findPeer(target));
        int ok = 0;
        for (Map<String, Object> p : targets) {
            try (Chan c = open(new LinkedHashMap<>(p))) {
                c.rpc(Json.of("op", "hook", "name", name, "payload", payload));
                ok++;
            } catch (IOException | RuntimeException e) {
                /* ese vecino no está */
            }
        }
        return ok;
    }

    public List<Object> peerFiles(String idOrAddr) throws IOException {
        Map<String, Object> r = rpcPeer(idOrAddr, Json.of("op", "files"));
        return Json.list(r, "files");
    }

    // ================= relevo =================
    private Map<String, Object> syncPeer(Map<String, Object> peer) throws IOException {
        try (Chan c = open(peer)) {
            String pid = c.peerId;
            if (Json.n(peer, "proto", 1) != Core.PROTO) return Json.of("old", true);     // versión distinta: no mezclamos mensajes
            Map<String, Object> info = c.rpc(Json.of("op", "ids"));
            String rev = Json.s(info, "rev");
            if (!rev.isEmpty() && !rev.equals(Json.s(peer, "rev"))) {                 // perfil nuevo o cambiado
                node.saveContactProfile(pid, c.peerPub, c.rpc(Json.of("op", "profile")));
                synchronized (node.st) {
                    for (Map<String, Object> x : node.st.peers) if (pid.equals(Json.s(x, "id"))) x.put("rev", rev);
                }
            }
            Set<String> theirs = new HashSet<>();
            for (Object o : Json.list(info, "ids")) theirs.add(String.valueOf(o));
            Set<String> sn;
            synchronized (sent) {
                sn = sent.get(pid);
                if (sn == null) sent.put(pid, sn = new HashSet<>());
                if (sn.size() > 5000) sn.clear();
            }
            List<Map<String, Object>> push = new ArrayList<>();
            for (Map<String, Object> p : node.outgoing()) if (!theirs.contains(Json.s(p, "id")) && !sn.contains(Json.s(p, "id"))) push.add(p);
            int pushed = 0, pulled = 0;
            for (int i = 0; i < push.size(); i += 50) {
                List<Map<String, Object>> chunk = push.subList(i, Math.min(push.size(), i + 50));
                Map<String, Object> res = c.rpc(Json.of("op", "msgs", "pkts", chunk));
                for (Map<String, Object> p : chunk) sn.add(Json.s(p, "id"));
                for (Object r : Json.list(res, "r")) if ("new".equals(r)) pushed++;
            }
            List<Object> missing = new ArrayList<>();
            for (String id : theirs) if (!node.has(id)) missing.add(id);
            for (int i = 0; i < missing.size(); i += 50) {
                Map<String, Object> res = c.rpc(Json.of("op", "getmsgs", "ids", missing.subList(i, Math.min(missing.size(), i + 50))));
                for (Object p : Json.list(res, "pkts")) if ("new".equals(node.receive(Json.map(p)))) pulled++;
            }
            return Json.of("pushed", pushed, "pulled", pulled);
        }
    }

    /** Sincroniza con todos los vecinos; devuelve cuántos respondieron. */
    public int syncOnce(boolean force) {
        int okCount = 0;
        List<Map<String, Object>> ps;
        synchronized (node.st) {
            ps = new ArrayList<>();
            for (Map<String, Object> x : node.st.peers) ps.add(new LinkedHashMap<>(x));
        }
        for (Map<String, Object> p : ps) {
            String key = Json.s(p, "host") + ":" + Json.n(p, "port", 0);
            long now = System.currentTimeMillis(), fails = Json.n(p, "fails", 0);
            Long last = tried.get(key);
            if (!force && fails >= 3 && last != null && now - last < Math.min(60000, 5000 * fails)) continue;   // backoff
            tried.put(key, now);
            try {
                syncPeer(p);
                mark(p, true);
                okCount++;
                String pid = Json.s(p, "id").isEmpty() ? Json.s(p, "name") : Json.s(p, "id");
                if (!Boolean.TRUE.equals(state.get(key))) {
                    state.put(key, true);
                    fireState(Json.s(p, "id"), "up");
                }
            } catch (IOException | RuntimeException e) {
                mark(p, false);
                if (fails + 1 >= 3 && !Boolean.FALSE.equals(state.get(key))) {
                    state.put(key, false);
                    fireState(Json.s(p, "id").isEmpty() ? key : Json.s(p, "id"), "down");
                }
            }
        }
        return okCount;
    }

    private void fireState(String id, String st) {
        for (PeerListener l : peerListeners) {
            try { l.onPeer(id, st); } catch (RuntimeException ignore) { /* nada */ }
        }
    }

    private void syncLoop() {
        long n = 0, lastAnnounce = 0;
        while (!stop) {
            try {
                synchronized (kickLock) {
                    if (!kicked) kickLock.wait(intervalMs);
                    kicked = false;
                }
                boolean any;
                synchronized (node.st) { any = !node.st.peers.isEmpty(); }
                if (any) syncOnce(false);
                rules.tick();
                if (++n % 60 == 0) node.purge();
                long now = System.currentTimeMillis();
                if (now - lastAnnounce > 6L * 3600 * 1000) {
                    node.announce();
                    lastAnnounce = now;
                }
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                /* el bucle nunca muere */
            }
        }
    }

    // ================= descubrimiento automático =================
    private static String cleanName(String n) {
        String x = n == null ? "" : n.replace("|", " ").trim();
        return x.length() > 24 ? x.substring(0, 24) : x;
    }

    private byte[] beaconBytes() {
        return ("ENC1|" + node.id.id + "|" + port + "|" + cleanName(String.valueOf(node.profile(false).get("name")))).getBytes(StandardCharsets.UTF_8);
    }

    private void sendBeacon() {
        byte[] m = beaconBytes();
        try (DatagramSocket s = new DatagramSocket()) {            // socket nuevo cada vez: sigue a la red activa
            s.setBroadcast(true);
            for (InetAddress a : broadcastAddrs()) {
                try { s.send(new DatagramPacket(m, m.length, a, BEACON_PORT)); } catch (IOException ignore) { /* sin ruta */ }
            }
        } catch (IOException e) {
            /* sin red por ahora */
        }
    }

    private void beacon() {
        long start = System.currentTimeMillis();
        while (!stop) {
            try {
                sendBeacon();
                long age = System.currentTimeMillis() - start;
                Thread.sleep(burst-- > 0 ? 1000 : age < 60000 ? 2000 : 8000);     // al principio, rápido; luego tranquilo
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                /* nunca muere */
            }
        }
    }

    static List<InetAddress> broadcastAddrs() {
        List<InetAddress> out = new ArrayList<>();
        try {
            out.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) if (ia.getBroadcast() != null) out.add(ia.getBroadcast());
            }
        } catch (IOException e) {
            /* nada */
        }
        return out;
    }

    private void listen() {
        try (DatagramSocket s = new DatagramSocket(null)) {
            s.setReuseAddress(true);
            s.bind(new java.net.InetSocketAddress(BEACON_PORT));
            s.setSoTimeout(2000);
            byte[] buf = new byte[160];
            while (!stop) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    String[] a = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8).split("\\|", 4);
                    if (a.length < 3 || !a[0].equals("ENC1") || a[1].equals(node.id.id) || !Node.ID_RE.matcher(a[1]).matches()) continue;
                    String ip = p.getAddress().getHostAddress();
                    boolean fresh = addPeer(ip, Integer.parseInt(a[2]), a[1], a.length > 3 ? cleanName(a[3]) : "");
                    if (fresh) kick();
                    long now = System.currentTimeMillis();
                    Long last = lastReply.get(ip);
                    if (fresh || last == null || now - last > 6000) {            // contesto directo: así nos vemos aunque el broadcast solo vaya en un sentido
                        lastReply.put(ip, now);
                        byte[] m = beaconBytes();
                        try (DatagramSocket r = new DatagramSocket()) {
                            r.send(new DatagramPacket(m, m.length, p.getAddress(), BEACON_PORT));
                        } catch (IOException ignore) { /* nada */ }
                    }
                } catch (java.net.SocketTimeoutException e) {
                    /* seguir */
                } catch (NumberFormatException e) {
                    /* baliza mal formada */
                }
            }
        } catch (IOException e) {
            /* puerto de balizas ocupado: queda el barrido de red */
        }
    }

    // ---- barrido de la red local (si el broadcast no pasa, igual nos encontramos) ----
    private int onlineCount() {
        int n = 0;
        for (Map<String, Object> p : peersView()) if (Json.b(p, "online", false)) n++;
        return n;
    }

    private void scanLoop() {
        while (!stop) {
            try {
                Thread.sleep(15000);
                if (node.host.uiVisible() && onlineCount() == 0) scanLocal();
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                /* nunca muere */
            }
        }
    }

    private static boolean mobileIface(String n) {
        String x = n.toLowerCase();
        return x.startsWith("rmnet") || x.startsWith("ccmni") || x.startsWith("pdp") || x.startsWith("ppp") || x.startsWith("tun")
                || x.startsWith("dummy") || x.startsWith("v4-rmnet") || x.startsWith("clat") || x.startsWith("lo");
    }

    /** Todas las direcciones del /24 de cada red privada (Wi-Fi / zona Wi-Fi / Wi-Fi Direct). Nunca datos móviles. */
    static List<String> localHosts() {
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback() || mobileIface(ni.getName())) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (!(a instanceof java.net.Inet4Address) || !a.isSiteLocalAddress()) continue;
                    byte[] b = a.getAddress();
                    for (int i = 1; i < 255; i++) {
                        if (i == (b[3] & 0xff)) continue;
                        String h = (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + "." + i;
                        if (!out.contains(h)) out.add(h);
                    }
                }
            }
        } catch (IOException e) {
            /* nada */
        }
        return out;
    }

    public int scanLocal() {
        return scanHosts(localHosts(), new int[]{8080, 8081, 8082, 8083});
    }

    /** Prueba a conectar (con el apretón de manos cifrado) a cada dirección. Devuelve cuántos vecinos nuevos encontró. */
    public int scanHosts(List<String> hosts, final int[] ports) {
        if (hosts.isEmpty()) return 0;
        ExecutorService ex = Executors.newFixedThreadPool(32, r -> {
            Thread t = new Thread(r, "encima-probe");
            t.setDaemon(true);
            return t;
        });
        List<Future<Boolean>> fs = new ArrayList<>();
        for (final String h : hosts) {
            fs.add(ex.submit(() -> probeHost(h, ports)));
        }
        int found = 0;
        for (Future<Boolean> f : fs) {
            try {
                if (f.get(20, TimeUnit.SECONDS)) found++;
            } catch (Exception e) {
                /* ese no respondió */
            }
        }
        ex.shutdownNow();
        if (found > 0) kick();
        return found;
    }

    private boolean probeHost(String host, int[] ports) {
        for (int port : ports) {
            try (Chan c = open(new LinkedHashMap<String, Object>(Json.of("host", host, "port", (long) port, "id", "")), 350)) {
                return true;
            } catch (java.net.SocketTimeoutException e) {
                return false;                       // ahí no hay nadie
            } catch (java.net.ConnectException e) {
                /* ese puerto está cerrado pero la máquina existe: probar el siguiente */
            } catch (IOException | RuntimeException e) {
                /* respondió pero no es Encima (o soy yo) */
            }
        }
        return false;
    }

    public static List<String> localIps() {
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (a instanceof java.net.Inet4Address && !a.isLinkLocalAddress()) out.add(a.getHostAddress());
                }
            }
        } catch (IOException e) {
            /* nada */
        }
        Collections.sort(out);
        return out;
    }
}

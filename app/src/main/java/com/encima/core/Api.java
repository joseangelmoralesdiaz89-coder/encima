package com.encima.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Lo que la pantalla puede pedirle al nodo. Entra un camino y un JSON, sale un JSON. */
public final class Api {
    private final Core c;

    Api(Core c) {
        this.c = c;
    }

    public String handle(String path, String body) {
        try {
            Map<String, Object> d = body == null || body.isEmpty() ? new LinkedHashMap<String, Object>() : Json.obj(body);
            return Json.str(route(path, d));
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            return Json.str(Json.of("error", String.valueOf(e.getMessage())));
        } catch (RuntimeException e) {
            return Json.str(Json.of("error", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    private Object route(String p, Map<String, Object> d) throws IOException {
        Node n = c.node;
        switch (p) {
            case "/api/status": {
                Map<String, Object> dev = Json.of("abis", n.host.abis(), "sdk", n.host.sdk());
                return Json.of("node", n.id.id, "profile", n.profile(true), "peers", c.net.peersView(), "stats", n.stats(),
                        "calls", n.calls.state(), "device", dev, "accept", n.accept, "android", n.host.isAndroid(),
                        "ips", Net.localIps(), "port", c.net.port, "version", Core.VERSION, "unread", n.unreadTotal());
            }
            case "/api/profile/save":
                n.setProfile(d);
                return n.profile(true);
            case "/api/inbox":
                return Json.of("node", n.id.id, "msgs", n.inbox(), "profiles", n.contactsMap());
            case "/api/chats":
                return Json.of("chats", n.chats(), "contacts", n.contactsMap());
            case "/api/chat":
                return n.chat(Json.s(d, "key"));
            case "/api/chat/read":
                n.markRead(Json.s(d, "key"));
                return Json.of("ok", true);
            case "/api/group/create":
                return Json.of("key", n.createGroup(Json.s(d, "name"), Json.list(d, "members")));
            case "/api/group/leave":
                n.leaveGroup(Json.s(d, "gid"));
                return Json.of("ok", true);
            case "/api/history": {
                List<Object> h = new ArrayList<>();
                synchronized (n.st) { h.addAll(n.st.hist); }
                java.util.Collections.reverse(h);
                return Json.of("history", h);
            }
            case "/api/storage":
                return c.files.storage();
            case "/api/peerapps": {
                Map<String, Object> r = c.net.rpcPeer(Json.s(d, "peer"), Json.of("op", "apps"));
                if (r.containsKey("error")) throw new IllegalArgumentException("ese teléfono tiene una versión vieja de Encima: actualízala para ver sus apps");
                List<Object> out = new ArrayList<>();
                for (Object o : Json.list(r, "apps")) {
                    Map<String, Object> a = new LinkedHashMap<>(Json.map(o));
                    a.putAll(Apk.judgeMeta(a, n.host));
                    out.add(a);
                }
                return Json.of("apps", out);
            }
            case "/api/peericons": {
                Map<String, Object> r = c.net.rpcPeer(Json.s(d, "peer"), Json.of("op", "icons", "packages", Json.list(d, "packages")));
                return Json.of("icons", r.get("icons"));
            }
            case "/api/appicons": {
                Map<String, Object> out = new LinkedHashMap<>();
                List<Object> pk = Json.list(d, "packages");
                for (int i = 0; i < pk.size() && i < 20; i++) out.put(String.valueOf(pk.get(i)), n.host.icon(String.valueOf(pk.get(i))));
                return Json.of("icons", out);
            }
            case "/api/fetchapp":
                return Json.of("id", c.files.spawnApp(c.net.findPeer(Json.s(d, "peer")), Json.s(d, "package")));
            case "/api/send": {
                String to = Json.s(d, "to", "*");
                // a una persona o grupo el mensaje espera hasta 7 días (se entrega cuando se encuentren); al general, 1 día
                return Json.of("id", n.send(to, Json.s(d, "text"), Json.n(d, "ttl", "*".equals(to) ? 86400 : 7 * 86400), (int) Json.n(d, "max_hops", 8)));
            }
            case "/api/friend":
                n.setFriend(Json.s(d, "id"), Json.b(d, "on", true));
                return Json.of("ok", true);
            case "/api/discover":
                c.net.burst();
                c.net.kick();
                return Json.of("ok", true);
            case "/api/scan": {
                final Net net = c.net;
                Thread t = new Thread(() -> net.scanLocal(), "encima-scan-now");
                t.setDaemon(true);
                t.start();
                return Json.of("started", true);
            }
            case "/api/accept":
                n.accept = Json.b(d, "on", true);
                return Json.of("accept", n.accept);
            case "/api/peers":
                c.net.addManual(Json.s(d, "url"));
                return Json.of("ok", true);
            case "/api/peers/del":
                c.net.delPeer(Json.s(d, "key"));
                return Json.of("ok", true);
            case "/api/sync": {
                Thread t = new Thread(() -> c.net.syncOnce(true), "encima-sync-now");
                t.setDaemon(true);
                t.start();
                return Json.of("started", true);
            }
            case "/api/files":
                return Json.of("files", c.files.list(true));
            case "/api/inspect":
                return c.files.inspect(Json.s(d, "name"));
            case "/api/delete_file": {
                File f = c.files.fileOf(Json.s(d, "name"));
                return Json.of("ok", f.delete());
            }
            case "/api/peerfiles":
                return Json.of("files", c.net.peerFiles(Json.s(d, "peer")));
            case "/api/fetch":
                return Json.of("id", c.files.spawn(true, c.net.findPeer(Json.s(d, "peer")), Json.s(d, "name")));
            case "/api/send_file":
                return Json.of("id", c.files.spawn(false, c.net.findPeer(Json.s(d, "peer")), Json.s(d, "name")));
            case "/api/transfers":
                return Json.of("transfers", c.files.trList());
            case "/api/apps":
                return Json.of("available", n.host.isAndroid(), "apps", n.host.isAndroid() ? n.host.apps() : new ArrayList<Object>());
            case "/api/apps/export":
                return Json.of("file", exportApp(Json.s(d, "package")));
            case "/api/rules":
                return Json.of("rules", c.rules.list(), "log", c.rules.log());
            case "/api/rules/save":
                c.rules.save(d);
                return Json.of("ok", true);
            case "/api/rules/del":
                c.rules.delete(Json.n(d, "id", 0));
                return Json.of("ok", true);
            case "/api/rules/toggle":
                c.rules.toggle(Json.n(d, "id", 0), Json.b(d, "enabled", true));
                return Json.of("ok", true);
            case "/api/rules/test": {
                Map<String, Object> r = c.rules.get(Json.n(d, "id", 0));
                if (r == null) throw new IllegalArgumentException("no existe esa jugada");
                Map<String, Object> demo = Json.of("from", "demo", "fname", "Demo", "text", "prueba", "file", "demo.apk", "verdict", "Compatible",
                        "package", "com.demo", "peer", "demo", "state", "up", "payload", "hola", "name", "demo", "time", "00:00");
                return c.rules.run(r, demo);
            }
            case "/api/backup": {
                File f = new File(c.files.shared, "encima-respaldo.json");
                try (FileOutputStream o = new FileOutputStream(f)) {
                    o.write(n.exportBackup().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                return Json.of("file", f.getName());
            }
            case "/api/restore":
                return Json.of("added", n.importBackup(Json.obj(new String(Store.readAll(c.files.fileOf(Json.s(d, "name"))), java.nio.charset.StandardCharsets.UTF_8))));
            case "/api/export":
                return Json.of("data", n.exportBackup());
            case "/api/import":
                return Json.of("added", n.importBackup(Json.obj(Json.s(d, "data"))));
            case "/api/call/join":
            case "/api/call/leave":
            case "/api/call/signal":
            case "/api/call/poll":
                return call(p.substring(10), d);
            default:
                throw new IllegalArgumentException("ruta desconocida: " + p);
        }
    }

    /** Llamadas: la sala vive en un nodo anfitrión (este teléfono o un vecino) y se habla con él por el canal cifrado. */
    private Object call(String op, Map<String, Object> d) throws IOException {
        String host = Json.s(d, "host"), room = Json.s(d, "room", "sala");
        Calls cs = c.node.calls;
        String me = c.node.id.id;
        if (host.isEmpty()) {
            switch (op) {
                case "join": cs.join(room, me, Json.s(d, "name")); return Json.of("ok", true);
                case "leave": cs.leave(room, me); return Json.of("ok", true);
                case "signal": return Json.of("seq", cs.signal(room, me, Json.s(d, "to"), d.get("data")));
                default: return cs.poll(room, me, Json.n(d, "since", 0));
            }
        }
        Map<String, Object> req = new LinkedHashMap<>(d);
        req.remove("host");
        req.put("op", "call." + op);
        return c.net.rpcPeer(host, req);
    }

    private String exportApp(String pkg) throws IOException {
        return c.files.exportApp(pkg, c.files.shared).getName();
    }

    private static void copy(InputStream in, java.io.OutputStream out) throws IOException {
        try (InputStream i = in) {
            byte[] b = new byte[65536];
            int n;
            while ((n = i.read(b)) > 0) out.write(b, 0, n);
        }
    }
}

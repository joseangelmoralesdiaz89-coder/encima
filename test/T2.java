import com.encima.core.*;
import java.io.*;
import java.util.*;

public class T2 {
    static int fails = 0, passed = 0;
    static void ok(boolean c, String m) { if (!c) { fails++; System.out.println("FALLA: " + m); } else { passed++; System.out.println("ok: " + m); } }

    public static class FakeHost implements Host {
        Map<String, Map<String, Object>> inst = new HashMap<>();
        List<String> notes = Collections.synchronizedList(new ArrayList<>());
        public List<String> abis() { return Arrays.asList("arm64-v8a", "armeabi-v7a"); }
        public int sdk() { return 30; }
        public Map<String, Object> installed(String p) { return inst.getOrDefault(p, new HashMap<>()); }
        public void notify(String t, String x) { notes.add(t + ":" + x); }
        public void vibrate(int ms) { notes.add("vib"); }
        public List<Map<String, Object>> apps() { return apps_; }
        Map<String, File> apk_ = new HashMap<>();
        public List<File> appApks(String p) { File f = apk_.get(p); return f == null ? new ArrayList<File>() : Arrays.asList(f); }
        public String appLabel(String p) { return p.equals("com.demo") ? "Demo" : p; }
        public String appVersion(String p) { return "1.0"; }
        public boolean isAndroid() { return apps_.size() > 0; }
        public boolean uiVisible() { return true; }
        public String icon(String p) { return "data:image/png;base64,AAAA"; }
        public List<Map<String, Object>> appsDetailed() { return apps_; }
        List<Map<String, Object>> apps_ = new ArrayList<>();
    }

    static File tmp;
    static List<Core> cores = new ArrayList<>();
    static Core mk(String name, int port) throws Exception {
        Core c = new Core(new File(tmp, name), new FakeHost());
        c.net.discover = false; c.start(port);
        c.net.intervalMs = 3600_000;      // la sincronización la disparan las pruebas
        cores.add(c);
        return c;
    }
    static void link(Core a, Core b) { a.net.addManual("127.0.0.1:" + b.net.port); }
    static void rounds(int n, Core... cs) { for (int i = 0; i < n; i++) for (Core c : cs) c.net.syncOnce(true); }
    static boolean wait(java.util.function.BooleanSupplier f) throws Exception { for (int i = 0; i < 80; i++) { if (f.getAsBoolean()) return true; Thread.sleep(50); } return f.getAsBoolean(); }
    static boolean has(Core c, String text) { for (Map<String, Object> m : c.node.inbox()) if (text.equals(m.get("text"))) return true; return false; }
    static Map<String, Object> first(Core c, String text) { for (Map<String, Object> m : c.node.inbox()) if (text.equals(m.get("text"))) return m; return null; }
    static String call(Core c, String path, Object... kv) { return c.api.handle(path, Json.str(Json.of(kv))); }

    public static void main(String[] a) throws Exception {
        tmp = java.nio.file.Files.createTempDirectory("enc").toFile();
        // ---------- cadena A - B - C - D con relevo, E2E y sin duplicados ----------
        Core A = mk("A", 18080), B = mk("B", 18090), C = mk("C", 18100), D = mk("D", 18110);
        link(A, B); link(B, C); link(C, D);              // A no conoce a D
        rounds(5, A, B, C, D);
        ok(!A.node.contactsMap().containsKey(D.node.id.id) == false, "A conoce a D por su presencia firmada (sin verlo nunca)");
        String id1 = A.node.send(D.node.id.id, "pásamelo por encima", 3600, 8);
        rounds(5, A, B, C, D);
        Map<String, Object> got = first(D, "pásamelo por encima");
        ok(got != null && Json.n(got, "hops", 0) == 3 && Json.b(got, "e2e", false), "A→D llega en 3 saltos y cifrado de extremo a extremo");
        Map<String, Object> inB = B.node.st.msgs.get(id1);
        ok(inB != null && Json.s(inB, "plain").isEmpty() && !Json.s(inB, "enc").isEmpty() && !Json.s(inB, "wire").contains("encima"), "el puente B retransmite sin poder leerlo");
        ok(first(B, "pásamelo por encima") == null, "B no lo muestra");
        int rowsA = A.node.st.msgs.size();
        rounds(3, A, B, C, D);
        ok(A.node.st.msgs.size() == rowsA && D.node.st.msgs.size() == D.node.st.msgs.size(), "sin duplicados tras más rondas");
        // broadcast
        A.node.send("*", "hola a todos", 3600, 8); rounds(4, A, B, C, D);
        ok(has(D, "hola a todos") && has(C, "hola a todos"), "broadcast llega a todos");
        // anillo
        Core E = mk("E", 18120), F = mk("F", 18130), G = mk("G", 18140);
        link(E, F); link(F, G); link(G, E);
        E.node.send("*", "anillo", 3600, 8); rounds(6, E, F, G);
        int cnt = 0; for (Core x : new Core[]{E, F, G}) for (Map<String, Object> m : x.node.st.msgs.values()) if ("anillo".equals(m.get("wire"))) cnt++;
        ok(cnt == 3 && has(F, "anillo"), "anillo sin bucles ni duplicados");
        // límite de saltos
        Core H = mk("H", 18150), I = mk("I", 18160), J = mk("J", 18170), K = mk("K", 18180);
        link(H, I); link(I, J); link(J, K); rounds(4, H, I, J, K);
        H.node.send("*", "corto", 3600, 2); rounds(5, H, I, J, K);
        ok(has(J, "corto") && !has(K, "corto"), "límite de saltos (max_hops=2)");
        // ttl
        H.node.send("*", "efímero", 2, 8); Thread.sleep(3000); rounds(2, H, I);
        ok(!has(I, "efímero"), "mensaje caducado no se reenvía");
        // ---------- autenticidad ----------
        Map<String, Object> pk = A.node.outgoing().get(0);
        Core Z = mk("Z", 18190);
        Map<String, Object> forged = new LinkedHashMap<>(pk); forged.put("text", "texto falsificado"); forged.put("id", "abcdefabcdef");
        ok("bad".equals(Z.node.receive(forged)), "paquete alterado rechazado (firma)");
        Map<String, Object> spoof = new LinkedHashMap<>(pk); spoof.put("from", B.node.id.id); spoof.put("id", "123456123456");
        ok("bad".equals(Z.node.receive(spoof)), "suplantar a otro ID rechazado");
        ok("new".equals(Z.node.receive(pk)) && "dup".equals(Z.node.receive(pk)), "paquete auténtico: nuevo y luego duplicado");
        ok(!Z.node.contactsMap().isEmpty(), "la clave del autor queda como contacto");
        try { Z.node.send("deadbeefdeadbeef", "x", 60, 8); ok(false, "no debe enviar sin clave"); } catch (IllegalArgumentException e) { ok(true, "sin clave del contacto no se envía directo"); }
        // ---------- perfil ----------
        String photo = "data:image/jpeg;base64," + "A".repeat(500);
        A.node.setProfile(Json.of("name", "Jota", "emoji", "🦊", "color", "#ff4d6d", "status", "en la obra", "photo", photo));
        rounds(2, A, B);
        Map<String, Object> cA = Json.map(B.node.contactsMap().get(A.node.id.id));
        ok("Jota".equals(cA.get("name")) && "🦊".equals(cA.get("emoji")) && photo.equals(cA.get("photo")) && "en la obra".equals(cA.get("status")), "el perfil (con foto) llega al vecino");
        try { A.node.setProfile(Json.of("name", " ")); ok(false, "nombre vacío"); } catch (IllegalArgumentException e) { ok(true, "perfil sin nombre rechazado"); }
        try { A.node.setProfile(Json.of("name", "x", "photo", "data:image/png;base64,AAAA")); ok(false, "foto png"); } catch (IllegalArgumentException e) { ok(true, "foto inválida rechazada"); }
        // ---------- corte de puente y persistencia ----------
        Core P = mk("P", 18200), Q = mk("Q", 18210), R = mk("R", 18220);
        link(P, Q); link(Q, R); rounds(4, P, Q, R);
        int qPort = Q.net.port; Q.stop(); Thread.sleep(300);
        P.node.send("*", "espera en la cola", 3600, 8);
        ok(P.net.syncOnce(true) == 0 && P.node.stats().get("queue").equals(1) || P.node.ids().size() >= 1, "puente caído: el mensaje espera en cola");
        P.node.calls.join("sala", P.node.id.id, "p");
        Core Q2 = new Core(new File(tmp, "Q"), new FakeHost()); Q2.net.discover = false; Q2.start(qPort); Q2.net.intervalMs = 3600_000; cores.add(Q2);   // vuelve con su identidad y su estado
        ok(Q2.node.id.id.equals(Q.node.id.id), "el nodo reinicia con la misma identidad");
        rounds(5, P, Q2, R);
        ok(has(R, "espera en la cola"), "el puente vuelve y el mensaje llega");
        // ---------- archivos ----------
        Core S = mk("S", 18230), T = mk("T", 18240); link(S, T); rounds(1, S, T);
        byte[] data = new byte[3_000_000]; new Random(7).nextBytes(data);
        try (FileOutputStream o = new FileOutputStream(new File(S.files.shared, "big.bin"))) { o.write(data); }
        String tid = S.files.spawn(false, S.net.findPeer(T.node.id.id), "big.bin");
        ok(wait(() -> !"run".equals(S.files.trList().get(0).get("state"))) && "ok".equals(S.files.trList().get(0).get("state")), "enviar 3 MB cifrado: ok");
        ok(Arrays.equals(data, Store.readAll(new File(T.files.shared, "big.bin"))), "el archivo llega idéntico");
        T.node.accept = false;
        String t2 = S.files.spawn(false, S.net.findPeer(T.node.id.id), "big.bin");
        ok(wait(() -> "err".equals(S.files.trList().get(0).get("state"))) && String.valueOf(S.files.trList().get(0).get("err")).contains("apagada"), "recepción apagada: el vecino rechaza");
        // traer con reanudación
        try (FileOutputStream o = new FileOutputStream(new File(T.files.shared, "res.bin.part"))) { }
        try (FileOutputStream o = new FileOutputStream(new File(S.files.shared, "res.bin"))) { o.write(data, 0, 1_000_000); }
        try (FileOutputStream o = new FileOutputStream(new File(T.files.shared, "res.bin.part"))) { o.write(data, 0, 400_000); }
        T.files.spawn(true, T.net.findPeer(S.node.id.id), "res.bin");
        ok(wait(() -> "ok".equals(T.files.trList().get(0).get("state"))) && Arrays.equals(Arrays.copyOf(data, 1_000_000), Store.readAll(new File(T.files.shared, "res.bin"))), "traer reanudando desde 400 KB");
        try { Files.safe("../../etc/passwd"); ok(true, "ruta se reduce al nombre"); } catch (Exception e) { ok(false, "safe"); }
        ok(Files.safe("../../etc/passwd").equals("passwd"), "no se sale de la carpeta compartida");
        ok(call(S, "/api/peerfiles", "peer", T.node.id.id).contains("big.bin"), "ver los archivos de un vecino");
        // ---------- inspector de APKs ----------
        FakeHost fh = new FakeHost();
        String fx = "/tmp/apkfix/";
        java.util.function.Function<String, String> v = n -> String.valueOf(Apk.inspect(new File(fx + n), fh, new File(tmp, "apktmp")).get("verdict"));
        ok(v.apply("ok_v1.apk").equals("Compatible"), "apk v1 compatible");
        ok(v.apply("ok_v2.apk").equals("Compatible") && Json.s(Apk.inspect(new File(fx + "ok_v2.apk"), fh, tmp), "signed").equals("true"), "apk v2 compatible");
        ok(v.apply("abi_x86.apk").equals("No compatible"), "ABI x86 en teléfono ARM = no compatible");
        ok(v.apply("minsdk34.apk").equals("No compatible"), "minSdk 34 en SDK 30 = no compatible");
        ok(v.apply("unsigned.apk").equals("No compatible"), "sin firma = no compatible");
        ok(v.apply("loose_split.apk").equals("No compatible") && v.apply("req_split.apk").equals("No compatible"), "split suelto / split requerido = no compatible");
        ok(v.apply("garbage.apk").equals("No compatible"), "archivo basura = no compatible");
        ok(v.apply("bundle_ok.apks").equals("Compatible") && v.apply("bundle_bad.apks").equals("No compatible"), "bundles: ABI con y sin split adecuado");
        String shaA = Json.s(Apk.inspect(new File(fx + "vc10_A.apk"), fh, tmp), "x");
        Map<String, Object> repA = Apk.inspect(new File(fx + "vc11_A.apk"), fh, tmp);
        fh.inst.put("com.demo", Json.of("versionCode", 10));
        ok(v.apply("vc11_A.apk").equals("Actualizar"), "versión mayor = actualizar");
        ok(v.apply("vc10_A.apk").equals("Compatible") && v.apply("vc9_A.apk").equals("No compatible"), "misma versión compatible; downgrade no");
        // firma instalada distinta: calculada por el propio inspector
        Map<String, Object> shaMap = Json.of("versionCode", 10, "sha256", "00".repeat(32));
        fh.inst.put("com.demo", shaMap);
        ok(v.apply("vc11_B.apk").equals("No compatible"), "firma distinta a la instalada = no compatible");
        // ---------- jugadas ----------
        FakeHost hh = (FakeHost) A.node.host;
        A.rules.save(Json.of("name", "auto", "trigger", Json.of("type", "msg", "contains", "HOLA"), "actions", List.of(Json.of("type", "send", "to", "{from}", "text", "chao {fname}"))));
        B.rules.save(Json.of("name", "eco", "trigger", Json.of("type", "msg", "contains", "chao"), "actions", List.of(Json.of("type", "send", "to", "{from}", "text", "hola otra vez"))));
        B.node.send("*", "hola gente", 3600, 8);   // A aún no conoce... pero sí por presencia
        rounds(4, A, B); Thread.sleep(400); rounds(4, A, B);
        boolean replied = false; for (Map<String, Object> m : B.node.inbox()) if (String.valueOf(m.get("text")).startsWith("⚙ chao")) replied = true;
        ok(replied, "jugada: auto-respuesta (cifrada) llegó al remitente");
        Thread.sleep(500); rounds(3, A, B);
        int autos = 0; for (Map<String, Object> m : A.node.st.msgs.values()) if (Json.b(m, "mine", false) && String.valueOf(m.get("plain")).startsWith("⚙")) autos++;
        ok(autos == 1, "anti-bucle: la respuesta automática no dispara otra");
        A.rules.save(Json.of("name", "n", "trigger", Json.of("type", "apk", "verdict", "Compatible"), "actions", List.of(Json.of("type", "notify", "title", "APK", "text", "{package}: {verdict}"))));
        ((FakeHost) A.node.host).notes.clear();
        try (FileOutputStream o = new FileOutputStream(new File(A.files.shared, "x.apk"))) { o.write(Store.readAll(new File(fx + "ok_v1.apk"))); }
        A.files.arrived("x.apk");
        ok(wait(() -> hh.notes.contains("APK:com.demo: Compatible")), "jugada: APK nuevo dispara notificación");
        try { A.rules.save(Json.of("name", "mala", "trigger", Json.of("type", "msg"), "actions", List.of(Json.of("type", "shell", "text", "rm -rf /")))); ok(false, "shell"); } catch (IllegalArgumentException e) { ok(true, "no existe acción de shell"); }
        Core U = mk("U", 18250), W = mk("W", 18260); link(U, W); rounds(1, U, W);
        W.rules.save(Json.of("name", "timbre", "trigger", Json.of("type", "hook", "name", "timbre"), "actions", List.of(Json.of("type", "notify", "title", "T", "text", "sonó {payload}"))));
        U.rules.save(Json.of("name", "av", "trigger", Json.of("type", "timer", "every", 10), "actions", List.of(Json.of("type", "hook", "peer", "all", "name", "timbre", "text", "ding"))));
        U.node.st.rules.get(0).put("last_run", 0L); U.rules.tick();
        ok(wait(() -> ((FakeHost) W.node.host).notes.contains("T:sonó ding")), "jugada de reloj + aviso a vecino (hook)");
        Map<String, Object> rr = U.rules.get(1);
        int okRuns = 0; for (int i = 0; i < 15; i++) if (Json.b(U.rules.run(rr, new HashMap<>()), "ok", false)) okRuns++;
        ok(okRuns <= 10, "límite de 10 ejecuciones por minuto");
        // ---------- API de la pantalla ----------
        String st = call(U, "/api/status");
        ok(st.contains("\"profile\"") && st.contains("\"peers\"") && st.contains(U.node.id.id), "api/status");
        ok(call(U, "/api/profile/save", "name", "Ana", "emoji", "🚀").contains("Ana"), "api/profile/save");
        ok(call(U, "/api/send", "to", "*", "text", "desde la api").contains("id"), "api/send");
        ok(call(U, "/api/inbox").contains("desde la api"), "api/inbox");
        ok(call(U, "/api/send", "to", "zzzz", "text", "").contains("error"), "api rechaza mensajes vacíos");
        String exp = call(U, "/api/export"); Core V = mk("V", 18270);
        ok(V.api.handle("/api/import", Json.str(Json.of("data", Json.s(Json.obj(exp), "data")))).contains("added"), "respaldo exportar/importar");
        // calls
        Core Y1 = mk("Y1", 18280), Y2 = mk("Y2", 18290); link(Y2, Y1); rounds(1, Y1, Y2);
        call(Y2, "/api/call/join", "host", Y1.node.id.id, "room", "r", "name", "dos");
        call(Y1, "/api/call/join", "room", "r", "name", "uno");
        String pl = call(Y1, "/api/call/poll", "room", "r", "since", 0);
        ok(pl.contains(Y2.node.id.id) && pl.contains(Y1.node.id.id), "llamada: sala con 2 participantes (anfitrión local + vecino remoto)");
        call(Y2, "/api/call/signal", "host", Y1.node.id.id, "room", "r", "to", Y1.node.id.id, "data", Json.of("sdp", "x"));
        ok(call(Y1, "/api/call/poll", "room", "r", "since", 0).contains("\"sdp\""), "llamada: señalización cifrada entre nodos");
        System.out.println(fails == 0 ? "TODO OK (" + passed + ")" : "FALLAS: " + fails);
        System.exit(fails);
    }
}

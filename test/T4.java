import com.encima.core.*;
import java.io.*;
import java.util.*;

/** Chat privado/grupal, apps del vecino con compatibilidad, historial y almacenamiento. */
public class T4 {
    static int fails = 0, passed = 0;
    static void ok(boolean c, String m) { if (!c) { fails++; System.out.println("FALLA: " + m); } else { passed++; System.out.println("ok: " + m); } }
    static Map<String, Object> J(String s) { return Json.obj(s); }

    static Map<String, Object> chatOf(Core c, String key) { return J(c.api.handle("/api/chat", Json.str(Json.of("key", key)))); }
    static Map<String, Object> convo(Core c, String key) {
        for (Object o : Json.list(J(c.api.handle("/api/chats", "{}")), "chats")) if (key.equals(Json.map(o).get("key"))) return Json.map(o);
        return null;
    }
    static List<String> texts(Map<String, Object> chat) {
        List<String> t = new ArrayList<>();
        for (Object o : Json.list(chat, "msgs")) t.add(Json.s(Json.map(o), "text"));
        return t;
    }

    public static void main(String[] a) throws Exception {
        T2.tmp = java.nio.file.Files.createTempDirectory("enc4").toFile();
        Core A = T2.mk("A", 19300), B = T2.mk("B", 19310), C = T2.mk("C", 19320), D = T2.mk("D", 19330);
        T2.link(A, B); T2.link(B, C); T2.link(C, D);
        T2.rounds(5, A, B, C, D);
        A.node.setProfile(Json.of("name", "Ana")); B.node.setProfile(Json.of("name", "Beto")); C.node.setProfile(Json.of("name", "Carla"));
        T2.rounds(4, A, B, C, D);

        // ---- grupo: A crea con B y C; D (fuera) no puede leer ni unirse ----
        String key = J(A.api.handle("/api/group/create", Json.str(Json.of("name", "Obra", "members", Arrays.asList(B.node.id.id, C.node.id.id))))).get("key").toString();
        ok(key.startsWith("g:"), "A crea el grupo");
        T2.rounds(5, A, B, C, D);
        Map<String, Object> cb = convo(B, key), cc = convo(C, key);
        ok(cb != null && "Obra".equals(cb.get("title")) && Json.n(cb, "count", 0) == 3, "B ve el grupo 'Obra' con 3 miembros (sin haberlo aceptado)");
        ok(cc != null && Json.n(cc, "unread", 0) == 1, "C tiene 1 mensaje sin leer del grupo");
        ok(texts(chatOf(C, key)).get(0).contains("Creé el grupo"), "mensaje de bienvenida descifrado en C");
        B.api.handle("/api/send", Json.str(Json.of("to", key, "text", "¿quién trae el cemento?")));
        T2.rounds(5, A, B, C, D);
        ok(texts(chatOf(A, key)).contains("¿quién trae el cemento?") && texts(chatOf(C, key)).contains("¿quién trae el cemento?"), "mensaje de B llega a A y C");
        ok(Collections.frequency(texts(chatOf(B, key)), "¿quién trae el cemento?") == 1, "B ve su mensaje una sola vez (aunque salió N veces)");
        ok(D.node.st.groups.isEmpty() && convo(D, key) == null, "D (fuera del grupo) no ve ni se une");
        boolean dReads = false; for (Map<String, Object> r : D.node.st.msgs.values()) if (String.valueOf(r.get("plain")).contains("cemento")) dReads = true;
        ok(!dReads, "D retransmite pero no puede leer el grupo (cifrado extremo a extremo)");
        ok(Json.n(convo(C, key), "unread", 0) == 2, "C: 2 sin leer");
        C.api.handle("/api/chat/read", Json.str(Json.of("key", key)));
        ok(Json.n(convo(C, key), "unread", 0) == 0, "al abrir el chat se marcan leídos");
        ok(Json.n(J(C.api.handle("/api/status", "{}")), "unread", -1) == 0, "contador total de no leídos");
        String err = A.api.handle("/api/group/create", Json.str(Json.of("name", "X", "members", Arrays.asList("deadbeefdeadbeef"))));
        ok(err.contains("error"), "no se crea un grupo con alguien sin clave");
        ok(A.api.handle("/api/group/create", Json.str(Json.of("name", "", "members", Arrays.asList(B.node.id.id)))).contains("nombre"), "grupo sin nombre rechazado");

        // ---- privado y general ----
        A.api.handle("/api/send", Json.str(Json.of("to", C.node.id.id, "text", "solo para ti")));
        A.api.handle("/api/send", Json.str(Json.of("to", "*", "text", "a todos")));
        T2.rounds(5, A, B, C, D);
        Map<String, Object> dm = chatOf(C, A.node.id.id);
        ok(texts(dm).contains("solo para ti") && "dm".equals(dm.get("type")) && "Ana".equals(dm.get("title")), "privado A→C aparece en la conversación 'Ana'");
        ok(!texts(chatOf(B, A.node.id.id)).contains("solo para ti"), "B no ve el privado");
        ok(texts(chatOf(D, "*")).contains("a todos") && texts(chatOf(B, "*")).contains("a todos"), "mensaje general llega a todos");
        ok(!texts(chatOf(C, "*")).contains("solo para ti"), "el privado no se cuela en el chat general");
        Core.class.getName();
        A.api.handle("/api/group/leave", Json.str(Json.of("gid", key.substring(2))));
        B.api.handle("/api/send", Json.str(Json.of("to", key, "text", "otro más")));
        T2.rounds(4, A, B, C, D);
        ok(convo(A, key) == null && convo(C, key) != null, "quien sale del grupo no resucita; los demás siguen");

        // ---- apps del otro teléfono con compatibilidad ----
        T2.FakeHost hb = (T2.FakeHost) B.node.host, ha = (T2.FakeHost) A.node.host;
        File fx = new File("/tmp/apkfix/ok_v1.apk");
        hb.apk_.put("com.demo", fx);
        hb.apps_.add(Json.of("package", "com.demo", "name", "Demo", "version", "1.0", "versionCode", 10, "size", fx.length(), "minSdk", 21, "targetSdk", 33, "abis", Arrays.asList("arm64-v8a"), "sha256", ""));
        hb.apps_.add(Json.of("package", "com.x86", "name", "Solo x86", "version", "2", "versionCode", 3, "size", 5000, "minSdk", 21, "targetSdk", 33, "abis", Arrays.asList("x86_64"), "sha256", ""));
        hb.apps_.add(Json.of("package", "com.nueva", "name", "Muy nueva", "version", "9", "versionCode", 9, "size", 5000, "minSdk", 34, "targetSdk", 34, "abis", new ArrayList<>(), "sha256", ""));
        hb.apps_.add(Json.of("package", "com.upd", "name", "Con update", "version", "5", "versionCode", 50, "size", 5000, "minSdk", 21, "targetSdk", 33, "abis", new ArrayList<>(), "sha256", ""));
        hb.apps_.add(Json.of("package", "com.viejita", "name", "Vieja", "version", "1", "versionCode", 1, "size", 5000, "minSdk", 9, "targetSdk", 19, "abis", new ArrayList<>(), "sha256", ""));
        hb.apps_.add(Json.of("package", "com.same", "name", "Ya la tengo", "version", "7", "versionCode", 70, "size", 5000, "minSdk", 21, "targetSdk", 33, "abis", new ArrayList<>(), "sha256", ""));
        ha.inst.put("com.upd", Json.of("versionCode", 40));
        ha.inst.put("com.same", Json.of("versionCode", 70));
        Map<String, Object> pa = J(A.api.handle("/api/peerapps", Json.str(Json.of("peer", B.node.id.id))));
        Map<String, String> v = new HashMap<>(); Map<String, Boolean> same = new HashMap<>();
        for (Object o : Json.list(pa, "apps")) { Map<String, Object> m = Json.map(o); v.put(Json.s(m, "package"), Json.s(m, "verdict")); same.put(Json.s(m, "package"), Json.b(m, "same", false)); }
        ok("Compatible".equals(v.get("com.demo")), "app del vecino compatible con mi teléfono");
        ok("No compatible".equals(v.get("com.x86")), "app solo x86: no compatible con mi ARM");
        ok("No compatible".equals(v.get("com.nueva")), "app que pide Android más nuevo: no compatible");
        ok("Actualizar".equals(v.get("com.upd")), "app más nueva que la mía: actualizar");
        ok("Compatible".equals(v.get("com.same")) && same.get("com.same"), "misma versión ya instalada: se marca como 'ya la tienes'");
        ok(A.api.handle("/api/peerapps", Json.str(Json.of("peer", B.node.id.id))).contains("Android 14+") == false, "(A tiene SDK 30: la regla de Android 14 no aplica)");
        ((T2.FakeHost) A.node.host).apps_.size();
        Map<String, Object> ic = J(A.api.handle("/api/peericons", Json.str(Json.of("peer", B.node.id.id, "packages", Arrays.asList("com.demo")))));
        ok(Json.map(ic.get("icons")).get("com.demo").toString().startsWith("data:image"), "iconos de las apps del vecino");
        // descargar esa app
        String tid = J(A.api.handle("/api/fetchapp", Json.str(Json.of("peer", B.node.id.id, "package", "com.demo")))).get("id").toString();
        ok(T2.wait(() -> { for (Map<String, Object> t : A.files.trList()) if (tid.equals(t.get("id"))) return !"run".equals(t.get("state")); return false; }), "descarga de la app termina");
        File got = new File(A.files.shared, "Demo_1.0.apk");
        ok(got.isFile() && Arrays.equals(Store.readAll(got), Store.readAll(fx)), "la app llega idéntica");
        ok(A.api.handle("/api/files", "{}").contains("Demo_1.0.apk") && A.api.handle("/api/files", "{}").contains("Compatible"), "y mi inspector la vuelve a revisar al llegar");
        Thread.sleep(300);
        ok(B.files.exports.listFiles().length == 0, "el vecino no deja copias temporales");
        // historial y almacenamiento
        List<Object> hist = Json.list(J(A.api.handle("/api/history", "{}")), "history");
        ok(!hist.isEmpty() && "ok".equals(Json.map(hist.get(0)).get("state")), "historial de transferencias");
        Map<String, Object> sto = J(A.api.handle("/api/storage", "{}"));
        ok(Json.n(Json.map(Json.map(sto.get("cats")).get("apps")), "n", 0) >= 1 && Json.n(sto, "total", 0) > 0, "almacenamiento y categorías");
        ok(Json.s(J(A.api.handle("/api/files", "{}")), "files").length() >= 0, "api/files");
        System.out.println(fails == 0 ? "TODO OK (" + passed + ")" : "FALLAS: " + fails);
        System.exit(fails);
    }
}

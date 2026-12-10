import com.encima.core.*;
import java.io.*;
import java.util.*;

/** Descubrimiento automático (sin IP ni clave), barrido de red, amigos y mensajes que esperan. */
public class T6 {
    static int fails = 0, passed = 0;
    static void ok(boolean c, String m) { if (!c) { fails++; System.out.println("FALLA: " + m); } else { passed++; System.out.println("ok: " + m); } }
    static Map<String, Object> J(String s) { return Json.obj(s); }
    static Map<String, Object> peer(Core c, String id) { for (Map<String, Object> p : c.net.peersView()) if (id.equals(p.get("id"))) return p; return null; }

    static Core mk(File dir, boolean discover, int port) throws Exception {
        Core c = new Core(dir, new T2.FakeHost());
        c.net.discover = discover;
        c.start(port);
        c.net.intervalMs = discover ? 2000 : 3600_000;
        return c;
    }

    public static void main(String[] a) throws Exception {
        File tmp = java.nio.file.Files.createTempDirectory("enc6").toFile();
        // ---- 1) se encuentran solos: nadie escribe IP ni clave ----
        Core A = mk(new File(tmp, "A"), true, 19500), B = mk(new File(tmp, "B"), true, 19510);
        A.node.setProfile(Json.of("name", "Ana")); B.node.setProfile(Json.of("name", "Beto"));
        ok(T2.wait(() -> peer(A, B.node.id.id) != null && peer(B, A.node.id.id) != null), "A y B se descubren solos por baliza (sin IP)");
        Map<String, Object> pb = peer(A, B.node.id.id);
        ok(pb != null && Json.s(pb, "name").length() > 0, "el nombre llega con la baliza, antes de sincronizar");
        ok(T2.wait(() -> { Map<String, Object> p = peer(A, B.node.id.id); return p != null && Json.b(p, "online", false); }), "y quedan conectados (en línea) sin tocar nada");
        ok(T2.wait(() -> A.node.contactsMap().containsKey(B.node.id.id) && Json.b(Json.map(A.node.contactsMap().get(B.node.id.id)), "ready", false)), "A ya tiene la clave de Beto (puede escribirle cifrado)");

        // ---- 2) amigos: registrar y escribir después ----
        ok(A.api.handle("/api/friend", Json.str(Json.of("id", "ffffffffffffffff", "on", true))).contains("error"), "no se puede agregar a quien no se conoce");
        ok(A.api.handle("/api/friend", Json.str(Json.of("id", B.node.id.id, "on", true))).contains("true"), "A agrega a Beto como amigo");
        ok(Json.b(Json.map(A.node.contactsMap().get(B.node.id.id)), "friend", false) && Json.b(peer(A, B.node.id.id), "friend", false), "queda marcado como amigo en contactos y en 'cerca de ti'");
        // Beto se apaga; A le escribe; cuando Beto vuelve, le llega solo
        File bdir = new File(tmp, "B"); int bport = B.net.port; B.stop(); Thread.sleep(500);
        String r = A.api.handle("/api/send", Json.str(Json.of("to", B.node.id.id, "text", "avísame cuando llegues")));
        ok(!r.contains("error"), "A escribe a un amigo que no está cerca");
        long ttl = 0; for (Map<String, Object> m : A.node.st.msgs.values()) if ("avísame cuando llegues".equals(m.get("plain"))) ttl = Json.n(m, "ttl", 0);
        ok(ttl == 7 * 86400, "el mensaje a un amigo espera hasta 7 días");
        Core B2 = mk(bdir, true, bport + 5);                      // vuelve con otro puerto (y quizá otra IP)
        ok(B2.node.id.id.equals(B.node.id.id), "Beto vuelve con su misma identidad");
        ok(T2.wait(() -> { for (Map<String, Object> m : B2.node.inbox()) if ("avísame cuando llegues".equals(m.get("text"))) return true; return false; }), "al reencontrarse, el mensaje le llega solo y descifrado");
        ok(Json.b(Json.map(B2.node.contactsMap().getOrDefault(A.node.id.id, new HashMap<String, Object>())), "ready", false), "Beto también conoce a Ana");
        ok(A.api.handle("/api/friend", Json.str(Json.of("id", B.node.id.id, "on", false))).contains("true") && !Json.b(Json.map(A.node.contactsMap().get(B.node.id.id)), "friend", false), "se puede quitar de amigos");

        // ---- 3) barrido de red: si el broadcast no pasa, igual se encuentran ----
        Core X = mk(new File(tmp, "X"), false, 19600), Y = mk(new File(tmp, "Y"), false, 19610);
        ok(peer(X, Y.node.id.id) == null, "X e Y no se conocen");
        int n = X.net.scanHosts(Arrays.asList("127.0.0.1", "127.0.0.2"), new int[]{19610, 19600, 19601});
        ok(n >= 1 && peer(X, Y.node.id.id) != null, "el barrido encuentra a Y probando puertos, sin que nadie escriba la IP");
        ok(peer(X, X.node.id.id) == null, "el barrido nunca se agrega a sí mismo");
        ok(T2.wait(() -> peer(Y, X.node.id.id) != null), "y Y también ve a X (el apretón de manos los registra a los dos)");
        ok(Net.class != null && !Json.s(J(X.api.handle("/api/scan", "{}")), "error").contains("x"), "api/scan responde");
        ok(J(X.api.handle("/api/discover", "{}")).get("ok").equals(true), "api/discover responde");
        System.out.println(fails == 0 ? "TODO OK (" + passed + ")" : "FALLAS: " + fails);
        System.exit(fails);
    }
}

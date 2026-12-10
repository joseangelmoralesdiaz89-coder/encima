import com.encima.core.*;
import java.io.*;
import java.util.*;

/** Genera respuestas reales del motor para probar la pantalla (no es una prueba: escribe /tmp/ui-canned.json). */
public class T5 {
    public static void main(String[] a) throws Exception {
        T2.tmp = java.nio.file.Files.createTempDirectory("enc5").toFile();
        Core A = T2.mk("A", 19400), B = T2.mk("B", 19410), C = T2.mk("C", 19420);
        T2.link(A, B); T2.link(B, C);
        T2.FakeHost ha = (T2.FakeHost) A.node.host, hb = (T2.FakeHost) B.node.host;
        File fx = new File("/tmp/apkfix/ok_v1.apk");
        hb.apk_.put("com.demo", fx);
        hb.apps_.add(Json.of("package", "com.demo", "name", "Demo", "version", "1.0", "versionCode", 10, "size", fx.length(), "minSdk", 21, "targetSdk", 33, "abis", Arrays.asList("arm64-v8a"), "sha256", ""));
        hb.apps_.add(Json.of("package", "com.x86", "name", "Solo x86", "version", "2", "versionCode", 3, "size", 5000, "minSdk", 21, "targetSdk", 33, "abis", Arrays.asList("x86_64"), "sha256", ""));
        ha.apps_.add(Json.of("package", "com.mia", "name", "Mi app", "version", "3", "size", 4096, "splits", 0));
        T2.rounds(4, A, B, C);
        A.node.setProfile(Json.of("name", "Ana", "emoji", "🦊", "status", "en la obra")); B.node.setProfile(Json.of("name", "Beto")); C.node.setProfile(Json.of("name", "Carla"));
        T2.rounds(4, A, B, C);
        String gk = Json.obj(A.api.handle("/api/group/create", Json.str(Json.of("name", "Obra", "members", Arrays.asList(B.node.id.id, C.node.id.id))))).get("key").toString();
        A.api.handle("/api/send", Json.str(Json.of("to", B.node.id.id, "text", "hola Beto")));
        A.api.handle("/api/send", Json.str(Json.of("to", "*", "text", "a todos")));
        A.api.handle("/api/friend", Json.str(Json.of("id", B.node.id.id, "on", true)));
        T2.rounds(5, A, B, C);
        B.api.handle("/api/send", Json.str(Json.of("to", gk, "text", "¿quién trae el cemento?")));
        T2.rounds(5, A, B, C);
        try (FileOutputStream o = new FileOutputStream(new File(A.files.shared, "foto.jpg"))) { o.write(new byte[2000]); }
        try (FileOutputStream o = new FileOutputStream(new File(A.files.shared, "x.apk"))) { o.write(Store.readAll(fx)); }
        String tid = Json.obj(A.api.handle("/api/fetchapp", Json.str(Json.of("peer", B.node.id.id, "package", "com.demo")))).get("id").toString();
        T2.wait(() -> { for (Map<String, Object> t : A.files.trList()) if (tid.equals(t.get("id"))) return !"run".equals(t.get("state")); return false; });
        A.rules.save(Json.of("name", "auto", "trigger", Json.of("type", "msg", "contains", "hola"), "actions", Arrays.asList(Json.of("type", "send", "to", "{from}", "text", "chao"))));
        Map<String, Object> out = new LinkedHashMap<>();
        String[] paths = {"/api/status", "/api/chats", "/api/files", "/api/storage", "/api/peerapps", "/api/apps", "/api/transfers", "/api/history", "/api/rules", "/api/peerfiles", "/api/group_start", "/api/group_scan"};
        for (String p : paths) {
            String body = p.equals("/api/peerapps") || p.equals("/api/peerfiles") ? Json.str(Json.of("peer", B.node.id.id)) : "{}";
            out.put(p, p.equals("/api/group_start") ? Json.of("ok", true, "ssid", "DIRECT-En-Ana", "pass", "x", "message", "") : p.equals("/api/group_scan") ? Json.of("groups", Arrays.asList(Json.of("ssid", "DIRECT-En-Beto", "name", "Beto")), "message", "") : Json.obj(A.api.handle(p, body)));
        }
        out.put("/api/peericons", Json.obj(A.api.handle("/api/peericons", Json.str(Json.of("peer", B.node.id.id, "packages", Arrays.asList("com.demo"))))));
        out.put("/api/appicons", Json.obj(A.api.handle("/api/appicons", Json.str(Json.of("packages", Arrays.asList("com.mia"))))));
        out.put("chat:*", Json.obj(A.api.handle("/api/chat", Json.str(Json.of("key", "*")))));
        out.put("chat:" + B.node.id.id, Json.obj(A.api.handle("/api/chat", Json.str(Json.of("key", B.node.id.id)))));
        out.put("chat:" + gk, Json.obj(A.api.handle("/api/chat", Json.str(Json.of("key", gk)))));
        out.put("_keys", Json.of("dm", B.node.id.id, "group", gk));
        try (FileOutputStream o = new FileOutputStream("/tmp/ui-canned.json")) { o.write(Json.str(out).getBytes("UTF-8")); }
        System.out.println("canned ok " + Json.str(out).length());
        System.exit(0);
    }
}

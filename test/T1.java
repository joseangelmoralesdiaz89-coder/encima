import com.encima.core.*;
import java.net.*;
import java.util.*;

public class T1 {
    static int fails = 0;
    static void ok(boolean c, String m) { if (!c) { fails++; System.out.println("FALLA: " + m); } else System.out.println("ok: " + m); }
    public static void main(String[] a) throws Exception {
        // json
        Map<String,Object> m = Json.obj("{\"a\":1,\"b\":[true,null,\"x\\n\\u00e9\"],\"c\":{\"d\":-2.5}}");
        ok(Json.n(m,"a",0)==1 && Json.str(m).contains("\"d\":-2.5"), "json ida y vuelta");
        // base64
        byte[] r = Crypto.rand(37);
        ok(Arrays.equals(r, Crypto.unb64(Crypto.b64(r))), "base64");
        ok(Crypto.b64("Man".getBytes()).equals("TWFu") && Crypto.b64("Ma".getBytes()).equals("TWE="), "base64 estándar");
        // identidad y firmas
        Crypto.Identity A = Crypto.newIdentity(), B = Crypto.newIdentity();
        ok(A.id.length()==16 && A.id.equals(Crypto.idOf(A.pub)), "id = hash de la clave");
        Crypto.Identity A2 = Crypto.decode(A.encode());
        ok(A2.id.equals(A.id) && Crypto.verify(A.pub, "x".getBytes(), Crypto.sign(A2.priv, "x".getBytes())), "identidad se guarda y firma");
        ok(!Crypto.verify(B.pub, "x".getBytes(), Crypto.sign(A.priv, "x".getBytes())), "firma ajena rechazada");
        // sellado e2e
        byte[] s = Crypto.seal(A, B.pub, "hola secreto".getBytes());
        ok(new String(Crypto.open(B, A.pub, s)).equals("hola secreto"), "e2e abre el destinatario");
        Crypto.Identity C = Crypto.newIdentity();
        boolean threw = false; try { Crypto.open(C, A.pub, s); } catch (Exception e) { threw = true; }
        ok(threw, "e2e: un tercero no puede abrir");
        // canal
        ServerSocket ss = new ServerSocket(0);
        final String[] seen = new String[1];
        Thread t = new Thread(() -> { try {
            Chan c = Chan.accept(ss.accept(), B); seen[0] = c.peerId;
            Map<String,Object> q = c.recvJson(); c.sendJson(Json.of("eco", q.get("x")));
            byte[] p = c.recv(); c.send(Chan.T_DATA, p, 1, p.length-1);
        } catch (Exception e) { e.printStackTrace(); } });
        t.start();
        Chan c = Chan.connect("127.0.0.1", ss.getLocalPort(), A, B.id, 3000);
        ok(c.peerId.equals(B.id), "cliente autentica al servidor");
        ok("hola".equals(c.rpc(Json.of("x","hola")).get("eco")), "rpc cifrado");
        c.send(Chan.T_DATA, "datos".getBytes(), 0, 5);
        byte[] back = c.recv(); ok(back[0]=='D' && new String(back,1,back.length-1).equals("datos"), "datos binarios");
        t.join(); ok(A.id.equals(seen[0]), "servidor autentica al cliente");
        // vecino equivocado
        ServerSocket s2 = new ServerSocket(0);
        new Thread(() -> { try { Chan.accept(s2.accept(), C); } catch (Exception e) { } }).start();
        threw = false; try { Chan.connect("127.0.0.1", s2.getLocalPort(), A, B.id, 3000); } catch (Exception e) { threw = true; }
        ok(threw, "suplantación de ID rechazada");
        // manipulación: un atacante en medio cambia un byte
        ServerSocket s3 = new ServerSocket(0), proxy = new ServerSocket(0);
        new Thread(() -> { try { Chan x = Chan.accept(s3.accept(), B); x.recv(); x.sendJson(Json.of("ok",1)); } catch (Exception e) { } }).start();
        new Thread(() -> { try { Socket cl = proxy.accept(), sv = new Socket("127.0.0.1", s3.getLocalPort());
            Thread up = new Thread(() -> pipe(cl, sv, true)); up.start(); pipe(sv, cl, false); } catch (Exception e) { } }).start();
        threw = false; try { Chan y = Chan.connect("127.0.0.1", proxy.getLocalPort(), A, B.id, 3000); armed = true; y.rpc(Json.of("x",1)); } catch (Exception e) { threw = true; }
        ok(threw, "trama manipulada detectada");
        System.out.println(fails == 0 ? "TODO OK" : "FALLAS: " + fails);
        System.exit(fails);
    }
    static volatile boolean armed = false;
    static void pipe(Socket from, Socket to, boolean flip) { try { byte[] b = new byte[4096]; int n; var in = from.getInputStream(); var out = to.getOutputStream();
        while ((n = in.read(b)) > 0) { if (flip && armed) b[n-1] ^= 1; out.write(b, 0, n); out.flush(); } } catch (Exception e) { } }
}

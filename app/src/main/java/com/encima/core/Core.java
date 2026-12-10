package com.encima.core;

import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;

/** Todo el motor de Encima junto. En Android lo crea NodeService; en el JDK, las pruebas. */
public final class Core {
    public static final String VERSION = "1.1.0";
    public static final int PROTO = 2;
    public final Node node;
    public final Files files;
    public final Rules rules;
    public final Net net;
    public final Api api;

    public Core(File dir, Host host) throws IOException, GeneralSecurityException {
        node = new Node(dir, host);
        files = new Files(node, new File(dir, "shared"), new File(dir, "tmp"));
        rules = new Rules(node);
        net = new Net(node, files, rules);
        net.peerListeners.add((id, st) -> rules.fire("peer", Json.of("peer", id, "state", st)));
        node.listeners.add(m -> {                       // avisos cuando Encima no está a la vista
            if (host.uiVisible()) return;
            String who = Json.s(m, "gname").isEmpty() ? Json.s(m, "fname") : Json.s(m, "gname") + " · " + Json.s(m, "fname");
            host.notify(who.isEmpty() ? "Encima" : who, Json.s(m, "text"));
        });
        api = new Api(this);
    }

    public int start(int port) throws IOException {
        int p = net.start(port);
        node.announce();
        return p;
    }

    public void stop() {
        net.stop();
        node.st.saveNow();
    }
}

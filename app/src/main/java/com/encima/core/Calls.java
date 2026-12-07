package com.encima.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Señalización de llamadas (WebRTC). Solo memoria: jamás toca la cola de mensajes. */
public final class Calls {
    static final long STALE_MS = 15000;

    private static final class Room {
        final Map<String, long[]> seen = new LinkedHashMap<>();   // who -> {lastSeen}
        final Map<String, String> names = new HashMap<>();
        final List<Map<String, Object>> q = new ArrayList<>();
    }

    private final Map<String, Room> rooms = new HashMap<>();
    private long seq = 0;

    public synchronized void join(String room, String who, String name) {
        Room r = rooms.get(room);
        if (r == null) rooms.put(room, r = new Room());
        r.seen.put(who, new long[]{System.currentTimeMillis()});
        r.names.put(who, name.length() > 24 ? name.substring(0, 24) : name);
    }

    public synchronized void leave(String room, String who) {
        Room r = rooms.get(room);
        if (r == null) return;
        r.seen.remove(who);
        r.names.remove(who);
        if (r.seen.isEmpty()) rooms.remove(room);
    }

    public synchronized long signal(String room, String from, String to, Object data) {
        Room r = rooms.get(room);
        if (r == null) rooms.put(room, r = new Room());
        seq++;
        r.q.add(Json.of("seq", seq, "from", from, "to", to, "data", data));
        while (r.q.size() > 200) r.q.remove(0);
        return seq;
    }

    /** También hace de latido. */
    public synchronized Map<String, Object> poll(String room, String me, long since) {
        Room r = rooms.get(room);
        if (r == null) rooms.put(room, r = new Room());
        long now = System.currentTimeMillis();
        if (r.seen.containsKey(me)) r.seen.get(me)[0] = now;
        for (Iterator<Map.Entry<String, long[]>> it = r.seen.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, long[]> e = it.next();
            if (now - e.getValue()[0] > STALE_MS) {
                r.names.remove(e.getKey());
                it.remove();
            }
        }
        List<Object> peers = new ArrayList<>(), ev = new ArrayList<>();
        for (String k : r.seen.keySet()) peers.add(Json.of("id", k, "name", r.names.get(k)));
        for (Map<String, Object> e : r.q) if (Json.n(e, "seq", 0) > since && me.equals(e.get("to"))) ev.add(e);
        return Json.of("peers", peers, "events", ev, "seq", seq);
    }

    public synchronized Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<String, Room> e : rooms.entrySet()) if (!e.getValue().seen.isEmpty()) m.put(e.getKey(), e.getValue().seen.size());
        return m;
    }
}

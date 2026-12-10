package com.encima.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persistencia local: todo en memoria + archivo JSON que se reescribe de forma atómica. Sin dependencias. */
public final class Store {
    public final Map<String, Object> meta = new LinkedHashMap<>();
    public final Map<String, Map<String, Object>> msgs = new LinkedHashMap<>();
    public final Map<String, Map<String, Object>> contacts = new LinkedHashMap<>();
    public final List<Map<String, Object>> peers = new ArrayList<>();
    public final List<Map<String, Object>> rules = new ArrayList<>();
    public final List<Map<String, Object>> runs = new ArrayList<>();
    public final Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
    public final Map<String, Object> reads = new LinkedHashMap<>();
    public final List<Map<String, Object>> hist = new ArrayList<>();

    private final File file;
    private volatile boolean dirty = false;

    private Store(File f) {
        file = f;
    }

    public static Store open(File f) {
        Store s = new Store(f);
        if (f.exists()) {
            try {
                Map<String, Object> j = Json.obj(new String(readAll(f), StandardCharsets.UTF_8));
                s.meta.putAll(Json.map(j.get("meta")));
                for (Map.Entry<String, Object> e : Json.map(j.get("msgs")).entrySet()) s.msgs.put(e.getKey(), Json.map(e.getValue()));
                for (Map.Entry<String, Object> e : Json.map(j.get("contacts")).entrySet()) s.contacts.put(e.getKey(), Json.map(e.getValue()));
                for (Object o : Json.list(j, "peers")) s.peers.add(Json.map(o));
                for (Object o : Json.list(j, "rules")) s.rules.add(Json.map(o));
                for (Object o : Json.list(j, "runs")) s.runs.add(Json.map(o));
                for (Map.Entry<String, Object> e : Json.map(j.get("groups")).entrySet()) s.groups.put(e.getKey(), Json.map(e.getValue()));
                s.reads.putAll(Json.map(j.get("reads")));
                for (Object o : Json.list(j, "hist")) s.hist.add(Json.map(o));
            } catch (IOException | RuntimeException e) {
                File bad = new File(f.getPath() + ".corrupto");     // no perder nada: se aparta y se arranca limpio
                f.renameTo(bad);
            }
        }
        Thread t = new Thread(s::flusher, "encima-store");
        t.setDaemon(true);
        t.start();
        return s;
    }

    public void touch() {
        dirty = true;
    }

    private void flusher() {
        while (true) {
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                return;
            }
            if (dirty) saveNow();
        }
    }

    public void saveNow() {
        String data;
        synchronized (this) {
            dirty = false;
            data = Json.str(Json.of("meta", meta, "msgs", msgs, "contacts", contacts, "peers", peers, "rules", rules, "runs", runs, "groups", groups, "reads", reads, "hist", hist));
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(data.getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(file)) {
            file.delete();
            tmp.renameTo(file);
        }
    }

    public static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    public String m(String k, String def) {
        Object o = meta.get(k);
        return o == null ? def : String.valueOf(o);
    }

    public void put(String k, String v) {
        meta.put(k, v);
        touch();
    }
}

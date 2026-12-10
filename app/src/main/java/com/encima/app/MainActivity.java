package com.encima.app;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.webkit.MimeTypeMap;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import com.encima.core.Core;
import com.encima.core.Json;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pantalla de Encima: un WebView que sirve la interfaz desde los assets de la app (nunca sale a internet)
 * y habla con el nodo por un puente nativo. No hay servidor HTTP local ni permisos innecesarios.
 */
public class MainActivity extends Activity {
    private static final int REQ_PICK = 1, REQ_MIC = 2, REQ_NOTIF = 3, REQ_STORAGE = 4, REQ_PHOTO = 5, REQ_HOTSPOT = 6;
    static volatile boolean visible = false;
    private static final String ORIGIN = "encima.app";

    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private int pickCb = 0;
    private ValueCallback<Uri[]> photoChooser;
    private PermissionRequest pendingPerm;
    private Runnable afterStorage;
    private boolean loaded = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#0b0d12"));
        getWindow().setNavigationBarColor(Color.parseColor("#0b0d12"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0b0d12"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "EncimaApi");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!ORIGIN.equals(u.getHost())) return blocked(403);            // nada sale a internet
                String p = u.getPath();
                if (p == null || p.equals("/") || p.isEmpty()) p = "/index.html";
                try {
                    return new WebResourceResponse(p.endsWith(".html") ? "text/html" : "application/octet-stream", "utf-8",
                            getAssets().open("web" + p));
                } catch (IOException e) {
                    return blocked(404);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !ORIGIN.equals(r.getUrl().getHost());
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                loaded = true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {   // foto del perfil
                if (photoChooser != null) photoChooser.onReceiveValue(null);
                photoChooser = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                try {
                    startActivityForResult(i, REQ_PHOTO);
                } catch (Exception e) {
                    photoChooser = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest req) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            req.grant(req.getResources());
                        } else {
                            pendingPerm = req;
                            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                        }
                    }
                });
            }
        });

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
        Intent svc = new Intent(this, NodeService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        load();
    }

    private static WebResourceResponse blocked(int code) {
        return new WebResourceResponse("text/plain", "utf-8", code, code == 404 ? "No existe" : "Bloqueado",
                new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }

    private void load() {
        if (loaded) return;
        if (NodeService.core != null) {
            web.loadUrl("https://" + ORIGIN + "/");
        } else if (NodeService.error != null) {
            web.loadData("<body style='background:#0b0d12;color:#fff;font:16px sans-serif;padding:24px'><h2>Encima no pudo arrancar</h2><p>"
                    + NodeService.error.replace("<", "&lt;") + "</p></body>", "text/html", "utf-8");
        } else {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    load();
                }
            }, 250);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    // ---------------- puente JS <-> nodo ----------------
    private void reply(final int cb, final String json) {
        final String js = "window.__r(" + cb + "," + json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")";
        ui.post(new Runnable() {
            @Override
            public void run() {
                web.evaluateJavascript(js, null);
            }
        });
    }

    private void toast(final String t) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, t, Toast.LENGTH_LONG).show();
            }
        });
    }

    public class Bridge {
        @JavascriptInterface
        public void call(final String path, final String body, final int cb) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    Core c = NodeService.core;
                    if (c == null) {
                        reply(cb, "{\"error\":\"el nodo todavía está arrancando\"}");
                        return;
                    }
                    try {
                        switch (path) {
                            case "/api/pick":
                                pick(cb);
                                return;
                            case "/api/install": {
                                File f = c.files.fileOf(Json.s(Json.obj(body), "name"));
                                String m = Installer.install(MainActivity.this, f);
                                reply(cb, m == null ? "{\"ok\":true}" : Json.str(Json.of("error", m)));
                                return;
                            }
                            case "/api/save":
                                save(cb, c.files.fileOf(Json.s(Json.obj(body), "name")));
                                return;
                            case "/api/open":
                                openFile(cb, c.files.fileOf(Json.s(Json.obj(body), "name")));
                                return;
                            case "/api/group_start":
                                startGroup(cb, Json.s(Json.obj(body), "name"));
                                return;
                            case "/api/group_stop":
                                GroupNet.stop(MainActivity.this);
                                reply(cb, "{\"ok\":true}");
                                return;
                            case "/api/group_scan":
                                scanGroups(cb, !Json.b(Json.obj(body), "quiet", false));
                                return;
                            case "/api/group_join":
                                joinGroup(cb, Json.s(Json.obj(body), "ssid"));
                                return;
                            case "/api/open_settings":
                                openSettings(cb, Json.s(Json.obj(body), "what"));
                                return;
                            default:
                                reply(cb, c.api.handle(path, body));
                        }
                    } catch (IOException | RuntimeException e) {
                        reply(cb, Json.str(Json.of("error", String.valueOf(e.getMessage()))));
                    }
                }
            });
        }
    }

    // ---------------- elegir archivos ----------------
    private void pick(final int cb) {
        pickCb = cb;
        ui.post(new Runnable() {
            @Override
            public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(i, REQ_PICK);
                } catch (Exception e) {
                    reply(cb, "{\"error\":\"no hay selector de archivos\"}");
                    pickCb = 0;
                }
            }
        });
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent data) {
        if (rc == REQ_PHOTO && photoChooser != null) {
            Uri[] r = res == RESULT_OK && data != null && data.getData() != null ? new Uri[]{data.getData()} : null;
            photoChooser.onReceiveValue(r);
            photoChooser = null;
            return;
        }
        if (rc != REQ_PICK || pickCb == 0) return;
        final int cb = pickCb;
        pickCb = 0;
        final List<Uri> uris = new ArrayList<>();
        if (res == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) uris.add(data.getData());
        }
        pool.execute(new Runnable() {
            @Override
            public void run() {
                Core c = NodeService.core;
                List<Object> names = new ArrayList<>();
                try {
                    for (Uri u : uris) {
                        InputStream in = getContentResolver().openInputStream(u);
                        if (in == null) continue;
                        names.add(c.files.importStream(displayName(u), in));
                    }
                    reply(cb, Json.str(Json.of("names", names)));
                } catch (IOException | RuntimeException e) {
                    reply(cb, Json.str(Json.of("error", "no pude copiar el archivo: " + e.getMessage())));
                }
            }
        });
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException e) {
            /* usa el último tramo */
        }
        String p = u.getLastPathSegment();
        return p == null ? "archivo" : p;
    }

    // ---------------- abrir con otra app ----------------
    private void openFile(final int cb, final File f) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                String n = f.getName();
                int i = n.lastIndexOf('.');
                String mime = i < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(i + 1).toLowerCase());
                Intent v = new Intent(Intent.ACTION_VIEW);
                v.setDataAndType(Uri.parse("content://" + getPackageName() + ".files/" + Uri.encode(n)), mime == null ? "*/*" : mime);
                v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivity(v);
                    reply(cb, "{\"ok\":true}");
                } catch (ActivityNotFoundException e) {
                    reply(cb, "{\"error\":\"No hay una app para abrir este archivo\"}");
                }
            }
        });
    }

    // ---------------- grupos de Wi-Fi: crear / buscar / unirse (automático) ----------------
    private Runnable afterWifiPerm, deniedWifiPerm;

    private boolean wifiPermOk() {
        String perm = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
        return Build.VERSION.SDK_INT < 26 || checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    /** Ejecuta ok cuando hay permiso de Wi-Fi cercano. Si no lo hay: lo pide (ask) o llama a denied. */
    private void withWifiPerm(boolean ask, final Runnable ok, Runnable denied) {
        if (wifiPermOk()) {
            ui.post(ok);
            return;
        }
        if (!ask) {
            denied.run();
            return;
        }
        afterWifiPerm = ok;
        deniedWifiPerm = denied;
        final String perm = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
        ui.post(new Runnable() {
            @Override
            public void run() {
                requestPermissions(new String[]{perm}, REQ_HOTSPOT);
            }
        });
    }

    private static final String NO_PERM = "{\"ok\":false,\"groups\":[],\"needPerm\":true,\"message\":\"Sin el permiso de Wi-Fi cercano no puedo crear ni buscar grupos. Puedes hacerlo a mano desde Ajustes.\"}";

    private void startGroup(final int cb, final String name) {
        withWifiPerm(true, new Runnable() {
            @Override
            public void run() {
                GroupNet.start(MainActivity.this, name, new GroupNet.Done() {
                    @Override
                    public void onResult(boolean ok, String ssid, String pass, String message) {
                        reply(cb, Json.str(Json.of("ok", ok, "ssid", ssid, "pass", pass, "message", message)));
                    }
                });
            }
        }, new Runnable() {
            @Override
            public void run() {
                reply(cb, NO_PERM);
            }
        });
    }

    private void scanGroups(final int cb, boolean ask) {
        withWifiPerm(ask, new Runnable() {
            @Override
            public void run() {
                GroupNet.scan(MainActivity.this, new GroupNet.Found() {
                    @Override
                    public void onGroups(List<String> ssids, String message) {
                        List<Object> g = new ArrayList<>();
                        for (String s : ssids) g.add(Json.of("ssid", s, "name", s.substring(GroupNet.PREFIX.length())));
                        reply(cb, Json.str(Json.of("groups", g, "message", message)));
                    }
                });
            }
        }, new Runnable() {
            @Override
            public void run() {
                reply(cb, NO_PERM);
            }
        });
    }

    private void joinGroup(final int cb, final String ssid) {
        withWifiPerm(true, new Runnable() {
            @Override
            public void run() {
                GroupNet.join(MainActivity.this, ssid, new GroupNet.Done() {
                    @Override
                    public void onResult(boolean ok, String s, String pass, String message) {
                        reply(cb, Json.str(Json.of("ok", ok, "ssid", s, "message", message)));
                    }
                });
            }
        }, new Runnable() {
            @Override
            public void run() {
                reply(cb, NO_PERM);
            }
        });
    }

    private void openSettings(final int cb, final String what) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                Intent i = new Intent("hotspot".equals(what) ? "android.settings.TETHER_SETTINGS" : Settings.ACTION_WIFI_SETTINGS);
                try {
                    startActivity(i);
                } catch (ActivityNotFoundException e) {
                    try {
                        startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
                    } catch (ActivityNotFoundException e2) {
                        reply(cb, "{\"error\":\"no pude abrir los ajustes\"}");
                        return;
                    }
                }
                reply(cb, "{\"ok\":true}");
            }
        });
    }

    // ---------------- guardar en Descargas ----------------
    private void save(final int cb, final File f) {
        final Runnable go = new Runnable() {
            @Override
            public void run() {
                try {
                    Saver.save(MainActivity.this, f);
                    reply(cb, "{\"ok\":true}");
                } catch (IOException | RuntimeException e) {
                    reply(cb, Json.str(Json.of("error", "no pude guardar: " + e.getMessage())));
                }
            }
        };
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            afterStorage = go;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
                }
            });
        } else go.run();
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] perms, int[] results) {
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (rc == REQ_MIC && pendingPerm != null) {
            if (ok) pendingPerm.grant(pendingPerm.getResources());
            else pendingPerm.deny();
            pendingPerm = null;
        } else if (rc == REQ_HOTSPOT) {
            Runnable r = ok ? afterWifiPerm : deniedWifiPerm;
            afterWifiPerm = null;
            deniedWifiPerm = null;
            if (r != null) ui.post(r);
        } else if (rc == REQ_STORAGE && afterStorage != null) {
            final Runnable r = afterStorage;
            afterStorage = null;
            if (ok) pool.execute(r);
            else toast("Sin permiso de almacenamiento no puedo guardar en Descargas");
        }
    }

    @Override
    public void onBackPressed() {
        moveTaskToBack(true);       // el nodo sigue vivo en segundo plano
    }
}

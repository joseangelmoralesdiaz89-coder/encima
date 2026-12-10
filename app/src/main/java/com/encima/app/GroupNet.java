package com.encima.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.ScanResult;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * Grupos de Wi-Fi sin escribir claves, como en Zapya.
 * Crear: un grupo Wi-Fi Direct con nombre "DIRECT-En-<nombre>" y una clave que solo la app conoce.
 * Unirse: se buscan esas redes y se conecta sola (Android pide un "Conectar" una vez).
 * Si el teléfono no lo permite, se cae a una zona Wi-Fi local normal (se muestran red y clave).
 */
final class GroupNet {
    static final String PREFIX = "DIRECT-En-";
    static final String PASS = "encima-grupo-2026";

    interface Done {
        void onResult(boolean ok, String ssid, String pass, String message);
    }

    interface Found {
        void onGroups(List<String> ssids, String message);
    }

    private static WifiP2pManager p2p;
    private static WifiP2pManager.Channel chan;
    private static boolean p2pOn;
    private static WifiManager.LocalOnlyHotspotReservation reservation;
    private static ConnectivityManager.NetworkCallback netCb;

    private GroupNet() {}

    static synchronized boolean active() {
        return p2pOn || reservation != null;
    }

    private static String clean(String name) {
        String x = name == null ? "" : name.replaceAll("[^A-Za-z0-9]", "");
        if (x.isEmpty()) x = "Grupo";
        return x.length() > 10 ? x.substring(0, 10) : x;
    }

    // ================= crear =================
    static synchronized void start(final Context ctx, String name, final Done done) {
        if (active()) {
            done.onResult(true, "", "", "El grupo ya está activo.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 29) startDirect(ctx, name, done);
        else startLocal(ctx, done);
    }

    private static void startDirect(final Context ctx, String name, final Done done) {
        try {
            p2p = (WifiP2pManager) ctx.getApplicationContext().getSystemService(Context.WIFI_P2P_SERVICE);
            if (p2p == null) {
                startLocal(ctx, done);
                return;
            }
            chan = p2p.initialize(ctx.getApplicationContext(), Looper.getMainLooper(), null);
            final String ssid = PREFIX + clean(name);
            final WifiP2pConfig cfg = new WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(PASS).build();
            p2p.removeGroup(chan, new WifiP2pManager.ActionListener() {        // por si quedó un grupo viejo
                @Override
                public void onSuccess() {
                    create(cfg, ssid, ctx, done);
                }

                @Override
                public void onFailure(int reason) {
                    create(cfg, ssid, ctx, done);
                }
            });
        } catch (RuntimeException e) {
            startLocal(ctx, done);
        }
    }

    private static void create(WifiP2pConfig cfg, final String ssid, final Context ctx, final Done done) {
        try {
            p2p.createGroup(chan, cfg, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    synchronized (GroupNet.class) {
                        p2pOn = true;
                    }
                    done.onResult(true, ssid, PASS, "");
                }

                @Override
                public void onFailure(int reason) {
                    startLocal(ctx, done);                                        // plan B
                }
            });
        } catch (RuntimeException e) {
            startLocal(ctx, done);
        }
    }

    @SuppressWarnings("deprecation")
    private static void startLocal(Context ctx, final Done done) {
        if (Build.VERSION.SDK_INT < 26) {
            done.onResult(false, "", "", "Tu Android es antiguo: enciende la zona Wi-Fi desde Ajustes y los demás se conectan a ella.");
            return;
        }
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm == null) {
            done.onResult(false, "", "", "Este teléfono no tiene Wi-Fi.");
            return;
        }
        try {
            wm.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
                @Override
                public void onStarted(WifiManager.LocalOnlyHotspotReservation r) {
                    synchronized (GroupNet.class) {
                        reservation = r;
                    }
                    String ssid = "", pass = "";
                    try {
                        if (Build.VERSION.SDK_INT >= 30) {
                            SoftApConfiguration c = r.getSoftApConfiguration();
                            ssid = String.valueOf(c.getSsid());
                            pass = String.valueOf(c.getPassphrase());
                        } else {
                            WifiConfiguration c = r.getWifiConfiguration();
                            ssid = String.valueOf(c.SSID).replace("\"", "");
                            pass = String.valueOf(c.preSharedKey).replace("\"", "");
                        }
                    } catch (RuntimeException e) {
                        /* sin datos: se piden en Ajustes */
                    }
                    done.onResult(true, ssid, pass, "");
                }

                @Override
                public void onStopped() {
                    synchronized (GroupNet.class) {
                        reservation = null;
                    }
                }

                @Override
                public void onFailed(int reason) {
                    String m = reason == ERROR_INCOMPATIBLE_MODE
                            ? "Ya tienes la zona Wi-Fi o el Wi-Fi Direct en uso. Apágalo y vuelve a intentar, o usa tu zona Wi-Fi normal."
                            : reason == ERROR_TETHERING_DISALLOWED ? "Este teléfono no permite crear zonas Wi-Fi."
                            : "No se pudo crear el grupo. Activa la ubicación del teléfono y el Wi-Fi, y vuelve a intentar.";
                    done.onResult(false, "", "", m);
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (SecurityException e) {
            done.onResult(false, "", "", "Falta el permiso para crear el grupo.");
        } catch (RuntimeException e) {
            done.onResult(false, "", "", "No se pudo crear el grupo: " + e.getMessage());
        }
    }

    static synchronized void stop(Context ctx) {
        if (p2pOn && p2p != null) {
            try {
                p2p.removeGroup(chan, null);
            } catch (RuntimeException e) {
                /* ya no estaba */
            }
            p2pOn = false;
        }
        if (reservation != null) {
            reservation.close();
            reservation = null;
        }
        leave(ctx);
    }

    // ================= buscar grupos cerca =================
    static void scan(final Context ctx, final Found cb) {
        final WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm == null) {
            cb.onGroups(new ArrayList<String>(), "Este teléfono no tiene Wi-Fi.");
            return;
        }
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] fin = {false};
        final BroadcastReceiver[] rcv = new BroadcastReceiver[1];
        final Runnable finish = new Runnable() {
            @Override
            public void run() {
                if (fin[0]) return;
                fin[0] = true;
                try {
                    ctx.unregisterReceiver(rcv[0]);
                } catch (RuntimeException e) {
                    /* ya estaba suelto */
                }
                List<String> out = new ArrayList<>();
                String msg = "";
                try {
                    for (ScanResult r : wm.getScanResults()) {
                        String s = r.SSID;
                        if (s != null && s.startsWith(PREFIX) && !out.contains(s)) out.add(s);
                    }
                } catch (SecurityException e) {
                    msg = "Falta el permiso de Wi-Fi cercano.";
                }
                cb.onGroups(out, msg);
            }
        };
        rcv[0] = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                finish.run();
            }
        };
        try {
            ctx.registerReceiver(rcv[0], new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
            wm.startScan();
        } catch (RuntimeException e) {
            /* se usan los resultados que ya haya */
        }
        h.postDelayed(finish, 5000);
    }

    // ================= unirse sin clave =================
    static void join(final Context ctx, final String ssid, final Done cb) {
        if (Build.VERSION.SDK_INT < 29) {
            cb.onResult(false, ssid, PASS, "En tu Android conéctate desde Ajustes → Wi-Fi a «" + ssid + "».");
            return;
        }
        try {
            final ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            WifiNetworkSpecifier spec = new WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(PASS).build();
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(spec).build();
            leave(ctx);
            netCb = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network n) {
                    cm.bindProcessToNetwork(n);                    // nuestros sockets salen por esa red
                    cb.onResult(true, ssid, "", "");
                }

                @Override
                public void onUnavailable() {
                    cb.onResult(false, ssid, "", "No se pudo conectar. ¿Tocaste «Conectar» en el aviso del sistema?");
                }

                @Override
                public void onLost(Network n) {
                    cm.bindProcessToNetwork(null);
                }
            };
            cm.requestNetwork(req, netCb, new Handler(Looper.getMainLooper()), 30000);
        } catch (RuntimeException e) {
            cb.onResult(false, ssid, "", "No pude conectarme: " + e.getMessage());
        }
    }

    static synchronized void leave(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.bindProcessToNetwork(null);
                if (netCb != null) cm.unregisterNetworkCallback(netCb);
            }
        } catch (RuntimeException e) {
            /* ya estaba suelto */
        }
        netCb = null;
    }
}

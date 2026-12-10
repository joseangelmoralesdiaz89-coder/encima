package com.encima.app;

import android.content.Context;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/** "Crear grupo": enciende una zona Wi-Fi local (sin internet) para que los demás se conecten, como en Zapya. */
final class GroupHotspot {
    interface Done {
        void onResult(boolean ok, String ssid, String pass, String message);
    }

    private static WifiManager.LocalOnlyHotspotReservation reservation;

    private GroupHotspot() {}

    static boolean active() {
        return reservation != null;
    }

    @SuppressWarnings("deprecation")
    static synchronized void start(Context ctx, final Done done) {
        if (Build.VERSION.SDK_INT < 26) {
            done.onResult(false, "", "", "Tu Android es antiguo: enciende la zona Wi-Fi desde Ajustes y los demás se conectan a ella.");
            return;
        }
        if (reservation != null) {
            done.onResult(true, "", "", "El grupo ya está activo.");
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
                    synchronized (GroupHotspot.class) {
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
                        /* sin datos: la pantalla los pide en Ajustes */
                    }
                    done.onResult(true, ssid, pass, "");
                }

                @Override
                public void onStopped() {
                    synchronized (GroupHotspot.class) {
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

    static synchronized void stop() {
        if (reservation != null) {
            reservation.close();
            reservation = null;
        }
    }
}

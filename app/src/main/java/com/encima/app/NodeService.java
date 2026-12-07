package com.encima.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import com.encima.core.Core;

import java.io.File;

/** Mantiene vivo el nodo (servidor cifrado, relevo y jugadas) aunque cierres la pantalla. */
public class NodeService extends Service {
    static volatile Core core;
    static volatile String error;
    private boolean started = false;
    private WifiManager.MulticastLock lock;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("encima_node", "Encima activa", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "encima_node") : new Notification.Builder(this);
        Notification n = nb.setContentTitle("Encima está activa").setContentText("Lista para recibir y pasar por encima")
                .setSmallIcon(R.drawable.ic_stat).setContentIntent(pi).setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(1, n);
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            lock = wm.createMulticastLock("encima");
            lock.setReferenceCounted(false);
            lock.acquire();          // para oír las balizas de los vecinos
        }
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        if (!started) {
            started = true;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Core c = new Core(new File(getFilesDir(), "encima"), new AndroidHost(NodeService.this));
                        c.start(8080);
                        core = c;
                    } catch (Throwable t) {
                        Log.e("Encima", "el nodo no arrancó", t);
                        error = String.valueOf(t);
                        started = false;
                    }
                }
            }, "encima-boot").start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (lock != null && lock.isHeld()) lock.release();
        super.onDestroy();
    }
}

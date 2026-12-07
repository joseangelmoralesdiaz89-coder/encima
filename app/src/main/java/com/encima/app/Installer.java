package com.encima.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Instala .apk y bundles (.apks/.xapk/.apkm) con el instalador de sesiones de Android: sin permisos raros ni librerías. */
final class Installer {
    private Installer() {}

    /** @return null si arrancó la instalación, o un mensaje para el usuario. */
    static String install(Context ctx, File f) throws IOException {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return "Permite instalar apps desde Encima y vuelve a tocar Instalar";
        }
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int id = pi.createSession(p);
        PackageInstaller.Session s = pi.openSession(id);
        try {
            if (f.getName().toLowerCase().endsWith(".apk")) {
                try (InputStream in = new FileInputStream(f)) {
                    write(s, "base.apk", in, f.length());
                }
            } else {
                int n = 0;
                try (ZipFile z = new ZipFile(f)) {
                    Enumeration<? extends java.util.zip.ZipEntry> en = z.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        if (!e.getName().toLowerCase().endsWith(".apk")) continue;
                        try (InputStream in = z.getInputStream(e)) {
                            write(s, "p" + (n++) + ".apk", in, e.getSize());
                        }
                    }
                }
                if (n == 0) throw new IOException("el bundle no trae APKs");
            }
            Intent cb = new Intent(ctx, InstallReceiver.class);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(ctx, id, cb, fl).getIntentSender());
            return null;
        } catch (IOException | RuntimeException e) {
            s.abandon();
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        } finally {
            s.close();
        }
    }

    private static void write(PackageInstaller.Session s, String name, InputStream in, long len) throws IOException {
        try (OutputStream o = s.openWrite(name, 0, len)) {
            byte[] b = new byte[65536];
            int k;
            while ((k = in.read(b)) > 0) o.write(b, 0, k);
            s.fsync(o);
        }
    }
}

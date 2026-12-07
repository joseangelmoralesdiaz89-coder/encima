package com.encima.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Copia un archivo recibido a Descargas/Encima (MediaStore en Android 10+, carpeta pública antes). */
final class Saver {
    private Saver() {}

    @SuppressWarnings("deprecation")
    static void save(Context ctx, File f) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Encima");
            Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new IOException("no pude crear el archivo en Descargas");
            try (InputStream in = new FileInputStream(f); OutputStream o = cr.openOutputStream(u)) {
                if (o == null) throw new IOException("no pude escribir en Descargas");
                copy(in, o);
            }
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Encima");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no pude crear Descargas/Encima");
            try (InputStream in = new FileInputStream(f); OutputStream o = new FileOutputStream(new File(dir, f.getName()))) {
                copy(in, o);
            }
        }
    }

    private static void copy(InputStream in, OutputStream o) throws IOException {
        byte[] b = new byte[65536];
        int k;
        while ((k = in.read(b)) > 0) o.write(b, 0, k);
    }
}

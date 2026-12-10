package com.encima.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Deja que otras apps (galería, visor de PDF, reproductor) abran un archivo recibido, sin copiarlo. */
public class FileProv extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    private File file(Uri u) throws FileNotFoundException {
        String n = u.getLastPathSegment();
        File dir = new File(getContext().getFilesDir(), "encima/shared");
        if (n == null) throw new FileNotFoundException();
        File f = new File(dir, n);
        try {
            if (!f.getCanonicalPath().startsWith(dir.getCanonicalPath() + File.separator)) throw new FileNotFoundException("fuera de la carpeta");
        } catch (IOException e) {
            throw new FileNotFoundException();
        }
        if (!f.isFile()) throw new FileNotFoundException();
        return f;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        try {
            File f = file(u);
            MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[]{f.getName(), f.length()});
            return c;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override
    public String getType(Uri u) {
        String n = u.getLastPathSegment();
        int i = n == null ? -1 : n.lastIndexOf('.');
        String t = i < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(i + 1).toLowerCase());
        return t == null ? "application/octet-stream" : t;
    }

    @Override
    public Uri insert(Uri u, ContentValues v) {
        return null;
    }

    @Override
    public int delete(Uri u, String s, String[] a) {
        return 0;
    }

    @Override
    public int update(Uri u, ContentValues v, String s, String[] a) {
        return 0;
    }
}

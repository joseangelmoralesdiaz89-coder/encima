package com.encima.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;

import com.encima.core.Crypto;
import com.encima.core.Host;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Enumeration;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lo que el núcleo pide al sistema: ABIs, apps instaladas, notificaciones. */
final class AndroidHost implements Host {
    private final Context ctx;

    AndroidHost(Context c) {
        ctx = c.getApplicationContext();
    }

    @Override
    public List<String> abis() {
        return Arrays.asList(Build.SUPPORTED_ABIS);
    }

    @Override
    public int sdk() {
        return Build.VERSION.SDK_INT;
    }

    @Override
    @SuppressWarnings("deprecation")
    public Map<String, Object> installed(String pkg) {
        Map<String, Object> r = new HashMap<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            PackageInfo pi = pm.getPackageInfo(pkg, flags);
            r.put("versionCode", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : (long) pi.versionCode);
            Signature[] sigs = null;
            if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) sigs = pi.signingInfo.getApkContentsSigners();
            else if (Build.VERSION.SDK_INT < 28) sigs = pi.signatures;
            if (sigs != null && sigs.length > 0) r.put("sha256", Crypto.hex(Crypto.sha256(sigs[0].toByteArray())));
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            r.clear();      // no instalada
        }
        return r;
    }

    @Override
    public void notify(String title, String text) {
        Notifier.notify(ctx, title, text);
    }

    @Override
    public void vibrate(int ms) {
        Notifier.vibrate(ctx, ms);
    }

    @Override
    @SuppressWarnings("deprecation")
    public List<Map<String, Object>> apps() {
        PackageManager pm = ctx.getPackageManager();
        List<Map<String, Object>> out = new ArrayList<>();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            try {
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("package", ai.packageName);
                m.put("name", String.valueOf(pm.getApplicationLabel(ai)));
                m.put("version", pi.versionName == null ? "" : pi.versionName);
                m.put("size", new File(ai.sourceDir).length());
                m.put("splits", ai.splitSourceDirs == null ? 0 : ai.splitSourceDirs.length);
                out.add(m);
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                /* la app desapareció mientras listábamos */
            }
        }
        Collections.sort(out, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                return String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name")));
            }
        });
        return out;
    }

    @Override
    public List<File> appApks(String pkg) {
        List<File> out = new ArrayList<>();
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(pkg, 0);
            out.add(new File(ai.sourceDir));
            if (ai.splitSourceDirs != null) for (String s : ai.splitSourceDirs) out.add(new File(s));
        } catch (PackageManager.NameNotFoundException e) {
            /* vacío */
        }
        return out;
    }

    @Override
    public String appLabel(String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    @Override
    public String appVersion(String pkg) {
        try {
            String v = ctx.getPackageManager().getPackageInfo(pkg, 0).versionName;
            return v == null ? "" : v;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    @Override
    public boolean isAndroid() {
        return true;
    }

    @Override
    public boolean uiVisible() {
        return MainActivity.visible;
    }

    private final Map<String, Map<String, Object>> detail = new HashMap<>();
    private final Map<String, String> icons = new HashMap<>();
    private static final Pattern ABI_SPLIT = Pattern.compile("config\\.(arm64_v8a|armeabi_v7a|x86_64|x86|armeabi)");

    @Override
    @SuppressWarnings("deprecation")
    public synchronized List<Map<String, Object>> appsDetailed() {
        PackageManager pm = ctx.getPackageManager();
        List<Map<String, Object>> out = new ArrayList<>();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            try {
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                File base = new File(ai.sourceDir);
                String key = ai.packageName + "|" + base.lastModified() + "|" + base.length();
                Map<String, Object> m = detail.get(key);
                if (m == null) {
                    PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                    Map<String, Object> inst = installed(ai.packageName);
                    TreeSet<String> abis = new TreeSet<>();
                    long size = base.length();
                    try (ZipFile z = new ZipFile(base)) {
                        Enumeration<? extends ZipEntry> en = z.entries();
                        while (en.hasMoreElements()) {
                            String n = en.nextElement().getName();
                            if (n.startsWith("lib/") && n.indexOf('/', 4) > 0) abis.add(n.substring(4, n.indexOf('/', 4)));
                        }
                    } catch (IOException e) {
                        /* sin lista de ABIs: se tratará como universal */
                    }
                    if (ai.splitSourceDirs != null) {
                        for (String s : ai.splitSourceDirs) {
                            File sf = new File(s);
                            size += sf.length();
                            Matcher mt = ABI_SPLIT.matcher(sf.getName());
                            if (mt.find()) abis.add(mt.group(1).replace('_', '-'));
                        }
                    }
                    m = new LinkedHashMap<>();
                    m.put("package", ai.packageName);
                    m.put("name", String.valueOf(pm.getApplicationLabel(ai)));
                    m.put("version", pi.versionName == null ? "" : pi.versionName);
                    m.put("versionCode", inst.containsKey("versionCode") ? inst.get("versionCode") : (Object) (long) pi.versionCode);
                    m.put("size", size);
                    m.put("splits", ai.splitSourceDirs == null ? 0 : ai.splitSourceDirs.length);
                    m.put("minSdk", ai.minSdkVersion);
                    m.put("targetSdk", ai.targetSdkVersion);
                    m.put("abis", new ArrayList<Object>(abis));
                    m.put("sha256", inst.containsKey("sha256") ? inst.get("sha256") : "");
                    detail.put(key, m);
                }
                out.add(m);
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                /* la app desapareció mientras listábamos */
            }
        }
        Collections.sort(out, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                return String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name")));
            }
        });
        return out;
    }

    @Override
    public synchronized String icon(String pkg) {
        String c = icons.get(pkg);
        if (c != null) return c;
        try {
            Drawable d = ctx.getPackageManager().getApplicationIcon(pkg);
            Bitmap b = Bitmap.createBitmap(56, 56, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, 56, 56);
            d.draw(new Canvas(b));
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
            b.recycle();
            c = "data:image/png;base64," + Crypto.b64(o.toByteArray());
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            c = "";
        }
        icons.put(pkg, c);
        return c;
    }
}

package com.encima.core;

import java.io.File;
import java.util.List;
import java.util.Map;

/** Lo que el núcleo necesita del sistema. Android lo implementa de verdad; las pruebas usan uno falso. */
public interface Host {
    List<String> abis();

    int sdk();

    /** {versionCode, sha256} de una app instalada, o vacío. */
    Map<String, Object> installed(String pkg);

    void notify(String title, String text);

    void vibrate(int ms);

    /** Apps del usuario: [{package,name,version,versionCode,size,splits}] */
    List<Map<String, Object>> apps();

    /** base.apk + splits de una app instalada. */
    List<File> appApks(String pkg);

    String appLabel(String pkg);

    String appVersion(String pkg);

    boolean isAndroid();
}

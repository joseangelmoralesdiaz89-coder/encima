#!/usr/bin/env bash
# Pruebas: cifrado, relevo, grupos, archivos, apps del vecino, inspector, jugadas y pantalla. Uso: bash test/run.sh
set -e
cd "$(dirname "$0")/.."
python3 test/make_fixtures.py
rm -rf /tmp/enc-out && mkdir /tmp/enc-out
if command -v javac >/dev/null; then JAVAC=javac; else JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"; fi
$JAVAC -encoding UTF-8 -d /tmp/enc-out app/src/main/java/com/encima/core/*.java test/T1.java test/T2.java test/T4.java test/T5.java test/T6.java
java -Dfile.encoding=UTF-8 -cp /tmp/enc-out T1
java -Dfile.encoding=UTF-8 -cp /tmp/enc-out T2
java -Dfile.encoding=UTF-8 -cp /tmp/enc-out T4
java -Dfile.encoding=UTF-8 -cp /tmp/enc-out T6
if command -v node >/dev/null; then
  java -Dfile.encoding=UTF-8 -cp /tmp/enc-out T5
  node test/ui.js
fi

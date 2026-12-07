#!/data/data/com.termux/files/usr/bin/bash
# Espera a que GitHub termine de compilar y baja la APK a Descargas. Sin tokens (el repo debe ser público).
REPO=joseangelmoralesdiaz89-coder/encima
OUT=~/storage/downloads/encima.apk
echo "Esperando la compilación (puede tardar 3-6 min)..."
for i in $(seq 1 60); do
  R=$(curl -s "https://api.github.com/repos/$REPO/actions/runs?per_page=1")
  S=$(echo "$R" | python3 -c "import sys,json;r=json.load(sys.stdin).get('workflow_runs',[{}])[0];print(r.get('status','?'),r.get('conclusion') or '-')" 2>/dev/null)
  echo "  estado: $S"
  case "$S" in
    "completed success") break;;
    "completed "*) echo "La compilación falló. Mira el log en: https://github.com/$REPO/actions"; exit 1;;
  esac
  sleep 15
done
curl -fL -o "$OUT" "https://github.com/$REPO/releases/latest/download/encima.apk" && echo "Listo: $OUT (ábrela desde Descargas para instalar)"

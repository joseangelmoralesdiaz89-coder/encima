#!/data/data/com.termux/files/usr/bin/bash
# Espera a que GitHub compile TU última subida y baja la APK a Descargas. Sin tokens (el repo es público).
cd "$(dirname "$0")"
REPO=joseangelmoralesdiaz89-coder/encima
OUT=~/storage/downloads/encima.apk
SHA=$(git rev-parse HEAD)
echo "Esperando la compilación de $SHA (3-6 min)..."
for i in $(seq 1 80); do
  S=$(curl -s "https://api.github.com/repos/$REPO/actions/runs?head_sha=$SHA&per_page=1" | python3 -c "import sys,json;d=json.load(sys.stdin).get('workflow_runs',[]);r=d[0] if d else {};print(r.get('status','sin-iniciar'),r.get('conclusion') or '-')" 2>/dev/null)
  echo "  estado: $S"
  case "$S" in
    "completed success") break;;
    "completed "*) echo "La compilación falló. Abre: https://github.com/$REPO/actions y pásame una captura del paso en rojo."; exit 1;;
  esac
  sleep 15
done
curl -fL -o "$OUT" "https://github.com/$REPO/releases/latest/download/encima.apk" && echo "Listo: $OUT (ábrela desde Descargas para instalar)"

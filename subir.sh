#!/data/data/com.termux/files/usr/bin/bash
# Sube todo a GitHub (SSH) y dispara la compilación. Uso: bash subir.sh "mensaje"
set -e
cd "$(dirname "$0")"
[ -d .git ] || git init -b main
git remote get-url origin >/dev/null 2>&1 || git remote add origin git@github.com:joseangelmoralesdiaz89-coder/encima.git
git add -A
git commit -m "${1:-Encima}" || true
git push -u origin main
echo "Subido. Ahora: bash bajar-apk.sh"

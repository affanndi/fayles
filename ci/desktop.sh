#!/usr/bin/env bash
# Membangun Fayles PC (Windows) di GitHub Actions: jar → jpackage (installer .exe + versi portable .zip).
# Hasilnya dirilis dengan tag pc-v1.N (tidak menggeser rilis APK sebagai "terbaru").
set -euo pipefail

VER="1.${FAYLES_BUILD:-1}"
ARGS=(-PfaylesRepo="${FAYLES_REPO:-}")
if [ -n "${FAYLES_ACCOUNT_API:-}" ]; then ARGS+=(-PfaylesAccountApi="$FAYLES_ACCOUNT_API"); fi
if [ -n "${FAYLES_APP_SECRET:-}" ]; then
  KEY=$(python -c "import base64,os;s=os.environ['FAYLES_APP_SECRET'].encode();m=b'fayles-affandi-ahnaf-bahtiar';print(base64.b64encode(bytes(c^m[i%len(m)] for i,c in enumerate(s))).decode())" 2>/dev/null || python3 -c "import base64,os;s=os.environ['FAYLES_APP_SECRET'].encode();m=b'fayles-affandi-ahnaf-bahtiar';print(base64.b64encode(bytes(c^m[i%len(m)] for i,c in enumerate(s))).decode())")
  ARGS+=(-PfaylesAppKey="$KEY")
fi

echo "== Build jar"
gradle -p desktop bundle --no-daemon --stacktrace "${ARGS[@]}"
ls -la desktop/build/bundle

mkdir -p dist out
COMMON=(--name Fayles --app-version "$VER" --vendor "Affandi Ahnaf Bahtiar"
  --copyright "© Affandi Ahnaf Bahtiar" --description "Fayles - musik tanpa iklan"
  --input desktop/build/bundle --main-jar fayles.jar --main-class app.fayles.DesktopMain
  --icon desktop/fayles.ico --java-options "-Xmx512m" --java-options "-Dfile.encoding=UTF-8" --java-options "-Dfayles.ver=$VER")

echo "== Versi portable"
jpackage --type app-image --dest out "${COMMON[@]}"
(cd out && powershell -NoProfile -Command "Compress-Archive -Path 'Fayles' -DestinationPath '../dist/Fayles-PC-Portable-$VER.zip' -Force")

echo "== Installer"
if jpackage --type exe --dest dist "${COMMON[@]}" --win-menu --win-menu-group Fayles --win-shortcut --win-per-user-install --win-dir-chooser --win-upgrade-uuid 6b1e2a5c-7f3d-4c1a-9e8b-fa71e5000001; then
  for f in dist/*.exe; do mv "$f" "dist/Fayles-PC-Setup-$VER.exe"; break; done
else
  echo "peringatan: installer .exe gagal dibuat (WiX tidak tersedia), versi portable tetap dirilis"
fi
ls -la dist

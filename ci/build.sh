#!/usr/bin/env bash
# Dipanggil oleh .github/workflows/build.yml. Semua langkah build ada di sini.
set -euo pipefail

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
echo "== Android SDK: $ANDROID_HOME"
ls "$ANDROID_HOME" || true
SDKM="$(ls "$ANDROID_HOME"/cmdline-tools/*/bin/sdkmanager 2>/dev/null | head -1 || true)"
if [ -n "$SDKM" ]; then
  yes | "$SDKM" --licenses >/dev/null 2>&1 || true
  "$SDKM" "platforms;android-35" "build-tools;35.0.0" >/dev/null 2>&1 || echo "peringatan: sdkmanager gagal, Gradle akan mencoba sendiri"
fi

echo "== Kunci tanda tangan"
if [ -f app/fayles.jks.b64 ]; then
  base64 -d app/fayles.jks.b64 > app/fayles.jks
else
  keytool -genkeypair -keystore app/fayles.jks -storepass fayles123 -keypass fayles123 -alias fayles \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Fayles, O=Fayles, C=ID"
  base64 -w0 app/fayles.jks > app/fayles.jks.b64
  git config user.name "fayles-bot"
  git config user.email "41898282+github-actions[bot]@users.noreply.github.com"
  git add app/fayles.jks.b64
  git commit -m "Tambah kunci tanda tangan [skip ci]"
  git push || echo "peringatan: kunci belum tersimpan di repo"
fi

echo "== Build"
gradle assembleRelease --no-daemon --stacktrace \
  -PfaylesRepo="${FAYLES_REPO:-}" -PfaylesBuild="${FAYLES_BUILD:-1}"
ls -la app/build/outputs/apk/release/

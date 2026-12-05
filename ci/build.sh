#!/usr/bin/env bash
# Dipanggil oleh .github/workflows/build.yml. Semua langkah build ada di sini.
# Rahasia (kunci tanda tangan, alamat server akun, kunci aplikasi) dibaca dari GitHub Secrets,
# tidak pernah disimpan di repo.
set -euo pipefail

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
echo "== Android SDK: $ANDROID_HOME"
SDKM="$(ls "$ANDROID_HOME"/cmdline-tools/*/bin/sdkmanager 2>/dev/null | head -1 || true)"
if [ -n "$SDKM" ]; then
  yes | "$SDKM" --licenses >/dev/null 2>&1 || true
  "$SDKM" "platforms;android-35" "build-tools;35.0.0" >/dev/null 2>&1 || echo "peringatan: sdkmanager gagal, Gradle akan mencoba sendiri"
fi

ARGS=(-PfaylesRepo="${FAYLES_REPO:-}" -PfaylesBuild="${FAYLES_BUILD:-1}")

echo "== Kunci tanda tangan"
if [ -n "${FAYLES_KEYSTORE_B64:-}" ] && [ -n "${FAYLES_KEY_PASS:-}" ]; then
  echo "$FAYLES_KEYSTORE_B64" | base64 -d > app/release.jks
  ARGS+=(-PfaylesStore=release.jks -PfaylesStorePass="$FAYLES_KEY_PASS")
  echo "memakai kunci dari GitHub Secrets"
elif [ -f app/fayles.jks.b64 ]; then
  base64 -d app/fayles.jks.b64 > app/fayles.jks
  echo "peringatan: memakai kunci sementara dari repo (pasang secret FAYLES_KEYSTORE_B64)"
else
  keytool -genkeypair -keystore app/fayles.jks -storepass fayles123 -keypass fayles123 -alias fayles \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Fayles, O=Fayles, C=ID"
fi

echo "== Server akun"
if [ -n "${FAYLES_ACCOUNT_API:-}" ]; then ARGS+=(-PfaylesAccountApi="$FAYLES_ACCOUNT_API"); echo "alamat server akun terpasang"; fi
if [ -n "${FAYLES_APP_SECRET:-}" ]; then
  KEY=$(python3 -c "import base64,os;s=os.environ['FAYLES_APP_SECRET'].encode();m=b'fayles-affandi-ahnaf-bahtiar';print(base64.b64encode(bytes(c^m[i%len(m)] for i,c in enumerate(s))).decode())")
  ARGS+=(-PfaylesAppKey="$KEY"); echo "kunci aplikasi terpasang"
fi

echo "== Build"
gradle assembleRelease --no-daemon --stacktrace "${ARGS[@]}"
ls -la app/build/outputs/apk/release/

echo "== Verifikasi tanda tangan (info publik sertifikat)"
APKSIGNER="$(ls "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1 || true)"
APK="$(ls app/build/outputs/apk/release/*.apk | head -1)"
if [ -n "$APKSIGNER" ]; then
  "$APKSIGNER" verify --verbose --print-certs --min-sdk-version 21 "$APK" | grep -E "Verified using|Signer #1 certificate (DN|SHA-256)" || true
fi

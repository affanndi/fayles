# Fayles untuk Android

Pemutar YouTube Music bergaya *liquid glass*. Memakai API yang sama dengan Auvalys:
- **YouTube Music InnerTube (`WEB_REMIX`)** untuk beranda, cari, saran, album/playlist, dan radio
- **Klien pemutar `ANDROID_VR` / `IOS`** untuk audio
- **LRCLIB** untuk lirik tersinkron

Semua berjalan di dalam HP; tidak perlu server atau komputer yang menyala.

## Cara mendapatkan APK (tanpa install apa pun di komputer)

1. Buat akun di github.com kalau belum punya, lalu buat repository baru bernama `fayles` (boleh Private).
2. Unggah **seluruh isi** folder ini ke repo itu, termasuk folder `.github`.
   - Lewat web: buka repo → **Add file → Upload files** → seret semua isi folder.
   - Folder `.github` tersembunyi di beberapa komputer (macOS: tekan Cmd+Shift+. di Finder untuk menampilkannya).
   - Atau lewat terminal:
     ```bash
     git init && git add . && git commit -m "Fayles"
     git branch -M main
     git remote add origin https://github.com/USERNAMEMU/fayles.git
     git push -u origin main
     ```
3. Buka tab **Actions** di repo. Workflow **Build APK** berjalan otomatis (sekitar 3–5 menit).
4. Setelah selesai (centang hijau), buka **Releases** di halaman repo → unduh `Fayles-1.0.X-release.apk`.
5. Buka file APK di HP → izinkan "Instal dari sumber ini" → **Instal**.

Kalau repo-nya Private, unduh APK selagi masuk ke akun GitHub-mu. Fitur cek versi baru di aplikasi hanya bekerja kalau repo-nya Public.

## Tetap mengikuti perubahan API

- **Setiap aplikasi dibuka**, Fayles membaca versi klien terbaru langsung dari music.youtube.com (cara yang sama dengan Auvalys).
- **Setiap hari**, workflow *Update API YouTube Music* memperbarui `config.json` di repo. Aplikasi membaca file ini saat dibuka, jadi perubahan langsung terpakai tanpa APK baru.
- Kalau YouTube mengganti persyaratan pemutar (lagu tidak mau diputar), cukup edit bagian `playerClients` di `config.json` lewat web GitHub. Semua HP yang memakai Fayles ikut memakai nilai baru.
- Setiap kali kamu mengubah kode dan push, APK baru terbit di Releases, dan aplikasi menawarkan unduhan versi baru (dicek sekali sehari).

## Build di Android Studio (opsional)

Jalankan `base64 -d app/fayles.jks.b64 > app/fayles.jks`, lalu buka folder ini di Android Studio → **Build → Build APK(s)**.

## Fitur

Beranda, pencarian dengan saran, album/playlist, radio otomatis, lirik tersinkron (ketuk baris untuk melompat), muat file `.lrc`, warna mengikuti sampul, acak/ulangi, antrean, disukai, riwayat, putar file lokal, terus berputar di latar belakang dengan kontrol di notifikasi, tombol kembali yang menutup layar pemutar dulu.

## Catatan

- Kunci tanda tangan (`app/fayles.jks.b64`, kata sandi `fayles123`) disertakan supaya setiap APK baru bisa memperbarui aplikasi lama tanpa uninstall. Ganti dengan kunci sendiri kalau aplikasi ini mau dibagikan ke publik.
- Ini API tidak resmi. Gunakan untuk pemakaian pribadi dan hormati ketentuan layanan YouTube.

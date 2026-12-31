# Pemulihan shell dan build lokal v1.1.0

Catatan build lokal 2026-12-31. Belum dipublish ke GitHub.

## Sumber APK

- `BLACKSOULS-v1.0.0-arm64.apk` di folder Download HP dan APK terpasang
  `id.portify.blacksouls` (versionCode 1, versionName 1.0.0) ternyata
  identik byte-for-byte: 32.580.782 byte,
  SHA-256 `9694b4a195547e660ee04960c3aa22135fd5c743f3c5d38e73541b811014071f`.
- Signature asli: CN=Portify Local, sertifikat SHA-256
  `08474c392f102b13b2eb5a71bcb2631a5545a19900870f4da2c37d5ff9fccf24`.
  Keystore aslinya tidak ditemukan di Evox-1, jadi build lokal v1.1.0
  ditandatangani debug key dan **tidak bisa install menimpa** v1.0.0.
  Untuk rilis: temukan keystore Portify Local, atau terima uninstall +
  install ulang (data internal app hilang; game di `/sdcard/mkxp-z` dan
  save di folder game eksternal tidak ikut hilang).

## Struktur shell hasil decompile

- Kelas `com.hatkid.mkxpz.*`: `launcher.LauncherActivity` (UI programatik,
  drawer, import SAF folder/ZIP, menu game), `MainActivity` (proses
  `:game`, runtime mkxp-z), `filemanager.FileManagerActivity`,
  `analyzer.GameAnalyzer`/`RgssArchive`/`RubyMarshal`, `AppPaths`
  (internal `files/games`, tradisional `/sdcard/mkxp-z`),
  `provider.FilesProvider`.
- Izin INTERNET sudah ada di manifest asli.
- Launcher auto-launch game "BLACK SOULS" setiap `onResume`. Build v1.1.0
  menahan auto-launch sampai file state patch
  (`.blacksouls-id-patch.json`) ada di folder game, supaya user bisa
  import dan membuka layar patch dari drawer dulu. Setelah patch
  terpasang, perilaku auto-launch kembali seperti semula.

## Yang ditambahkan di v1.1.0

- `id.portify.blacksouls.patch.PatchActivity` — layar "Patch Bahasa
  Indonesia": status game/patch/backup, URL patch yang dapat dikonfigurasi
  (default placeholder GitHub Releases, tersimpan di SharedPreferences),
  tombol Download Patch Bahasa Indonesia, Hapus Patch (rollback), dan
  Periksa Ulang.
- `PatchEngine` — download HTTPS (redirect hanya ke HTTPS, batas 16 MB),
  verifikasi sidecar `.sha256` bila diterbitkan, validasi manifest dan
  path zip (anti zip-slip), verifikasi hash arsip original yang didukung,
  apply RGSSAD v3 deterministik mengikuti TOC manifest, verifikasi hash
  hasil sebelum mengganti arsip, backup original sekali
  (`Game.rgss3a.orig.bak`, tidak pernah ditimpa), ganti file atomik,
  state versi patch, dan rollback terverifikasi. Update patch diterapkan
  ulang dari backup original, bukan ditumpuk.
- Item drawer "Patch Bahasa Indonesia" dan guard auto-launch di atas,
  disisipkan ke smali launcher hasil apktool; modul patch dikompilasi
  terpisah dan dimasukkan sebagai `classes2.dex`.

## Verifikasi lokal

- APK v1.1.0 (versionCode 2): zipalign lulus, signature terverifikasi,
  berisi `classes.dex` + `classes2.dex`, tanpa data game
  (`.rgss3a`/`.rvdata2` tidak ada).
- `tools/apply_patch.py` terhadap arsip pristine + paket patch exact
  menghasilkan arsip byte-identical dengan hasil terjemahan
  (147.959.696 byte, SHA-256 `2069bf49…79ae`).
- Belum diuji install di HP (signature berbeda dari v1.0.0) dan belum
  diuji download dari GitHub Releases sungguhan (repo belum dibuat).

## Keputusan yang masih perlu maintainer

1. Nama repo GitHub final dan URL rilis patch (default di kode masih
   placeholder `Botchan-21/black-souls-android`).
2. Keystore rilis: temukan key Portify Local atau buat key baru dan
   terima install ulang bersih.
3. Format patch publik: paket saat ini berisi 115 file `.rvdata2` hasil
   modifikasi (karya turunan data game). Format string-saja lebih bersih
   untuk publik tetapi butuh injeksi marshal di shell.
4. Source fork mkxp-z/Android untuk memenuhi GPL: pin commit upstream,
   vendor teks lisensi, lengkapi NOTICE.
5. Tanda tangan manifest patch (Ed25519) selain sidecar SHA-256, bila
   ingin jaminan keaslian rilis, bukan hanya integritas unduhan.

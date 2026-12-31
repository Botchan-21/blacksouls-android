# Checklist Rilis — Black Souls Shell + Patch ID

Centang semua sebelum mengunggah apa pun. Urutan: patch dulu terverifikasi,
baru APK, baru publikasi.

## Patch (`black-souls-id`)

- [ ] Dibuat dari arsip pristine + arsip hasil final dengan
      `tools/make_patch.py`; bukan dirakit manual.
- [ ] Manifest cocok dengan batas versi di README: `source_size`
      147915689, `source_sha256`
      `4624c8a4b3410517f7790e6e1df5e072da24adb1d5787843854b953253978a01`,
      `result_size` 147959696, `result_sha256`
      `2069bf49568c7e81880c8af01db01a0515429b3750145566cdc40231635879ae`,
      `seed` 18584, `toc` 824 entri, `files` 115 file `Data/*.rvdata2`.
- [ ] `tools/apply_patch.py` pada salinan pristine menghasilkan hash hasil
      persis di atas; sumber yang salah hash ditolak; rollback dari backup
      mengembalikan hash pristine.
- [ ] SHA-256 zip patch diterbitkan di samping zip (file `.sha256`).
- [ ] Catatan rilis menyebut terjemahan **tidak 100%** (sebagian teks
      sengaja tetap Inggris) dan patch hanya untuk arsip sumber persis itu.
- [ ] Zip patch tidak ter-commit ke repo (artefak rilis terpisah).

## APK shell (`id.portify.blacksouls` v1.0.0)

- [ ] `versionName`/`versionCode` sesuai rilis; application ID
      `id.portify.blacksouls`; hanya `arm64-v8a` (atau daftar ABI dinyatakan
      eksplisit di catatan rilis).
- [ ] Commit mkxp-z yang dipin dicatat di `NOTICE`; daftar komponen pihak
      ketiga cocok dengan biner final, teks lisensi upstream disertakan.
- [ ] Kewajiban GPLv3 biner gabungan dipenuhi: sumber lengkap yang
      bersesuaian (shell + mkxp-z terpin + skrip build) tersedia bagi
      penerima APK.
- [ ] Keystore dan kredensial penandatanganan di luar repo; tidak ada
      `local.properties`/`key.properties` ter-commit.
- [ ] APK tidak mengandung data game: periksa isi APK (tidak ada
      `.rgss3a`/`.rvdata2`/aset game) sebelum unggah.

## Verifikasi perangkat (arm64)

- [ ] Instal bersih; impor game lewat SAF **folder** berhasil.
- [ ] Instal bersih; impor game lewat SAF **ZIP** berhasil.
- [ ] Terapkan patch dari zip unduhan; hash hasil terverifikasi; game mulai
      dan teks Indonesia tampil.
- [ ] Patch dengan arsip sumber yang salah ditolak tanpa merusak arsip.
- [ ] Rollback memulihkan arsip asli (hash pristine) dan game tetap mulai.
- [ ] Simpan/muat save setelah patch dan setelah rollback.
- [ ] Catat perangkat + versi Android yang diuji di catatan rilis; jangan
      mengklaim perangkat yang tidak diuji.

## Repo & publikasi

- [ ] `git status` bersih; `git ls-files` tidak memuat data game, zip patch,
      APK/AAB, keystore, atau file `.rvdata2`/`.rgss3a` apa pun.
- [ ] README, `LICENSE`, `NOTICE`, `docs/PATCH_FORMAT.md` mutakhir dengan
      versi yang dirilis.
- [ ] Tag rilis dibuat setelah artefak terverifikasi; catatan rilis memuat
      hash APK dan hash zip patch.
- [ ] Tidak ada klaim "100% Bahasa Indonesia" di README, catatan rilis,
      maupun deskripsi unduhan.

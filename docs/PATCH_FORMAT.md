# Format Patch `portify-rgss3a-patch` v1

Spesifikasi patch terjemahan yang dapat diunduh terpisah dari APK shell.
Patch ini mengubah satu arsip RGSSAD v3 (`.rgss3a`) persis menjadi satu
arsip hasil persis. Implementasi referensi: [`tools/make_patch.py`](../tools/make_patch.py)
(membuat patch) dan [`tools/apply_patch.py`](../tools/apply_patch.py)
(menerapkan/rollback). Keduanya mandiri (tidak saling mengimpor) supaya
`apply_patch.py` bisa dibagikan sendiri; logika RGSSAD di keduanya harus
tetap sinkron.

## Isi zip patch

```
manifest.json
data/Data/Actors.rvdata2
data/Data/...            (hanya file yang berubah, plaintext)
```

- `manifest.json` — metadata dan tabel isi hasil (di bawah).
- `data/<path>` — isi plaintext (sudah didekripsi) file yang berubah.
  `<path>` adalah path internal arsip dengan pemisah `/`, mis.
  `Data/Actors.rvdata2` menjadi entri zip `data/Data/Actors.rvdata2`.
- Tidak ada entri lain. Penerap patch harus menolak zip dengan entri di luar
  daftar `files` manifest, path absolut, atau path mengandung `..`.

Untuk patch `black-souls-id` saat ini: 115 file berubah (semuanya
`Data/*.rvdata2`), ukuran zip ±0,9 MB, dari total 824 entri arsip.

Zip dibuat **deterministik** oleh `make_patch.py`: `manifest.json` pertama,
lalu entri `data/...` terurut menurut path; timestamp tetap
1980-01-01 00:00:00; `ZIP_DEFLATED` level 9; izin `0644`; tanpa komentar
dan tanpa extra field. Input yang sama menghasilkan zip byte-identik,
sehingga SHA-256 zip dapat diterbitkan dan diverifikasi pengunduh.

## `manifest.json`

Field, dalam urutan yang ditulis `make_patch.py`:

| Field | Tipe | Arti |
|---|---|---|
| `format` | string | Selalu `"portify-rgss3a-patch"`. |
| `format_version` | int | `1`. Penerap menolak versi yang tidak dikenal. |
| `patch_id` | string | Identitas patch, mis. `"black-souls-id"`. |
| `patch_version` | string | Versi patch, mis. `"1.0.0"`. |
| `source_sha256` | string hex | SHA-256 arsip pristine yang wajib cocok persis. |
| `source_size` | int | Ukuran byte arsip pristine. |
| `result_sha256` | string hex | SHA-256 arsip hasil setelah patch. |
| `result_size` | int | Ukuran byte arsip hasil. |
| `seed` | int | Seed RGSSAD v3 arsip (sumber dan hasil sama). |
| `toc` | array | Seluruh entri arsip **hasil**, urutan sama dengan TOC arsip. |
| `files` | array string | Path file yang berubah, terurut; subset dari `toc`. |

Setiap elemen `toc`:

| Field | Tipe | Arti |
|---|---|---|
| `path` | string | Path internal arsip, pemisah `/` (di arsip: `\`). |
| `file_key` | int | Kunci enkripsi per-file dari TOC (tidak berubah oleh patch). |
| `size` | int | Ukuran plaintext file hasil (sama dengan ukuran terenkripsi). |
| `sha256` | string hex | SHA-256 **plaintext** file hasil. |

Contoh (disingkat):

```json
{
  "format": "portify-rgss3a-patch",
  "format_version": 1,
  "patch_id": "black-souls-id",
  "patch_version": "1.0.0",
  "source_sha256": "4624c8a4b3410517f7790e6e1df5e072da24adb1d5787843854b953253978a01",
  "source_size": 147915689,
  "result_sha256": "2069bf49568c7e81880c8af01db01a0515429b3750145566cdc40231635879ae",
  "result_size": 147959696,
  "seed": 18584,
  "toc": [
    {"path": "Data/Actors.rvdata2", "file_key": 0, "size": 0, "sha256": "…"}
  ],
  "files": ["Data/Actors.rvdata2"]
}
```

(Nilai `file_key`/`size`/`sha256` di contoh adalah placeholder; nilai
sebenarnya ada di manifest zip patch rilis.)

## Arsip RGSSAD v3

Semua integer little-endian `u32`, aritmetika modulo 2^32.

### Header dan TOC

```
offset 0   8 byte   magic "RGSSAD\0\x03"
offset 8   u32le    seed
offset 12  TOC      entri berurutan, lalu terminator
```

Kunci TOC: `toc_key = seed * 9 + 3`.

Setiap entri TOC:

```
u32le  offset   XOR toc_key    (offset data terenkripsi dari awal file)
u32le  size     XOR toc_key
u32le  file_key XOR toc_key
u32le  name_len XOR toc_key
byte[name_len]  nama path dengan pemisah "\", tiap byte XOR toc_key
```

Terminator TOC adalah empat field `0 XOR toc_key` (16 byte), yaitu entri
dengan `offset` terdekripsi 0.

Catatan implementasi nama: byte nama di-XOR dengan `toc_key` byte-wise.
Implementasi referensi tidak bergantung pada tafsir persisnya saat
*menulis ulang* arsip: byte nama mentah dari arsip sumber dipertahankan apa
adanya (nama tidak pernah berubah oleh patch), dan saat *membaca* ia
mencoba skema XOR byte-rendah maupun skema siklik 4-byte `toc_key`, memilih
yang menghasilkan nama path yang masuk akal untuk seluruh TOC. Dengan begitu
byte TOC hasil identik kecuali field `offset`/`size` yang memang berubah.

### Data file

Data tiap file dienkripsi XOR per blok 4 byte dengan kunci yang berevolusi:

```
k = file_key
untuk tiap blok 4 byte (blok terakhir boleh lebih pendek):
    blok ^= k            (u32le; blok pendek memakai byte rendah k, LE)
    k = k * 7 + 3        (mod 2^32)
```

Dekripsi identik dengan enkripsi (XOR simetris); urutan evolusi kunci sama.

## Membuat patch (`make_patch.py`)

Input: arsip pristine dan arsip hasil. Keduanya wajib punya `seed`, urutan
path, dan `file_key` yang sama — patch v1 tidak menambah, menghapus, atau
mengganti nama file. File yang plaintext-nya berbeda menjadi `files`;
manifest `toc` diambil dari arsip hasil; `source_*`/`result_*` adalah
ukuran + SHA-256 kedua arsip utuh.

## Menerapkan patch (`apply_patch.py` / shell)

Urutan wajib; kegagalan di langkah mana pun membatalkan tanpa menimpa
arsip pengguna:

1. Baca `manifest.json`; periksa `format` dan `format_version`.
2. Periksa arsip sumber: ukuran dan SHA-256 harus sama persis dengan
   `source_size`/`source_sha256`. Beda → tolak (patch bukan untuk arsip ini).
3. Periksa isi zip: entri `data/...` tepat sama dengan `files`, tanpa path
   berbahaya; tiap file cocok dengan `size`/`sha256` entri `toc`-nya.
4. Periksa TOC sumber: `seed`, urutan path, dan `file_key` cocok dengan
   manifest; plaintext file yang tidak berubah cocok dengan `toc`.
5. Susun arsip hasil: header dan byte nama TOC dipertahankan dari sumber,
   field `offset`/`size` diperbarui, file berubah dienkripsi ulang dengan
   `file_key` aslinya, file tak berubah disalin byte terenkripsinya apa
   adanya. Data diletakkan berurutan setelah TOC (implementasi referensi
   mencoba urutan offset asli, urutan TOC, dan tata letak yang
   mempertahankan celah asli, lalu memilih yang hash-nya cocok).
6. Periksa hasil: ukuran dan SHA-256 harus sama persis dengan
   `result_size`/`result_sha256` **sebelum** ditulis. Tulis secara atomik
   (file sementara + rename) setelah membuat backup bila diminta.

## Backup dan rollback

- Terapkan in-place selalu dengan backup arsip asli (shell melakukannya
  otomatis; `apply_patch.py --in-place` membuat `<arsip>.bak` kecuali
  `--backup <path>` atau `--no-backup` dinyatakan eksplisit).
- Rollback = memulihkan backup apa adanya ke lokasi arsip. Bila zip patch
  diberikan, backup diverifikasi dulu terhadap `source_sha256`/
  `source_size` sebelum dipulihkan.
- Alternatif rollback yang selalu sah: impor ulang salinan game pristine.

## Aturan versi

- `format_version` naik hanya bila tata letak zip/manifest berubah secara
  tidak kompatibel. Penerap lama harus menolak versi baru, bukan menebak.
- Patch baru untuk arsip sumber yang sama diterbitkan sebagai
  `patch_version` baru dengan `result_*` baru; jangan mengubah zip yang
  sudah diterbitkan dengan nama/versi yang sama.
- Patch tidak pernah berlaku untuk arsip hasil patch lain (tidak ada
  patch berantai di v1): sumber wajib pristine persis.

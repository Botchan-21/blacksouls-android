#!/usr/bin/env python3
"""Terapkan / rollback patch portify-rgss3a-patch v1 pada arsip .rgss3a.

Terapkan (sumber tidak diubah, hasil ke berkas baru):
    python3 tools/apply_patch.py Game.rgss3a patch.zip -o Game-id.rgss3a

Terapkan in-place (backup otomatis ke Game.rgss3a.bak):
    python3 tools/apply_patch.py Game.rgss3a patch.zip --in-place
    python3 tools/apply_patch.py Game.rgss3a patch.zip --in-place \
        --backup Game-asli.rgss3a.bak

Rollback dari backup (opsional verifikasi terhadap manifest patch):
    python3 tools/apply_patch.py --rollback Game.rgss3a.bak \
        --target Game.rgss3a --patch patch.zip

Jaminan: sumber wajib cocok persis dengan source_size/source_sha256
manifest, dan hasil hanya ditulis bila cocok persis dengan
result_size/result_sha256. Spesifikasi: docs/PATCH_FORMAT.md.

Catatan: logika RGSSAD di berkas ini sengaja diduplikasi dari make_patch.py
agar tiap tool mandiri; jaga keduanya tetap sinkron.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import struct
import sys
import tempfile
import zipfile
from dataclasses import dataclass
from pathlib import Path

MAGIC = b"RGSSAD\x00\x03"
MASK32 = 0xFFFFFFFF


class PatchError(Exception):
    pass


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def crypt(data: bytes, file_key: int) -> bytes:
    """Enkripsi/dekripsi RGSSAD v3: XOR u32le, k = k*7+3 tiap 4 byte."""
    out = bytearray(len(data))
    k = file_key & MASK32
    for i in range(0, len(data), 4):
        block = data[i : i + 4]
        key_bytes = struct.pack("<I", k)
        for j, b in enumerate(block):
            out[i + j] = b ^ key_bytes[j]
        k = (k * 7 + 3) & MASK32
    return bytes(out)


@dataclass
class Entry:
    path: str  # pemisah "/"
    offset: int
    size: int
    file_key: int
    raw_name: bytes  # byte nama terenkripsi apa adanya dari TOC


@dataclass
class Archive:
    data: bytes
    seed: int
    entries: list[Entry]
    toc_end: int  # offset tepat setelah terminator TOC
    terminator: bytes  # 16 byte terminator mentah

    def encrypted(self, entry: Entry) -> bytes:
        return self.data[entry.offset : entry.offset + entry.size]

    def plaintext(self, entry: Entry) -> bytes:
        return crypt(self.encrypted(entry), entry.file_key)


def _normalize_path(text: str) -> str:
    path = text.replace("\\", "/").strip("/")
    parts = path.split("/")
    if not path or any(p in ("", ".", "..") for p in parts) or ":" in parts[0]:
        raise PatchError(f"path entri tidak aman: {text!r}")
    return path


def _decode_names(raw_names: list[bytes], toc_key: int) -> list[str]:
    """Dekode nama TOC; coba XOR byte-rendah lalu siklik 4-byte toc_key.

    Penulisan ulang tidak bergantung pada skema ini: byte nama mentah dari
    arsip sumber dipertahankan apa adanya (lihat rebuild()).
    """
    schemes = [
        lambda raw: bytes(b ^ (toc_key & 0xFF) for b in raw),
        lambda raw: bytes(
            b ^ ((toc_key >> (8 * (i % 4))) & 0xFF) for i, b in enumerate(raw)
        ),
    ]

    def score(names: list[bytes]) -> int:
        total = 0
        for name in names:
            for b in name:
                if 0x20 <= b < 0x7F:
                    total += 2
                elif b in (0x5C, 0x2F):  # \ atau /
                    total += 3
                else:
                    total -= 10
            if b"\\" in name or b"/" in name:
                total += 5
            if b"." in name:
                total += 2
        return total

    best: list[bytes] | None = None
    best_score: int | None = None
    for scheme in schemes:
        decoded = [scheme(raw) for raw in raw_names]
        s = score(decoded)
        if best_score is None or s > best_score:
            best, best_score = decoded, s
    assert best is not None
    paths = []
    for name in best:
        try:
            text = name.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise PatchError(f"nama entri TOC bukan UTF-8: {name!r}") from exc
        paths.append(_normalize_path(text))
    return paths


def parse_archive(data: bytes, label: str) -> Archive:
    if len(data) < 12 or data[:8] != MAGIC:
        raise PatchError(f"{label}: bukan arsip RGSSAD v3 (magic tidak cocok)")
    (seed,) = struct.unpack_from("<I", data, 8)
    toc_key = (seed * 9 + 3) & MASK32
    pos = 12
    raw_entries: list[tuple[int, int, int, bytes]] = []
    terminator = b""
    while True:
        if pos + 16 > len(data):
            raise PatchError(f"{label}: TOC terpotong di offset {pos}")
        offset, size, file_key, name_len = (
            v ^ toc_key for v in struct.unpack_from("<IIII", data, pos)
        )
        pos += 16
        if offset == 0:
            terminator = data[pos - 16 : pos]
            break
        if name_len > 4096 or pos + name_len > len(data):
            raise PatchError(f"{label}: name_len tidak wajar ({name_len})")
        raw_name = data[pos : pos + name_len]
        pos += name_len
        if offset + size > len(data):
            raise PatchError(
                f"{label}: data entri di luar arsip (offset={offset}, size={size})"
            )
        raw_entries.append((offset, size, file_key, raw_name))
    paths = _decode_names([r[3] for r in raw_entries], toc_key)
    if len(set(paths)) != len(paths):
        raise PatchError(f"{label}: path entri duplikat di TOC")
    entries = [
        Entry(path=p, offset=o, size=s, file_key=k, raw_name=raw)
        for p, (o, s, k, raw) in zip(paths, raw_entries)
    ]
    return Archive(data=data, seed=seed, entries=entries, toc_end=pos,
                   terminator=terminator)


def load_patch(patch_path: Path) -> tuple[dict, dict[str, bytes]]:
    """Baca zip patch; validasi manifest dan tepat-set entri data/."""
    try:
        zf = zipfile.ZipFile(patch_path)
    except (OSError, zipfile.BadZipFile) as exc:
        raise PatchError(f"patch tidak bisa dibaca: {exc}") from exc
    with zf:
        names = zf.namelist()
        if len(set(names)) != len(names):
            raise PatchError("zip patch berisi nama entri duplikat")
        if "manifest.json" not in names:
            raise PatchError("zip patch tidak berisi manifest.json")
        try:
            manifest = json.loads(zf.read("manifest.json").decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise PatchError(f"manifest.json tidak valid: {exc}") from exc
        _validate_manifest(manifest)
        expected = {f"data/{p}" for p in manifest["files"]}
        actual = set(names) - {"manifest.json"}
        if actual != expected:
            raise PatchError(
                "entri zip tidak tepat sama dengan files manifest: "
                f"lebih={sorted(actual - expected)}, "
                f"kurang={sorted(expected - actual)}")
        payloads = {p: zf.read(f"data/{p}") for p in manifest["files"]}
    toc_by_path = {t["path"]: t for t in manifest["toc"]}
    for path, payload in payloads.items():
        toc = toc_by_path[path]
        if len(payload) != toc["size"] or sha256_hex(payload) != toc["sha256"]:
            raise PatchError(f"isi data/{path} tidak cocok dengan toc manifest")
    return manifest, payloads


def _validate_manifest(m: object) -> None:
    if not isinstance(m, dict):
        raise PatchError("manifest bukan objek JSON")
    if m.get("format") != "portify-rgss3a-patch":
        raise PatchError(f"format patch tidak dikenal: {m.get('format')!r}")
    if m.get("format_version") != 1:
        raise PatchError(
            f"format_version tidak didukung: {m.get('format_version')!r}")
    for field in ("patch_id", "patch_version", "source_sha256", "result_sha256"):
        if not isinstance(m.get(field), str) or not m[field]:
            raise PatchError(f"manifest: field {field} hilang/tidak valid")
    for field in ("source_size", "result_size", "seed"):
        if not isinstance(m.get(field), int) or m[field] < 0:
            raise PatchError(f"manifest: field {field} hilang/tidak valid")
    if not isinstance(m.get("toc"), list) or not m["toc"]:
        raise PatchError("manifest: toc hilang/kosong")
    if not isinstance(m.get("files"), list) or not m["files"]:
        raise PatchError("manifest: files hilang/kosong")
    seen: set[str] = set()
    for t in m["toc"]:
        if not isinstance(t, dict) or not all(
                k in t for k in ("path", "file_key", "size", "sha256")):
            raise PatchError(f"manifest: entri toc tidak lengkap: {t!r}")
        path = _normalize_path(str(t["path"]))
        if path != t["path"]:
            raise PatchError(f"manifest: path toc tidak ternormalisasi: {t['path']!r}")
        if path in seen:
            raise PatchError(f"manifest: path toc duplikat: {path!r}")
        seen.add(path)
    for p in m["files"]:
        if p not in seen:
            raise PatchError(f"manifest: files di luar toc: {p!r}")
    if len(set(m["files"])) != len(m["files"]):
        raise PatchError("manifest: files duplikat")


def rebuild(source: Archive, manifest: dict,
            payloads: dict[str, bytes]) -> bytes:
    """Susun arsip hasil persis mengikuti TOC manifest.

    toc manifest adalah TOC hasil: urutan entri dan file_key hasil boleh
    berbeda dari sumber. Entri tak berubah diambil plaintext-nya dari
    sumber (dicari per path), lalu semua entri dienkripsi dengan
    file_key hasil. Layout hasil: header, TOC, terminator, lalu data
    berurutan mengikuti urutan TOC.
    """
    if source.seed != manifest["seed"]:
        raise PatchError(
            f"seed sumber {source.seed} != seed manifest {manifest['seed']}")
    toc = manifest["toc"]
    if len(source.entries) != len(toc):
        raise PatchError("jumlah entri TOC sumber != toc manifest")
    by_path = {e.path: e for e in source.entries}
    toc_key = (source.seed * 9 + 3) & MASK32

    encrypted: list[bytes] = []
    names: list[bytes] = []
    for t in toc:
        path = t["path"]
        if path in payloads:
            plain = payloads[path]
        else:
            entry = by_path.get(path)
            if entry is None:
                raise PatchError(f"entri tidak ada di sumber: {path!r}")
            plain = source.plaintext(entry)
        if len(plain) != t["size"] or sha256_hex(plain) != t["sha256"]:
            raise PatchError(f"entri {path!r} tidak cocok toc manifest")
        encrypted.append(crypt(plain, t["file_key"]))
        raw = path.replace("/", "\\").encode("utf-8")
        names.append(bytes(
            b ^ ((toc_key >> (8 * (i % 4))) & 0xFF) for i, b in enumerate(raw)))

    toc_end = 12 + sum(16 + len(n) for n in names) + 16
    out = bytearray()
    out += source.data[:12]
    offset = toc_end
    for t, name, blob in zip(toc, names, encrypted):
        out += struct.pack(
            "<IIII",
            (offset ^ toc_key) & MASK32,
            (len(blob) ^ toc_key) & MASK32,
            (t["file_key"] ^ toc_key) & MASK32,
            (len(name) ^ toc_key) & MASK32,
        )
        out += name
        offset += len(blob)
    out += struct.pack("<IIII", toc_key, toc_key, toc_key, toc_key)
    for blob in encrypted:
        out += blob
    result = bytes(out)
    if (len(result) != manifest["result_size"]
            or sha256_hex(result) != manifest["result_sha256"]):
        raise PatchError(
            "hasil susunan tidak cocok result_size/result_sha256 manifest "
            f"({manifest['result_size']}/{manifest['result_sha256']}); "
            "tidak ada yang ditulis")
    return result


def _copy_gaps(gap_source: Archive, source: Archive,
               encrypted: list[bytes], offsets: list[int],
               out: bytearray, toc_end: int) -> None:
    """Salin byte non-data sumber (celah antar-file) ke posisi barunya."""
    spans = sorted(
        (e.offset, e.offset + e.size, i) for i, e in enumerate(source.entries))
    # delta[i] = pergeseran offset entri i; celah sebelum entri i ikut
    # bergeser sebesar delta entri sebelumnya.
    prev_end = toc_end
    prev_delta = 0
    for start, end, i in spans:
        if start > prev_end:
            gap = gap_source.data[prev_end:start]
            dest = prev_end + prev_delta
            out[dest : dest + len(gap)] = gap
        prev_delta = offsets[i] - start
        prev_end = max(prev_end, end)
    if prev_end < len(gap_source.data):
        tail = gap_source.data[prev_end:]
        dest = prev_end + prev_delta
        if dest + len(tail) <= len(out):
            out[dest : dest + len(tail)] = tail


def write_atomic(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=path.parent, prefix=path.name + ".",
                               suffix=".tmp")
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(data)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def apply_patch(source_path: Path, patch_path: Path, output: Path,
                backup: Path | None) -> dict:
    manifest, payloads = load_patch(patch_path)
    source_bytes = source_path.read_bytes()
    if (len(source_bytes) != manifest["source_size"]
            or sha256_hex(source_bytes) != manifest["source_sha256"]):
        raise PatchError(
            "arsip sumber tidak cocok dengan patch ini "
            f"(diharapkan {manifest['source_size']} byte, "
            f"sha256 {manifest['source_sha256']}; didapat "
            f"{len(source_bytes)} byte, sha256 {sha256_hex(source_bytes)}). "
            "Patch hanya berlaku untuk arsip pristine persis itu.")
    source = parse_archive(source_bytes, "sumber")
    result = rebuild(source, manifest, payloads)
    if backup is not None:
        write_atomic(backup, source_bytes)
        print(f"backup={backup} size={len(source_bytes)} "
              f"sha256={manifest['source_sha256']}")
    write_atomic(output, result)
    print(f"patch_id={manifest['patch_id']} "
          f"patch_version={manifest['patch_version']}")
    print(f"output={output} size={len(result)} "
          f"sha256={sha256_hex(result)}")
    return manifest


def rollback(backup_path: Path, target: Path,
             patch_path: Path | None) -> None:
    data = backup_path.read_bytes()
    if patch_path is not None:
        manifest, _ = load_patch(patch_path)
        if (len(data) != manifest["source_size"]
                or sha256_hex(data) != manifest["source_sha256"]):
            raise PatchError(
                "backup tidak cocok source_size/source_sha256 manifest; "
                "rollback dibatalkan")
    else:
        parse_archive(data, "backup")  # minimal: arsip RGSSAD v3 yang sah
    write_atomic(target, data)
    print(f"rollback: {backup_path} -> {target} size={len(data)} "
          f"sha256={sha256_hex(data)}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Terapkan/rollback patch portify-rgss3a-patch v1.")
    parser.add_argument("source", nargs="?", type=Path,
                        help="arsip .rgss3a sumber (mode terapkan)")
    parser.add_argument("patch", nargs="?", type=Path,
                        help="zip patch (mode terapkan)")
    parser.add_argument("-o", "--output", type=Path,
                        help="berkas hasil (sumber tidak diubah)")
    parser.add_argument("--in-place", action="store_true",
                        help="timpa arsip sumber (backup otomatis .bak)")
    parser.add_argument("--backup", type=Path,
                        help="path backup arsip asli sebelum menulis hasil")
    parser.add_argument("--no-backup", action="store_true",
                        help="in-place tanpa backup (eksplisit, berisiko)")
    parser.add_argument("--rollback", type=Path, metavar="BACKUP",
                        help="mode rollback: pulihkan BACKUP ke --target")
    parser.add_argument("--target", type=Path,
                        help="tujuan rollback")
    parser.add_argument("--patch", dest="patch_opt", type=Path,
                        help="zip patch untuk verifikasi rollback")
    args = parser.parse_args(argv)

    try:
        if args.rollback is not None:
            if args.target is None:
                parser.error("--rollback wajib disertai --target")
            rollback(args.rollback, args.target, args.patch_opt)
            return 0
        if args.source is None or args.patch is None:
            parser.error("mode terapkan wajib: SOURCE PATCH (-o OUT | --in-place)")
        if args.in_place and args.output is not None:
            parser.error("--in-place dan -o tidak bisa bersamaan")
        if not args.in_place and args.output is None:
            parser.error("pilih -o OUT atau --in-place")
        if args.no_backup and args.backup is not None:
            parser.error("--no-backup dan --backup tidak bisa bersamaan")
        output = args.source if args.in_place else args.output
        backup = args.backup
        if backup is None and args.in_place and not args.no_backup:
            backup = args.source.with_name(args.source.name + ".bak")
        if backup is not None and backup.resolve() == output.resolve():
            raise PatchError("path backup sama dengan path hasil")
        apply_patch(args.source, args.patch, output, backup)
    except (PatchError, OSError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

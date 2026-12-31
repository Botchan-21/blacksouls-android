#!/usr/bin/env python3
"""Buat zip patch portify-rgss3a-patch v1 dari arsip pristine + hasil.

Penggunaan:
    python3 tools/make_patch.py PRISTINE.rgss3a PATCHED.rgss3a \
        --patch-version 1.0.0 -o black-souls-id-1.0.0.zip \
        [--patch-id black-souls-id] [--sha256-out FILE]

Hasil: zip deterministik berisi manifest.json + data/<path> plaintext untuk
file yang berubah saja. Spesifikasi: docs/PATCH_FORMAT.md.

Catatan: logika RGSSAD di berkas ini sengaja diduplikasi di apply_patch.py
agar tiap tool mandiri; jaga keduanya tetap sinkron.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import struct
import sys
import zipfile
from dataclasses import dataclass
from pathlib import Path

MAGIC = b"RGSSAD\x00\x03"
MASK32 = 0xFFFFFFFF
ZIP_DATE = (1980, 1, 1, 0, 0, 0)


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

    def plaintext(self, entry: Entry) -> bytes:
        return crypt(self.data[entry.offset : entry.offset + entry.size],
                     entry.file_key)


def _decode_names(raw_names: list[bytes], toc_key: int) -> list[str]:
    """Dekode nama TOC; coba XOR byte-rendah lalu siklik 4-byte toc_key."""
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


def _normalize_path(text: str) -> str:
    path = text.replace("\\", "/").strip("/")
    parts = path.split("/")
    if not path or any(p in ("", ".", "..") for p in parts) or ":" in parts[0]:
        raise PatchError(f"path entri tidak aman: {text!r}")
    return path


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


def build_manifest(pristine: Archive, patched: Archive,
                   patch_id: str, patch_version: str) -> tuple[dict, dict[str, bytes]]:
    if pristine.seed != patched.seed:
        raise PatchError(
            f"seed berbeda: pristine={pristine.seed}, patched={patched.seed}")
    if len(pristine.entries) != len(patched.entries):
        raise PatchError("jumlah entri TOC berbeda; patch v1 tidak menambah/"
                         "menghapus file")
    changed: dict[str, bytes] = {}
    toc = []
    pristine_by_path = {e.path: e for e in pristine.entries}
    for dst in patched.entries:
        # toc manifest mengikuti urutan/file_key arsip hasil; keduanya
        # boleh berbeda dari pristine. Perbandingan isi per path.
        src = pristine_by_path.get(dst.path)
        if src is None:
            raise PatchError(f"entri hasil tidak ada di pristine: {dst.path!r}")
        plain = patched.plaintext(dst)
        if plain != pristine.plaintext(src):
            changed[dst.path] = plain
        toc.append({
            "path": dst.path,
            "file_key": dst.file_key,
            "size": dst.size,
            "sha256": sha256_hex(plain),
        })
    manifest = {
        "format": "portify-rgss3a-patch",
        "format_version": 1,
        "patch_id": patch_id,
        "patch_version": patch_version,
        "source_sha256": sha256_hex(pristine.data),
        "source_size": len(pristine.data),
        "result_sha256": sha256_hex(patched.data),
        "result_size": len(patched.data),
        "seed": patched.seed,
        "toc": toc,
        "files": sorted(changed),
    }
    return manifest, changed


def write_patch_zip(out_path: Path, manifest: dict,
                    changed: dict[str, bytes]) -> str:
    """Tulis zip deterministik; kembalikan SHA-256 zip."""
    manifest_bytes = (
        json.dumps(manifest, indent=2, ensure_ascii=False) + "\n"
    ).encode("utf-8")
    entries: list[tuple[str, bytes]] = [("manifest.json", manifest_bytes)]
    entries += [(f"data/{p}", changed[p]) for p in sorted(changed)]
    with zipfile.ZipFile(out_path, "w", compression=zipfile.ZIP_DEFLATED,
                         compresslevel=9) as zf:
        for name, payload in entries:
            info = zipfile.ZipInfo(name, date_time=ZIP_DATE)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = 0o644 << 16
            zf.writestr(info, payload)
    return sha256_hex(out_path.read_bytes())


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Buat zip patch portify-rgss3a-patch v1.")
    parser.add_argument("pristine", type=Path, help="arsip .rgss3a asli")
    parser.add_argument("patched", type=Path, help="arsip .rgss3a hasil patch")
    parser.add_argument("-o", "--output", type=Path, required=True,
                        help="zip patch keluaran")
    parser.add_argument("--patch-id", default="black-souls-id")
    parser.add_argument("--patch-version", required=True,
                        help="versi patch, mis. 1.0.0")
    parser.add_argument("--sha256-out", type=Path,
                        help="tulis berkas '<sha256>  <nama zip>' ke path ini")
    args = parser.parse_args(argv)

    try:
        pristine = parse_archive(args.pristine.read_bytes(), "pristine")
        patched = parse_archive(args.patched.read_bytes(), "patched")
        manifest, changed = build_manifest(
            pristine, patched, args.patch_id, args.patch_version)
        if not changed:
            raise PatchError("tidak ada file yang berubah; patch kosong")
        args.output.parent.mkdir(parents=True, exist_ok=True)
        zip_sha = write_patch_zip(args.output, manifest, changed)
        if args.sha256_out:
            args.sha256_out.write_text(
                f"{zip_sha}  {args.output.name}\n", encoding="utf-8")
    except (PatchError, OSError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1

    print(f"patch_id={manifest['patch_id']} patch_version={manifest['patch_version']}")
    print(f"source_size={manifest['source_size']} "
          f"source_sha256={manifest['source_sha256']}")
    print(f"result_size={manifest['result_size']} "
          f"result_sha256={manifest['result_sha256']}")
    print(f"seed={manifest['seed']} toc={len(manifest['toc'])} "
          f"files_changed={len(manifest['files'])}")
    print(f"zip={args.output} size={args.output.stat().st_size} sha256={zip_sha}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

# blacksouls-android (v1.1.3-shell)

Unofficial Android shell for *BLACK SOULS* (RPG Maker VX Ace / RGSS3),
built on the mkxp-z runtime for `arm64-v8a`. The shell imports a copy of
the game supplied by the user and includes an embedded Indonesian
translation patch that can be applied and rolled back from inside the app.

> **Note:** This repository contains no game assets, scripts, or data.
> You must supply your own legally acquired copy of the game. The APK
> contains no `Game.rgss3a`; the translation patch is embedded in the APK
> and only applies to the exact archive listed under
> [Status & Honest Boundaries](#status--honest-boundaries).

## Download

- APK: `BLACKSOULS-v1.1.3-arm64-patch-embedded.apk` (GitHub Release)
- Size: 33,686,806 bytes
- SHA-256: `fcf605d7aadbedcea7aeb48ede28c7de9a60d97a5bf515f387f1bbba88319480`
- Application ID: `id.portify.blacksouls`
- Version: `1.1.3` (versionCode 5), `arm64-v8a`, minSdk 24, targetSdk 35

## Installation / Supplying the game

1. Install the APK above. If an older shell signed with a different key is
   already installed, uninstall it first; the game folder under
   `/sdcard/mkxp-z/` is not removed by uninstalling the shell.
2. Prepare your own copy of the game. The shell does not provide, download,
   or redistribute game data.
3. Import the game in the shell through the Storage Access Framework:
   select the game **folder**, or a **ZIP** containing the game folder.
4. Optional, for Indonesian: open **Patch Bahasa Indonesia** in the drawer
   and press **Pasang Patch Bahasa Indonesia**. The patch is embedded in
   the APK, so no separate download is needed.
5. The shell verifies the source archive exactly (size + SHA-256), keeps a
   one-time backup of the original archive, applies the patch atomically,
   and verifies the result hash before reporting success. If verification
   fails, the original archive is not overwritten.
6. Play from the imported copy. Saves are not touched by patching or
   rollback.
7. To return to the original text, use **Hapus Patch (rollback)** in the
   same screen, or re-import a pristine copy.

## How it works / Why a decoupled shell?

- **Zero-asset APK:** the shell ships the mkxp-z runtime and the patch
  module only. Game data always comes from the user's own copy.
- **Embedded patch:** the Indonesian patch (116 entries, 1,093,233 bytes,
  DEFLATED) lives in APK assets and is verified by SHA-256 before use.
  115 of the 824 archive entries change, all `Data/*.rvdata2`.
- **Exact-match patching:** the patch applies to one exact source archive
  and produces one exact result archive. Other versions, already-modified
  archives, or previously patched archives are rejected instead of being
  forced.
- **Atomic apply + rollback:** the patched archive is written to a
  temporary file, hash-verified, and renamed over the original only after
  verification. The original backup is created once and never overwritten;
  updates re-apply from that backup.
- **Offline by design:** patching needs no network access and no separate
  patch download.

## Features

### Game file loading

- SAF import of a game folder or ZIP
- Traditional `/sdcard/mkxp-z/` game folder detection
- Archive analysis before launch (RGSSAD v3, 824 entries)

### Indonesian patch

- **Pasang Patch Bahasa Indonesia** from the drawer, fully offline
- Source/result SHA-256 verification, one-time original backup
- **Hapus Patch (rollback)** restores the original archive
- Patch tooling for desktop use in [`tools/`](tools/), format documented in
  [`docs/PATCH_FORMAT.md`](docs/PATCH_FORMAT.md)

### Saves

- Patching and rollback never touch save files
- Uninstalling the shell does not remove the game folder under
  `/sdcard/mkxp-z/`

## System Requirements

- Android device, `arm64-v8a`
- minSdk 24, targetSdk 35
- About 150 MB free for the imported game archive, plus saves
- Tested on: Infinix Note 30 Pro (X678B, Helio G99 / Mali-G57), Android 14

## Building

The patch module
(`app/src/main/java/id/portify/blacksouls/patch/`) is in this repository.
Current APK builds are recovered from the existing v1.0.0 shell APK
(apktool + patch-module dex) because the shell's Gradle/native mkxp-z fork
source has not been recovered into this repo yet; see
[`docs/SHELL_RECOVERY.md`](docs/SHELL_RECOVERY.md). The APK cannot yet be
rebuilt from scratch from this repository alone.

Two packaging rules learned the hard way, both required for a working APK:

1. Rewrite the APK seekable (sizes/CRC in local headers, no zip data
   descriptors) before zipalign/sign, or Android refuses to extract
   `classes.dex`.
2. The embedded patch ZIP must use STORED/DEFLATED entries. Android's
   `java.util.zip.ZipFile` rejects LZMA entries with
   `invalid CEN header`.

## Repository Structure

```text
app/src/main/java/id/portify/blacksouls/patch/  Patch screen + engine
docs/PATCH_FORMAT.md                           Patch package format
docs/RELEASE_CHECKLIST.md                      Release verification steps
docs/SHELL_RECOVERY.md                         Shell source recovery notes
tools/make_patch.py                            Build a patch package
tools/apply_patch.py                           Apply / rollback on desktop
```

## Status & Honest Boundaries

- Patch coverage: 17,220/17,220 occurrences verified against the target
  corpus; applying the embedded patch to the pristine archive produces a
  byte-identical result (147,959,696 bytes, SHA-256
  `2069bf49568c7e81880c8af01db01a0515429b3750145566cdc40231635879ae`).
- Supported source archive only: 147,915,689 bytes, SHA-256
  `4624c8a4b3410517f7790e6e1df5e072da24adb1d5787843854b953253978a01`.
  A different hash means the patch is not for that copy.
- The translation is **not claimed to be 100% Indonesian**. Some text
  intentionally remains in English, mainly explicit child-coded and
  non-consensual content, plus names and music credits.
- The release APK is debug-signed because the original signing keystore is
  unavailable; it cannot install over the v1.0.0 shell. Uninstall first.
- Full playthrough sign-off is still the maintainer's manual test; do not
  treat this as a finished, fully verified release.
- This game contains adult/explicit content. You are responsible for
  making sure you may legally own and play your copy.

## Credits & License

- Original game: *BLACK SOULS*, © its respective owners. Unofficial fan
  shell, not affiliated with or endorsed by the game's creators.
- Engine: mkxp-z (GPL-2.0-or-later) with OpenSSL; the distributed combined
  binary is effectively under **GPLv3**. See [`LICENSE`](LICENSE) and
  [`NOTICE`](NOTICE).
- Android shell + Indonesian patch module: this repository.

Game data and its translation are not covered by the code license in this
repository; this repo grants no rights to the game itself.

package id.portify.blacksouls.patch;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Embedded Indonesian patch engine for a user-supplied Black Souls copy.
 *
 * Patch package format "portify-rgss3a-patch" v1: a ZIP containing
 * manifest.json plus data/<path> for every changed archive entry. The
 * manifest carries the full result TOC, so applying is deterministic and the
 * result archive hash can be verified byte-for-byte before it replaces the
 * user's archive. The patch package itself is embedded in APK assets;
 * the user still supplies their own original game copy.
 */
public final class PatchEngine {
    public static final String ARCHIVE_NAME = "Game.rgss3a";
    public static final String BACKUP_NAME = "Game.rgss3a.orig.bak";
    public static final String STATE_NAME = ".blacksouls-id-patch.json";

    /** The one original archive build this patch line supports. */
    public static final String SUPPORTED_SOURCE_SHA256 =
            "4624c8a4b3410517f7790e6e1df5e072da24adb1d5787843854b953253978a01";
    public static final long SUPPORTED_SOURCE_SIZE = 147915689L;

    private static final int MAX_ZIP_ENTRIES = 4096;
    private static final int BUFFER = 64 * 1024;

    public interface Progress {
        void onProgress(String message);
    }

    public static final class Status {
        public File gameDir;
        public File archive;
        public String archiveSha256;
        public boolean supportedOriginal;
        public boolean patchInstalled;
        public String patchVersion;
        public boolean backupPresent;
        public String backupSha256;
    }

    private PatchEngine() {
    }

    // ---------------------------------------------------------------- status

    public static Status inspect(File gameDir) throws Exception {
        Status s = new Status();
        s.gameDir = gameDir;
        s.archive = new File(gameDir, ARCHIVE_NAME);
        if (!s.archive.isFile()) {
            throw new IOException("Game.rgss3a tidak ditemukan di " + gameDir.getAbsolutePath());
        }
        s.archiveSha256 = sha256(s.archive);
        s.supportedOriginal = SUPPORTED_SOURCE_SHA256.equals(s.archiveSha256)
                && s.archive.length() == SUPPORTED_SOURCE_SIZE;
        File backup = new File(gameDir, BACKUP_NAME);
        s.backupPresent = backup.isFile();
        if (s.backupPresent) {
            s.backupSha256 = sha256(backup);
        }
        File state = new File(gameDir, STATE_NAME);
        if (state.isFile()) {
            try {
                JSONObject o = new JSONObject(new String(readAll(state), StandardCharsets.UTF_8));
                s.patchVersion = o.optString("patch_version", null);
                String result = o.optString("result_sha256", "");
                s.patchInstalled = result.equalsIgnoreCase(s.archiveSha256);
            } catch (Exception ignored) {
                s.patchInstalled = false;
            }
        }
        return s;
    }

    // ----------------------------------------------------------------- apply

    public static String apply(File gameDir, File patchZip, Progress progress) throws Exception {
        File archive = new File(gameDir, ARCHIVE_NAME);
        File backup = new File(gameDir, BACKUP_NAME);
        if (!archive.isFile()) {
            throw new IOException("Game.rgss3a tidak ditemukan.");
        }

        JSONObject manifest;
        Map<String, ZipEntry> zipEntries = new HashMap<>();
        try (ZipFile zip = new ZipFile(patchZip)) {
            validateZipEntries(zip, zipEntries);
            ZipEntry manifestEntry = zipEntries.get("manifest.json");
            if (manifestEntry == null) {
                throw new IOException("manifest.json tidak ada di paket patch.");
            }
            try (InputStream in = zip.getInputStream(manifestEntry)) {
                manifest = new JSONObject(new String(readAll(in, 4 * 1024 * 1024),
                        StandardCharsets.UTF_8));
            }
            return applyWithManifest(gameDir, archive, backup, zip, zipEntries, manifest, progress);
        }
    }

    private static String applyWithManifest(File gameDir, File archive, File backup,
                                            ZipFile zip, Map<String, ZipEntry> zipEntries,
                                            JSONObject manifest, Progress progress)
            throws Exception {
        if (!"portify-rgss3a-patch".equals(manifest.optString("format"))) {
            throw new IOException("Format patch tidak dikenal.");
        }
        if (manifest.optInt("format_version", -1) != 1) {
            throw new IOException("Versi format patch tidak didukung shell ini.");
        }
        String patchVersion = manifest.optString("patch_version", "?");
        String sourceSha = manifest.getString("source_sha256").toLowerCase(Locale.ROOT);
        String resultSha = manifest.getString("result_sha256").toLowerCase(Locale.ROOT);
        long resultSize = manifest.getLong("result_size");
        int seed = manifest.getInt("seed");
        JSONArray toc = manifest.getJSONArray("toc");
        JSONArray files = manifest.getJSONArray("files");
        if (toc.length() == 0 || toc.length() > MAX_ZIP_ENTRIES) {
            throw new IOException("TOC patch tidak valid.");
        }
        Set<String> changed = new HashSet<>();
        for (int i = 0; i < files.length(); i++) {
            String path = files.getString(i);
            validateEntryPath(path);
            changed.add(path);
            if (!zipEntries.containsKey("data/" + path)) {
                throw new IOException("File patch hilang: data/" + path);
            }
        }

        // Pick the pristine source: the live archive, or the saved original
        // backup when updating/reapplying over an already patched archive.
        File source = null;
        if (sourceSha.equals(sha256(archive))) {
            source = archive;
        } else if (backup.isFile() && sourceSha.equals(sha256(backup))) {
            source = backup;
        }
        if (source == null) {
            throw new IOException("Versi Game.rgss3a ini tidak didukung patch "
                    + patchVersion + " (hash tidak dikenal). Game tetap bisa dimainkan "
                    + "dalam bahasa aslinya.");
        }

        Map<String, long[]> sourceEntries = parseRgss3aToc(source);

        if (progress != null) {
            progress.onProgress("Menerapkan patch " + patchVersion + "…");
        }
        File tmp = new File(gameDir, ARCHIVE_NAME + ".patched.tmp");
        try {
            writePatchedArchive(source, sourceEntries, zip, zipEntries, changed, toc, seed, tmp);
            if (tmp.length() != resultSize || !resultSha.equals(sha256(tmp))) {
                throw new IOException("Hasil patch tidak cocok dengan manifest. "
                        + "Arsip lama tidak diubah.");
            }
            // Preserve the pristine original exactly once.
            if (source.equals(archive)) {
                if (backup.isFile()) {
                    if (!sourceSha.equals(sha256(backup))) {
                        throw new IOException("Backup original yang ada tidak cocok; "
                                + "tidak ditimpa. Periksa " + BACKUP_NAME);
                    }
                } else {
                    copyFile(archive, new File(gameDir, BACKUP_NAME + ".tmp"));
                    moveReplace(new File(gameDir, BACKUP_NAME + ".tmp"), backup);
                    if (!sourceSha.equals(sha256(backup))) {
                        throw new IOException("Backup original gagal diverifikasi.");
                    }
                }
            }
            moveReplace(tmp, archive);
        } finally {
            if (tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }

        JSONObject state = new JSONObject();
        state.put("patch_id", manifest.optString("patch_id", "black-souls-id"));
        state.put("patch_version", patchVersion);
        state.put("source_sha256", sourceSha);
        state.put("result_sha256", resultSha);
        state.put("applied_at_ms", System.currentTimeMillis());
        writeAll(new File(gameDir, STATE_NAME),
                state.toString(2).getBytes(StandardCharsets.UTF_8));
        return patchVersion;
    }

    private static void writePatchedArchive(File source, Map<String, long[]> sourceEntries,
                                            ZipFile zip, Map<String, ZipEntry> zipEntries,
                                            Set<String> changed, JSONArray toc, int seed,
                                            File tmp) throws Exception {
        int tocKey = seed * 9 + 3;
        long tocLength = 12 + 16;
        for (int i = 0; i < toc.length(); i++) {
            String path = toc.getJSONObject(i).getString("path");
            validateEntryPath(path);
            tocLength += 16 + path.replace('/', '\\').getBytes(StandardCharsets.UTF_8).length;
        }

        try (RandomAccessFile src = new RandomAccessFile(source, "r");
             OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), BUFFER)) {
            out.write(new byte[]{'R', 'G', 'S', 'S', 'A', 'D', 0, 3});
            writeU32(out, seed);

            long offset = tocLength;
            for (int i = 0; i < toc.length(); i++) {
                JSONObject e = toc.getJSONObject(i);
                String path = e.getString("path");
                long size = e.getLong("size");
                int fileKey = e.getInt("file_key");
                byte[] name = path.replace('/', '\\').getBytes(StandardCharsets.UTF_8);
                writeU32(out, (int) offset ^ tocKey);
                writeU32(out, (int) size ^ tocKey);
                writeU32(out, fileKey ^ tocKey);
                writeU32(out, name.length ^ tocKey);
                for (int j = 0; j < name.length; j++) {
                    out.write(name[j] ^ ((tocKey >> ((j % 4) * 8)) & 0xff));
                }
                offset += size;
            }
            // Terminator: all four fields are 0 XOR tocKey.
            for (int i = 0; i < 4; i++) {
                writeU32(out, tocKey);
            }

            for (int i = 0; i < toc.length(); i++) {
                JSONObject e = toc.getJSONObject(i);
                String path = e.getString("path");
                long size = e.getLong("size");
                int fileKey = e.getInt("file_key");
                String expectedSha = e.getString("sha256").toLowerCase(Locale.ROOT);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long written;
                if (changed.contains(path)) {
                    try (InputStream in = new BufferedInputStream(
                            zip.getInputStream(zipEntries.get("data/" + path)))) {
                        written = cryptCopy(in, out, fileKey, digest);
                    }
                } else {
                    long[] se = sourceEntries.get(path);
                    if (se == null) {
                        throw new IOException("Entri tidak ada di arsip original: " + path);
                    }
                    src.seek(se[0]);
                    written = cryptCopy(new BoundedInputStream(src, se[1]), out,
                            (int) se[2], digest, fileKey);
                }
                if (written != size || !expectedSha.equals(hex(digest.digest()))) {
                    throw new IOException("Entri patch tidak valid: " + path);
                }
            }
            out.flush();
        }
        try (RandomAccessFile raf = new RandomAccessFile(tmp, "rw")) {
            raf.getFD().sync();
        }
    }

    /** Parses an RGSSAD v3 TOC: path -> {offset, size, fileKey}. */
    static Map<String, long[]> parseRgss3aToc(File archive) throws Exception {
        Map<String, long[]> entries = new HashMap<>();
        try (RandomAccessFile raf = new RandomAccessFile(archive, "r")) {
            byte[] header = new byte[8];
            raf.readFully(header);
            if (!"RGSSAD".equals(new String(header, 0, 6, StandardCharsets.ISO_8859_1))
                    || header[7] != 3) {
                throw new IOException("Bukan arsip RGSSAD v3.");
            }
            int seed = readU32(raf);
            int tocKey = seed * 9 + 3;
            while (true) {
                long offset = (readU32(raf) ^ tocKey) & 0xffffffffL;
                long size = (readU32(raf) ^ tocKey) & 0xffffffffL;
                int fileKey = readU32(raf) ^ tocKey;
                int nameLen = readU32(raf) ^ tocKey;
                if (offset == 0) {
                    break;
                }
                if (nameLen <= 0 || nameLen > 4096 || size < 0
                        || offset + size > raf.length()) {
                    throw new IOException("TOC arsip rusak.");
                }
                byte[] name = new byte[nameLen];
                raf.readFully(name);
                for (int i = 0; i < nameLen; i++) {
                    name[i] ^= (byte) ((tocKey >> ((i % 4) * 8)) & 0xff);
                }
                String path = new String(name, StandardCharsets.UTF_8).replace('\\', '/');
                validateEntryPath(path);
                entries.put(path, new long[]{offset, size, fileKey});
                if (entries.size() > MAX_ZIP_ENTRIES) {
                    throw new IOException("Terlalu banyak entri arsip.");
                }
            }
        }
        return entries;
    }

    // -------------------------------------------------------------- rollback

    public static void rollback(File gameDir, Progress progress) throws Exception {
        File archive = new File(gameDir, ARCHIVE_NAME);
        File backup = new File(gameDir, BACKUP_NAME);
        if (!backup.isFile()) {
            throw new IOException("Backup original tidak ditemukan.");
        }
        String backupSha = sha256(backup);
        String expected = SUPPORTED_SOURCE_SHA256;
        File state = new File(gameDir, STATE_NAME);
        if (state.isFile()) {
            try {
                JSONObject o = new JSONObject(new String(readAll(state), StandardCharsets.UTF_8));
                expected = o.optString("source_sha256", expected);
            } catch (Exception ignored) {
                // fall through to the supported-original hash
            }
        }
        if (!expected.equalsIgnoreCase(backupSha)) {
            throw new IOException("Hash backup original tidak cocok; rollback dibatalkan.");
        }
        if (progress != null) {
            progress.onProgress("Mengembalikan arsip original…");
        }
        File tmp = new File(gameDir, ARCHIVE_NAME + ".rollback.tmp");
        try {
            copyFile(backup, tmp);
            if (!backupSha.equals(sha256(tmp))) {
                throw new IOException("Salinan rollback gagal diverifikasi.");
            }
            moveReplace(tmp, archive);
        } finally {
            if (tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        if (state.exists()) {
            //noinspection ResultOfMethodCallIgnored
            state.delete();
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void validateZipEntries(ZipFile zip, Map<String, ZipEntry> out)
            throws IOException {
        Enumeration<? extends ZipEntry> en = zip.entries();
        int count = 0;
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (++count > MAX_ZIP_ENTRIES) {
                throw new IOException("Paket patch berisi terlalu banyak file.");
            }
            String name = e.getName();
            if (name.startsWith("/") || name.contains("..") || name.contains("\\")
                    || name.contains(":")) {
                throw new IOException("Path tidak aman di paket patch: " + name);
            }
            if (!e.isDirectory()) {
                if (e.getSize() > 64L * 1024L * 1024L) {
                    throw new IOException("File patch terlalu besar: " + name);
                }
                out.put(name, e);
            }
        }
    }

    private static void validateEntryPath(String path) throws IOException {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.contains("..")
                || path.contains("\\") || path.contains(":")) {
            throw new IOException("Path entri tidak aman: " + path);
        }
    }

    /**
     * Copies while XOR-crypting with the RGSSAD per-file key stream.
     * When decryptKey differs, input is decrypted with it and re-encrypted
     * with encryptKey in one pass; the digest covers the plain bytes.
     */
    private static long cryptCopy(InputStream in, OutputStream out, int encryptKey,
                                  MessageDigest digest) throws IOException {
        return cryptCopy(in, out, encryptKey, digest, encryptKey, true);
    }

    private static long cryptCopy(InputStream in, OutputStream out, int decryptKey,
                                  MessageDigest digest, int encryptKey) throws IOException {
        return cryptCopy(in, out, decryptKey, digest, encryptKey, false);
    }

    private static long cryptCopy(InputStream in, OutputStream out, int decryptKey,
                                  MessageDigest digest, int encryptKey, boolean plainInput)
            throws IOException {
        byte[] buf = new byte[BUFFER];
        long total = 0;
        int dk = decryptKey;
        int ek = encryptKey;
        int blockPos = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            for (int i = 0; i < n; i++) {
                int plain = buf[i] & 0xff;
                if (!plainInput) {
                    plain ^= (dk >> (blockPos * 8)) & 0xff;
                }
                digest.update((byte) plain);
                buf[i] = (byte) (plain ^ ((ek >> (blockPos * 8)) & 0xff));
                blockPos++;
                if (blockPos == 4) {
                    blockPos = 0;
                    dk = dk * 7 + 3;
                    ek = ek * 7 + 3;
                }
            }
            out.write(buf, 0, n);
            total += n;
        }
        return total;
    }

    private static final class BoundedInputStream extends InputStream {
        private final RandomAccessFile raf;
        private long remaining;

        BoundedInputStream(RandomAccessFile raf, long length) {
            this.raf = raf;
            this.remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int b = raf.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int n = raf.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }
    }

    public static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[BUFFER];
            int n;
            while ((n = in.read(buf)) >= 0) {
                digest.update(buf, 0, n);
            }
        }
        return hex(digest.digest());
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }

    private static int readU32(RandomAccessFile raf) throws IOException {
        int b0 = raf.read();
        int b1 = raf.read();
        int b2 = raf.read();
        int b3 = raf.read();
        if ((b0 | b1 | b2 | b3) < 0) {
            throw new IOException("EOF saat membaca TOC.");
        }
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    private static void writeU32(OutputStream out, int v) throws IOException {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
        out.write((v >> 16) & 0xff);
        out.write((v >> 24) & 0xff);
    }

    private static byte[] readAll(File file) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            return readAll(in, 1024 * 1024);
        }
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            bos.write(buf, 0, n);
            if (bos.size() > limit) {
                throw new IOException("File terlalu besar.");
            }
        }
        return bos.toByteArray();
    }

    private static void writeAll(File file, byte[] data) throws IOException {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            out.write(data);
        }
        moveReplace(tmp, file);
    }

    private static void copyFile(File from, File to) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(from));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(to))) {
            byte[] buf = new byte[BUFFER];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        try (RandomAccessFile raf = new RandomAccessFile(to, "rw")) {
            raf.getFD().sync();
        }
    }

    private static void moveReplace(File from, File to) throws IOException {
        try {
            Files.move(from.toPath(), to.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}

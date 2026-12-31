package id.portify.blacksouls.patch;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Environment;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Patch Bahasa Indonesia" screen: shows the imported game's patch state,
 * applies the patch package embedded in the APK assets, and can roll back
 * to the original archive. No network access is involved.
 */
public final class PatchActivity extends Activity {
    public static final String EXTRA_GAME_DIR = "game_dir";
    private static final String ASSET_PATCH = "black-souls-id-patch.zip";
    private static final String ASSET_PATCH_SHA256 =
            "f962a46307151672a731cfcc54d072f90320d3780d928683fd5484925a74a501";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private TextView statusView;
    private Button installButton;
    private Button rollbackButton;
    private ProgressBar progressBar;
    private File gameDir;

    /**
     * The launcher auto-launches the bundled game on resume. Keep that only
     * once the Indonesian patch is installed (or no game is imported yet);
     * before that, stay on the launcher so the user can import the game and
     * open this patch screen from the drawer.
     */
    public static boolean shouldAutoLaunch(Context context) {
        File dir = findGameDir(context, null);
        if (dir == null) {
            return true;
        }
        return new File(dir, PatchEngine.STATE_NAME).isFile();
    }

    static File findGameDir(Context context, String explicit) {
        if (explicit != null && new File(explicit, PatchEngine.ARCHIVE_NAME).isFile()) {
            return new File(explicit);
        }
        File traditional = new File(
                new File(Environment.getExternalStorageDirectory(), "mkxp-z"), "BLACK SOULS");
        if (new File(traditional, PatchEngine.ARCHIVE_NAME).isFile()) {
            return traditional;
        }
        File internal = new File(new File(context.getFilesDir(), "games"), "BLACK SOULS");
        if (new File(internal, PatchEngine.ARCHIVE_NAME).isFile()) {
            return internal;
        }
        File found = scanForArchive(new File(context.getFilesDir(), "games"));
        if (found != null) {
            return found;
        }
        return scanForArchive(new File(Environment.getExternalStorageDirectory(), "mkxp-z"));
    }

    private static File scanForArchive(File parent) {
        File[] children = parent == null ? null : parent.listFiles();
        if (children == null) {
            return null;
        }
        for (File child : children) {
            if (child.isDirectory()
                    && new File(child, PatchEngine.ARCHIVE_NAME).isFile()) {
                return child;
            }
        }
        return null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        gameDir = findGameDir(this, getIntent().getStringExtra(EXTRA_GAME_DIR));

        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Patch Bahasa Indonesia");
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title);

        TextView intro = new TextView(this);
        intro.setText("Pasang patch terjemahan Indonesia untuk copy Black Souls "
                + "milikmu sendiri. Arsip original dibackup sekali dan patch "
                + "bisa dihapus kapan saja. Save tidak disentuh. Sebagian kecil "
                + "teks memang tetap bahasa Inggris.");
        intro.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(intro);

        statusView = new TextView(this);
        statusView.setTextColor(Color.DKGRAY);
        statusView.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(statusView);


        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar);

        installButton = new Button(this);
        installButton.setText("Pasang Patch Bahasa Indonesia");
        installButton.setOnClickListener(v -> installEmbeddedPatch());
        root.addView(installButton);

        rollbackButton = new Button(this);
        rollbackButton.setText("Hapus Patch (kembalikan original)");
        rollbackButton.setOnClickListener(v -> rollback());
        root.addView(rollbackButton);

        Button refreshButton = new Button(this);
        refreshButton.setText("Periksa Ulang");
        refreshButton.setOnClickListener(v -> refreshStatus());
        root.addView(refreshButton);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private void setBusy(boolean busy) {
        runOnUiThread(() -> {
            progressBar.setVisibility(busy ? View.VISIBLE : View.GONE);
            installButton.setEnabled(!busy);
            rollbackButton.setEnabled(!busy);
        });
    }

    private void setStatus(String text) {
        runOnUiThread(() -> statusView.setText(text));
    }

    private void refreshStatus() {
        if (gameDir == null) {
            gameDir = findGameDir(this, null);
        }
        if (gameDir == null) {
            setStatus("Game belum ditemukan. Import dulu copy original Black Souls "
                    + "lewat menu Import, lalu kembali ke sini.");
            installButton.setEnabled(false);
            rollbackButton.setEnabled(false);
            return;
        }
        setBusy(true);
        executor.execute(() -> {
            try {
                PatchEngine.Status s = PatchEngine.inspect(gameDir);
                StringBuilder sb = new StringBuilder();
                sb.append("Folder game: ").append(gameDir.getAbsolutePath()).append('\n');
                if (s.patchInstalled) {
                    sb.append("Patch Bahasa Indonesia terpasang");
                    if (s.patchVersion != null) {
                        sb.append(" (versi ").append(s.patchVersion).append(')');
                    }
                    sb.append(".\n");
                } else if (s.supportedOriginal) {
                    sb.append("Arsip original dikenal dan didukung patch.\n");
                } else {
                    sb.append("Arsip ini tidak dikenal patch (hash berbeda). "
                            + "Patch hanya untuk versi original yang didukung; "
                            + "game tetap bisa dimainkan apa adanya.\n");
                }
                sb.append("Backup original: ")
                        .append(s.backupPresent ? "ada" : "belum ada").append('\n');
                sb.append("SHA-256 arsip: ").append(s.archiveSha256);
                setStatus(sb.toString());
                runOnUiThread(() -> {
                    installButton.setEnabled(s.supportedOriginal || s.backupPresent);
                    rollbackButton.setEnabled(s.backupPresent);
                });
            } catch (Exception e) {
                setStatus("Gagal memeriksa game: " + e.getMessage());
            } finally {
                setBusy(false);
            }
        });
    }

    private void installEmbeddedPatch() {
        if (gameDir == null) {
            Toast.makeText(this, "Game belum ditemukan.", Toast.LENGTH_SHORT).show();
            return;
        }
        setBusy(true);
        executor.execute(() -> {
            try {
                File cache = new File(getCacheDir(), "patch");
                //noinspection ResultOfMethodCallIgnored
                cache.mkdirs();
                File zip = new File(cache, ASSET_PATCH);
                setStatus("Menyiapkan patch tertanam…");
                try (InputStream in = getAssets().open(ASSET_PATCH);
                     OutputStream out = new FileOutputStream(zip)) {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                }
                if (!ASSET_PATCH_SHA256.equals(PatchEngine.sha256(zip))) {
                    throw new IllegalStateException(
                            "SHA-256 patch tertanam tidak cocok.");
                }
                setStatus("Patch tertanam terverifikasi. "
                        + "Memverifikasi manifest dan menerapkan…");
                String version = PatchEngine.apply(gameDir, zip, this::setStatus);
                setStatus("Patch Bahasa Indonesia versi " + version
                        + " terpasang. Selamat bermain!");
                runOnUiThread(() -> Toast.makeText(this,
                        "Patch Indonesia terpasang", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                setStatus("Gagal: " + e.getMessage());
            } finally {
                setBusy(false);
                refreshStatus();
            }
        });
    }

    private void rollback() {
        if (gameDir == null) {
            return;
        }
        setBusy(true);
        executor.execute(() -> {
            try {
                PatchEngine.rollback(gameDir, this::setStatus);
                setStatus("Patch dihapus. Arsip original sudah dikembalikan.");
            } catch (Exception e) {
                setStatus("Rollback gagal: " + e.getMessage());
            } finally {
                setBusy(false);
                refreshStatus();
            }
        });
    }
}

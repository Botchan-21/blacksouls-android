package id.portify.blacksouls.patch;

import android.app.Activity;
import android.content.Intent;

/** Drawer entry point injected into the recovered launcher. */
public final class PatchLauncher implements Runnable {
    private final Activity activity;

    public PatchLauncher(Activity activity) {
        this.activity = activity;
    }

    @Override
    public void run() {
        activity.startActivity(new Intent(activity, PatchActivity.class));
    }
}

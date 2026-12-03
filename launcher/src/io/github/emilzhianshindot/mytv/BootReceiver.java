package io.github.emilzhianshindot.mytv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Build.VERSION.SDK_INT >= 29 || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || !LauncherSettings.preferences(context).getBoolean("boot", false)
                || LauncherSettings.isHome(context)) return;
        try {
            context.startActivity(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ignored) {
            // OEM startup restrictions can still apply.
        }
    }
}

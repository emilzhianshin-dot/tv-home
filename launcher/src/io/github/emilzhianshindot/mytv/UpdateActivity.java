package io.github.emilzhianshindot.mytv;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class UpdateActivity extends Activity {
    private TextView status, changes;
    private Button check, download, install;
    private ReleaseUpdate release;
    private boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int inset = (int) (24 * getResources().getDisplayMetrics().density);
        form.setPadding(inset, inset, inset, inset);
        scroll.addView(form);
        setContentView(scroll);

        TextView heading = new TextView(this);
        heading.setText("Обновление приложения");
        heading.setTextSize(24);
        form.addView(heading);
        status = new TextView(this);
        form.addView(status);
        check = button(form, "Проверить обновления", () -> run(false));
        download = button(form, "Скачать обновление", () -> run(true));
        install = button(form, "Установить обновление", this::install);
        Button auto = button(form, "", () -> {});
        updateAutoLabel(auto);
        auto.setOnClickListener(v -> {
            boolean enabled = LauncherSettings.preferences(this).getBoolean("auto_update", false);
            LauncherSettings.preferences(this).edit().putBoolean("auto_update", !enabled).apply();
            updateAutoLabel(auto);
        });
        changes = new TextView(this);
        form.addView(changes);
        button(form, "Назад", this::finish);
        showStatus(LauncherSettings.preferences(this).getString("latest_tag", "ещё не проверена"));
        refreshButtons();
        check.requestFocus();
    }

    private Button button(LinearLayout form, String title, Runnable action) {
        Button result = new Button(this);
        result.setText(title);
        result.setAllCaps(false);
        result.setOnClickListener(v -> action.run());
        form.addView(result);
        return result;
    }

    private void updateAutoLabel(Button button) {
        button.setText("Автопроверка при запуске: " +
                (LauncherSettings.preferences(this).getBoolean("auto_update", false) ? "включена" : "выключена"));
    }

    private void showStatus(String latest) {
        status.setText("Текущая версия: " + ReleaseUpdate.current(this).versionName
                + "\nПоследняя доступная версия: " + latest);
    }

    private void refreshButtons() {
        check.setEnabled(!busy);
        download.setEnabled(!busy && release != null
                && release.code > ReleaseUpdate.current(this).versionCode);
        install.setEnabled(!busy && ReleaseUpdate.apk(this).isFile());
    }

    private void run(boolean downloading) {
        if (busy) return;
        busy = true;
        refreshButtons();
        changes.setText(downloading ? "Загрузка и проверка APK…" : "Проверка GitHub Releases…");
        Context context = getApplicationContext();
        ReleaseUpdate selected = release;
        new Thread(() -> {
            ReleaseUpdate result = selected;
            String message;
            try {
                if (downloading) {
                    selected.download(context);
                    message = "APK проверен. Теперь его можно установить.\n\n" + selected.notes;
                } else {
                    result = ReleaseUpdate.latest(context);
                    message = "История изменений последнего выпуска\n\n" + result.notes;
                    if (result.code <= ReleaseUpdate.current(context).versionCode) {
                        message = "Установлена актуальная версия.\n\n" + message;
                    }
                }
            } catch (Exception e) {
                message = e instanceof ReleaseUpdate.InvalidUpdate ? e.getMessage()
                        : "Не удалось связаться с GitHub или сохранить файл. Проверьте сеть и свободное место.";
            }
            ReleaseUpdate found = result;
            String body = message;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                release = found;
                if (found != null) showStatus(found.tag);
                changes.setText(body);
                refreshButtons();
                if (downloading && install.isEnabled()) install.requestFocus();
                else if (download.isEnabled()) download.requestFocus();
                else check.requestFocus();
            });
        }, "tvhome-update").start();
    }

    private void install() {
        try {
            ReleaseUpdate.verifyStaged(this);
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
                changes.setText("Разрешите установку из «Мой ТВ», затем вернитесь и снова нажмите «Установить обновление».");
                return;
            }
            Uri apk = UpdateApkProvider.URI;
            Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE).setData(apk)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri("APK", apk));
            startActivity(intent);
        } catch (ReleaseUpdate.InvalidUpdate e) {
            changes.setText(e.getMessage());
        } catch (RuntimeException e) {
            changes.setText("Телевизор не открыл системный установщик или настройки установки.");
        }
    }

    static void checkIfEnabled(Activity activity) {
        Context context = activity.getApplicationContext();
        android.content.SharedPreferences prefs = LauncherSettings.preferences(context);
        long now = System.currentTimeMillis();
        long lastCheck = prefs.getLong("last_check", 0);
        if (!prefs.getBoolean("auto_update", false)
                || (lastCheck <= now && now - lastCheck < 86400000L)) return;
        prefs.edit().putLong("last_check", now).apply();
        new Thread(() -> {
            try {
                ReleaseUpdate update = ReleaseUpdate.latest(context);
                if (update.code > ReleaseUpdate.current(context).versionCode) {
                    activity.runOnUiThread(() -> {
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            Toast.makeText(context, "Доступно обновление «Мой ТВ»: " + update.tag, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            } catch (Exception ignored) {
                // Optional network checks never interrupt Home.
            }
        }, "tvhome-release-check").start();
    }
}

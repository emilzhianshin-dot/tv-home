package com.mihir.tvhome;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.View;

public final class LauncherSettings extends Activity {
    private static final String[] MODES = {"Автоматический", "Облегчённый", "Стандартный"};
    private String[] options;

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("launcher_options", MODE_PRIVATE);
    }

    static ActivityManager.MemoryInfo memory(Context context) {
        ActivityManager manager = (ActivityManager) context.getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        return info;
    }

    static boolean light(Context context) {
        int mode = preferences(context).getInt("performance", 0);
        ActivityManager manager = (ActivityManager) context.getSystemService(ACTIVITY_SERVICE);
        return mode == 1 || (mode == 0 &&
                (manager.isLowRamDevice() || memory(context).totalMem <= 1536L * 1024 * 1024));
    }

    static boolean isHome(Context context) {
        ResolveInfo result = context.getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return result != null && result.activityInfo != null
                && context.getPackageName().equals(result.activityInfo.packageName);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new View(this));
        options = new String[]{"Сделать лаунчером по умолчанию", "Вернуть стандартный лаунчер",
                "Автозапуск при включении телевизора", "Проверить статус основного лаунчера",
                "Режим производительности", "Обновление приложения", "Настройки телевизора", "ADB и оптимизация системы", "Первоначальная настройка"};
        new AlertDialog.Builder(this).setTitle("Настройки ТВ Главная").setItems(options, (d, which) -> {
            switch (which) {
                case 0: chooseHome(false); break;
                case 1: chooseHome(true); break;
                case 2: boot(); break;
                case 3: status(); break;
                case 4: performance(); break;
                case 5: startActivity(new Intent(this, UpdateActivity.class)); finish(); break;
                case 6:
                    if (!open(new Intent(Settings.ACTION_SETTINGS), true)) {
                        message("Настройки телевизора", "Телевизор не открыл системные настройки.");
                    }
                    break;
                case 7: startActivity(new Intent(this, SystemOptimizationActivity.class)); finish(); break;
                default: message("Первоначальная настройка",
                        "Скопируйте APK на флешку и откройте его в файловом менеджере телевизора. Разрешите установку из этого источника, если Android попросит. Откройте «ТВ Главная» из списка приложений. Кнопка с четырьмя квадратами открывает каталог. Удерживайте OK на приложении, чтобы добавить его в избранное.");
            }
        }).setNegativeButton("Назад", (d, w) -> finish()).setOnCancelListener(d -> finish()).show();
    }

    private void chooseHome(boolean restore) {
        if (!restore && Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = getSystemService(RoleManager.class);
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
                if (open(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), false)) return;
            }
        }
        String hint = restore
                ? "В системном списке главных экранов выберите лаунчер производителя."
                : "В системном списке главных экранов выберите «ТВ Главная».";
        new AlertDialog.Builder(this).setTitle(restore ? options[1] : options[0])
                .setMessage(hint + "\n\nЕсли такого меню нет, прошивка может ограничивать смену главного экрана. «ТВ Главная» доступна в списке приложений.")
                .setPositiveButton("Открыть настройки Android", (d, w) -> {
                    if (!open(new Intent(Settings.ACTION_HOME_SETTINGS), true)
                            && !open(new Intent(Settings.ACTION_SETTINGS), true)) {
                        message("Настройки недоступны", hint);
                    }
                }).setNegativeButton("Назад", (d, w) -> finish()).setOnCancelListener(d -> finish()).show();
    }

    private boolean open(Intent intent, boolean close) {
        try {
            startActivityForResult(intent, 1);
            if (close) finish();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 1) status();
    }

    private void boot() {
        if (Build.VERSION.SDK_INT >= 29) {
            message(options[2], "При включении Android открывает выбранный главный экран. Современные версии Android ограничивают самостоятельное открытие приложений из фона. Выберите «ТВ Главная» главным экраном, если телевизор поддерживает эту настройку.");
            return;
        }
        boolean enabled = preferences(this).getBoolean("boot", false);
        new AlertDialog.Builder(this).setTitle(options[2])
                .setMessage("Дополнительный запуск после полной загрузки Android. На некоторых прошивках и при выходе из сна приложение может не открыться автоматически.")
                .setSingleChoiceItems(new String[]{"Выключен", "Включён"}, enabled ? 1 : 0, (d, i) -> {
                    boolean start = i == 1;
                    preferences(this).edit().putBoolean("boot", start).apply();
                    getPackageManager().setComponentEnabledSetting(new ComponentName(this, BootReceiver.class),
                            start ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP);
                    d.dismiss();
                    finish();
                }).setNegativeButton("Назад", (d, w) -> finish()).setOnCancelListener(d -> finish()).show();
    }

    private void status() {
        DisplayMetrics display = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(display);
        message(options[3], (isHome(this) ? "ТВ Главная выбрана основным лаунчером."
                : "ТВ Главная сейчас не выбрана основным лаунчером.")
                + "\nAndroid " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nТекущий режим экрана: " + display.widthPixels + " × " + display.heightPixels
                + "\nДоступная системе ОЗУ: " + memory(this).totalMem / (1024 * 1024) + " МБ"
                + "\nПроизводительность: " + (light(this) ? "облегчённый режим" : "стандартный режим"));
    }

    private void performance() {
        new AlertDialog.Builder(this).setTitle(options[4])
                .setSingleChoiceItems(MODES, preferences(this).getInt("performance", 0), (d, i) -> {
                    preferences(this).edit().putInt("performance", i).apply();
                    d.dismiss();
                    finish();
                }).setNegativeButton("Назад", (d, w) -> finish()).setOnCancelListener(d -> finish()).show();
    }

    private void message(String title, String body) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(body)
                .setPositiveButton("Закрыть", (d, w) -> finish()).setOnCancelListener(d -> finish()).show();
    }
}

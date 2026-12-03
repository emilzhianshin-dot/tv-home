package io.github.emilzhianshindot.mytv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SystemOptimization {
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
    private static final Pattern STATE = Pattern.compile("(?m)^\\s*User 0:.*?\\benabled=([01])(?:\\s|$)");
    private static final String[] TCL_PROMOTIONS = {"com.tcl.messagebox", "com.tcl.esticker", "com.tcl.partnercustomizer"};
    private final Context context;

    SystemOptimization(Context context) { this.context = context.getApplicationContext(); }

    String profile() {
        return tclG07() ? "TCL G07 — рекламные пакеты"
                : Build.MANUFACTURER + " " + Build.MODEL + " — только анализ";
    }

    private boolean tclG07() {
        return ("TCL".equalsIgnoreCase(Build.MANUFACTURER) || "TCL".equalsIgnoreCase(Build.BRAND))
                && "G07".equalsIgnoreCase(Build.DEVICE) && "RP1A.200622.001".equals(Build.ID);
    }

    private String shell(String command) throws Exception {
        try (LocalAdb adb = new LocalAdb(context, 5555)) {
            return adb.shell(command);
        }
    }

    private SharedPreferences backup() {
        return context.getSharedPreferences("system_optimization_restore", Context.MODE_PRIVATE);
    }

    List<String> recorded() { return new ArrayList<>(new TreeSet<>(backup().getAll().keySet())); }

    Set<String> packages(String flags) throws Exception {
        String result = shell("pm list packages --user 0 " + flags);
        Set<String> packages = new TreeSet<>();
        for (String line : result.split("\\r?\\n")) {
            if (!line.startsWith("package:")) continue;
            String name = line.substring(8).trim();
            if (PACKAGE.matcher(name).matches()) packages.add(name);
        }
        if (packages.isEmpty() && !result.trim().isEmpty()) throw new IOException("Список пакетов недоступен.");
        return packages;
    }

    List<String> candidates() throws Exception {
        List<String> result = new ArrayList<>();
        if (!tclG07()) return result;
        Set<String> enabled = packages("-s -e");
        for (String name : TCL_PROMOTIONS) if (enabled.contains(name)) result.add(name);
        return result;
    }

    synchronized void disable(String name) throws Exception {
        if (!candidates().contains(name)) throw new IOException("Пакет не разрешён для этого устройства.");
        Matcher state = STATE.matcher(shell("dumpsys package " + name));
        if (!state.find()) throw new IOException("Исходное состояние неизвестно. Изменение отменено.");
        if (!backup().contains(name) && !backup().edit().putInt(name, Integer.parseInt(state.group(1))).commit()) {
            throw new IOException("Не удалось сохранить состояние. Пакет не изменён.");
        }
        shell("pm disable-user --user 0 " + name);
        if (!packages("-s -d").contains(name)) throw new IOException("Отключение не подтверждено. Запись восстановления сохранена.");
    }

    synchronized void restore(String name) throws Exception {
        if (!PACKAGE.matcher(name).matches() || !backup().contains(name)) throw new IOException("Запись восстановления отсутствует.");
        if (packages("-s -d").contains(name)) {
            int state = backup().getInt(name, -1);
            if (state < 0 || state > 1) throw new IOException("Исходное состояние повреждено.");
            shell("pm " + (state == 0 ? "default-state" : "enable") + " --user 0 " + name);
            Matcher restored = STATE.matcher(shell("dumpsys package " + name));
            if (!restored.find() || Integer.parseInt(restored.group(1)) != state || !packages("-s -e").contains(name)) {
                throw new IOException("Восстановление не подтверждено.");
            }
        } else if (!packages("-s -e").contains(name)) {
            throw new IOException("Исходный пакет не найден.");
        } else {
            Matcher current = STATE.matcher(shell("dumpsys package " + name));
            if (!current.find() || Integer.parseInt(current.group(1)) != backup().getInt(name, -1)) {
                throw new IOException("Пакет уже изменён извне. Исходная запись сохранена.");
            }
        }
        if (!backup().edit().remove(name).commit()) throw new IOException("Не удалось обновить журнал восстановления.");
    }
}

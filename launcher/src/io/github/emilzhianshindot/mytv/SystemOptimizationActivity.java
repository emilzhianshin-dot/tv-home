package io.github.emilzhianshindot.mytv;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class SystemOptimizationActivity extends Activity {
    private SystemOptimization optimization;
    private TextView status;
    private Button probe, inspect, disable, restore, restoreAll;
    private boolean connected, busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        optimization = new SystemOptimization(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int inset = (int) (24 * getResources().getDisplayMetrics().density);
        form.setPadding(inset, inset, inset, inset);
        scroll.addView(form);
        setContentView(scroll);

        TextView heading = new TextView(this);
        heading.setText("ADB и оптимизация системы");
        heading.setTextSize(24);
        form.addView(heading);
        status = new TextView(this);
        form.addView(status);
        probe = button(form, "Проверить подключение", this::probe);
        inspect = button(form, "Системные приложения", this::inspect);
        disable = button(form, "Компоненты для отключения", this::selectToDisable);
        restore = button(form, "Восстановить приложение", this::selectToRestore);
        restoreAll = button(form, "Отменить все изменения", this::confirmRestoreAll);
        button(form, "Подключение и инструкции", this::instructions);
        button(form, "Назад", this::finish);
        showStatus("Подключение ещё не проверено.");
        refresh();
        probe.requestFocus();
    }

    private Button button(LinearLayout form, String title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setOnClickListener(v -> action.run());
        form.addView(button);
        return button;
    }

    private void refresh() {
        probe.setEnabled(!busy);
        inspect.setEnabled(connected && !busy);
        disable.setEnabled(connected && !busy);
        boolean recorded = !optimization.recorded().isEmpty();
        restore.setEnabled(connected && recorded && !busy);
        restoreAll.setEnabled(connected && recorded && !busy);
    }

    private void showStatus(String text) {
        status.setText(text + "\nПрофиль: " + optimization.profile()
                + "\nЗаписей для восстановления: " + optimization.recorded().size());
    }

    private void probe() {
        execute(() -> {
            int count = optimization.packages("-s").size();
            if (count == 0) throw new IOException("ADB вернул пустой список системных приложений.");
            return () -> {
                connected = true;
                showStatus("ADB доступен на этом телевизоре. Системных пакетов: " + count + ".");
            };
        });
    }

    private void inspect() {
        execute(() -> {
            Set<String> all = optimization.packages("-s");
            Set<String> disabled = optimization.packages("-s -d");
            List<String> rows = new ArrayList<>();
            for (String name : all) rows.add(name + (disabled.contains(name) ? " — отключён" : " — включён"));
            return () -> new AlertDialog.Builder(this).setTitle("Системные приложения (" + rows.size() + ")")
                    .setItems(rows.toArray(new String[0]), null).setNegativeButton("Закрыть", null).show();
        });
    }

    private void selectToDisable() {
        execute(() -> {
            List<String> items = optimization.candidates();
            return () -> {
                if (items.isEmpty()) {
                    message("Компоненты для отключения",
                            "Для этой прошивки нет разрешённых пакетов либо они уже отключены. Доступен просмотр системных приложений.");
                    return;
                }
                choose("Компоненты для отключения", items, name -> confirm(
                        "Отключить " + name + "?", "Исходное состояние будет сохранено. Пакет можно восстановить из этого меню.",
                        () -> change(name, false)));
            };
        });
    }

    private void selectToRestore() {
        choose("Восстановить приложение", optimization.recorded(), name ->
                confirm("Восстановить " + name + "?", "Будет возвращено сохранённое состояние.",
                        () -> change(name, true)));
    }

    private void change(String name, boolean restoring) {
        execute(() -> {
            if (restoring) optimization.restore(name); else optimization.disable(name);
            return () -> showStatus(restoring ? "Пакет восстановлен: " + name : "Пакет отключён: " + name);
        });
    }

    private void confirmRestoreAll() {
        confirm("Отменить все изменения?", "Лаунчер восстановит пакеты из своего журнала.",
                () -> execute(() -> {
                    List<String> errors = new ArrayList<>();
                    for (String name : optimization.recorded()) {
                        try {
                            optimization.restore(name);
                        } catch (Exception e) {
                            errors.add(name);
                        }
                    }
                    return () -> showStatus(errors.isEmpty() ? "Все сохранённые изменения отменены."
                            : "Остались записи для повторного восстановления: " + android.text.TextUtils.join(", ", errors));
                }));
    }

    private interface Task { Runnable run() throws Exception; }
    private interface Selection { void select(String name); }

    private void execute(Task task) {
        if (busy) return;
        busy = true;
        showStatus("Выполняется запрос ADB. При необходимости подтвердите подключение на телевизоре.");
        refresh();
        new Thread(() -> {
            Runnable result;
            try {
                result = task.run();
            } catch (Exception e) {
                String detail = e.getMessage();
                result = () -> {
                    connected = false;
                    showStatus(detail != null && !detail.isEmpty() && detail.charAt(0) >= 'А'
                            ? detail : "ADB недоступен или запрос отклонён. Проверьте отладку и разрешение, затем повторите проверку.");
                };
            }
            Runnable finishTask = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                showStatus(connected ? "Последний запрос ADB выполнен." : "ADB не подключён.");
                finishTask.run();
                refresh();
                if (getCurrentFocus() == null) probe.requestFocus();
            });
        }, "tvhome-local-adb").start();
    }

    private void choose(String title, List<String> items, Selection action) {
        new AlertDialog.Builder(this).setTitle(title).setItems(items.toArray(new String[0]),
                (dialog, index) -> action.select(items.get(index))).setNegativeButton("Отмена", null).show();
    }

    private void confirm(String title, String body, Runnable action) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(body)
                .setPositiveButton("Подтвердить", (d, w) -> action.run()).setNegativeButton("Отмена", null).show();
    }

    private void message(String title, String body) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("Закрыть", null).show();
    }

    private void instructions() {
        new AlertDialog.Builder(this).setTitle("Подключение и инструкции").setItems(
                new String[]{"Сетевой ADB на старом Android", "Беспроводная отладка с кодом", "Подключение по USB с компьютера"},
                (d, item) -> {
                    switch (item) {
                        case 0:
                            message("Сетевой ADB", "Если прошивка поддерживает сетевой ADB на порту 5555, включите его в параметрах разработчика. Нажмите «Проверить подключение» и подтвердите запрос Android. Лаунчер проверяет ADB только на этом телевизоре. После работы выключите отладку.");
                            break;
                        case 1:
                            message("Беспроводная отладка с кодом", "На совместимом Android 11 и новее откройте «Для разработчиков → Беспроводная отладка → Сопряжение устройства с помощью кода». На компьютере с Android Platform-Tools выполните adb pair IP:ПОРТ и введите код. Затем выполните adb connect IP:ПОРТ, используя порт подключения с основного экрана беспроводной отладки. Этот режим подключается через компьютер.");
                            break;
                        default:
                            message("Подключение по USB", "Установите Android Platform-Tools на компьютер. Включите «Отладку по USB» и подключите телевизор кабелем передачи данных, если у модели есть USB-интерфейс для отладки. Выполните adb devices и подтвердите разрешение на телевизоре. Обычный USB-разъём для флешек может не поддерживать подключение к ПК.");
                    }
                }).setNegativeButton("Закрыть", null).show();
    }
}

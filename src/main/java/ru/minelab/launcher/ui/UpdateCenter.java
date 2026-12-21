package ru.minelab.launcher.ui;

import ru.minelab.launcher.minecraft.*;

import javax.swing.*;
import java.util.Set;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/** All selection and preference access is on the EDT. Scans only see immutable inputs. */
final class UpdateCenter {
    private final LauncherPanel ui;
    final ModUpdates service;
    private final Timer debounce = new Timer(1800, e -> scan());
    private final Timer periodic = new Timer(4 * 60 * 60 * 1000, e -> scan());
    private SwingWorker<ModUpdates.Report, Void> active;
    private Set<String> available = Set.of();

    UpdateCenter(LauncherPanel ui, ModInstaller installer) {
        this.ui = ui;
        service = new ModUpdates(installer);
        debounce.setRepeats(false);
        periodic.start();
        ui.versions.addActionListener(e -> selectionChanged());
        ui.loaders.addActionListener(e -> selectionChanged());
        ui.instances.addActionListener(e -> selectionChanged());
        selectionChanged();
    }

    void selectionChanged() {
        cancel();
        available = Set.of();
        ui.camp.catalog.setText("Моды");
        ui.camp.catalog.setToolTipText("Каталог модов");
        if (ui.config.activeMods().checkUpdates) debounce.restart();
    }

    private void scan() {
        if (ui.isBusy() || !ui.isShowing() || !ui.config.activeMods().checkUpdates
                || !(ui.versions.getSelectedItem() instanceof MinecraftVersion v)
                || !(ui.loaders.getSelectedItem() instanceof LoaderType loader) || !loader.supportsMods()) return;
        cancel();
        var game = ui.config.gameDirectory();
        active = new SwingWorker<>() {
            @Override protected ModUpdates.Report doInBackground() throws Exception {
                return service.check(game, v.id(), loader, false);
            }
            @Override protected void done() {
                if (active != this || isCancelled()) return;
                active = null;
                if (ui.isBusy() || !game.equals(ui.config.gameDirectory())) return;
                try {
                    display(get());
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException unavailable) {
                    ui.camp.catalog.setToolTipText("Не удалось проверить обновления. Проверку можно повторить вручную.");
                }
            }
        };
        active.execute();
    }

    void display(ModUpdates.Report report) {
        var prefs = ui.config.activeMods();
        available = report.updates().stream().filter(u -> prefs.offer(u.key(), u.target()))
                .map(ModUpdates.Update::key).collect(Collectors.toUnmodifiableSet());
        ui.camp.catalog.setText(available.isEmpty() ? "Моды" : "Моды  (" + available.size() + ")");
        ui.camp.catalog.setToolTipText(available.isEmpty() ? "Каталог модов" : "Доступны обновления для выбранной сборки");
    }

    Set<String> available() { return available; }

    void cancel() {
        debounce.stop();
        if (active != null) active.cancel(true);
        active = null;
    }

    void close() {
        periodic.stop();
        cancel();
    }
}

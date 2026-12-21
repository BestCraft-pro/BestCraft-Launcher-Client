package ru.minelab.launcher.ui;

import ru.minelab.launcher.minecraft.LoaderType;
import ru.minelab.launcher.minecraft.GameSession;
import ru.minelab.launcher.minecraft.ModUpdates;
import ru.minelab.launcher.minecraft.ModUpdates.Update;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static ru.minelab.launcher.ui.LauncherPanel.transparent;
import static ru.minelab.launcher.ui.LauncherTheme.*;

final class UpdatesDialog extends GameDialog {
    private final LauncherPanel ui;
    private final UpdateCenter center;
    private final String minecraft;
    private final LoaderType loader;
    private final Path game;
    private final JPanel rows = transparent(new GridLayout(0, 1, 0, px(6)));
    private final JCheckBox background = new JCheckBox("Проверять в фоне");
    private final JCheckBox manual = new JCheckBox("Распознать ручные моды по хешам в Modrinth");
    private final JButton refresh = action("Проверить сейчас", false, this::scan);
    private final JButton apply = action("Установить выбранные", true, this::confirm);
    private final JButton undo = action("Откатить обновление", false, this::undo);
    private final List<Choice> choices = new ArrayList<>();
    private boolean rollbackAvailable;

    private record Choice(Update update, JCheckBox box, JComboBox<String> rule) {}
    private record Snapshot(ModUpdates.Report report, boolean rollback) {}

    UpdatesDialog(Window owner, LauncherPanel ui, UpdateCenter center, String minecraft, LoaderType loader) {
        super(owner, "Обновления модов", 764, 496);
        this.ui = ui;
        this.center = center;
        this.minecraft = minecraft;
        this.loader = loader;
        this.game = ui.config.gameDirectory();
        setMinimumSize(scaledSize(710, 430));
        var root = new JPanel(new BorderLayout(0, px(14)));
        root.setBorder(padding(20, 20, 18, 20));
        setContentPane(root);
        var header = transparent(new GridLayout(0, 1, 0, px(6)));
        var title = text(ui.instances.getSelectedItem() + "  ·  " + minecraft + "  ·  " + loader, 18, true);
        title.setFont(GameStyle.heading(18));
        header.add(title);
        var prefs = ui.config.activeMods();
        background.setSelected(prefs.checkUpdates);
        background.addActionListener(e -> {
            boolean old = prefs.checkUpdates;
            prefs.checkUpdates = background.isSelected();
            if (!ui.saveAppearance.getAsBoolean()) {
                prefs.checkUpdates = old;
                background.setSelected(old);
            }
        });
        manual.setToolTipText("При ручной проверке Modrinth получит только контрольные суммы файлов");
        var flags = transparent(new FlowLayout(FlowLayout.LEADING, px(4), 0));
        flags.add(background);
        flags.add(manual);
        header.add(flags);
        root.add(header, BorderLayout.NORTH);
        var area = transparent(new BorderLayout());
        area.add(rows, BorderLayout.NORTH);
        root.add(scroll(area));
        var bottom = transparent(new BorderLayout(0, px(10)));
        bottom.add(status, BorderLayout.NORTH);
        var actions = transparent(new GridLayout(1, 3, px(8), 0));
        actions.add(refresh);
        actions.add(undo);
        actions.add(apply);
        bottom.add(actions);
        root.add(bottom, BorderLayout.SOUTH);
        scan();
    }

    private void scan() {
        boolean identify = manual.isSelected();
        choices.clear();
        rows.removeAll();
        apply.setEnabled(false);
        undo.setEnabled(false);
        run(false, "Проверяем совместимые версии…", () -> new Snapshot(
                center.service.check(game, minecraft, loader, identify), ModUpdates.canRollback(game)), snapshot -> {
            rollbackAvailable = snapshot.rollback();
            undo.setEnabled(rollbackAvailable);
            var report = snapshot.report();
            center.display(report);
            for (Update update : report.updates()) addChoice(update);
            if (choices.isEmpty()) {
                rows.add(text(loader.supportsMods() ? "Нет доступных совместимых обновлений"
                        : "Для модов выберите Fabric или Forge в настройках сборки", 14, true));
            }
            String warnings = String.join("\n", report.warnings());
            note(warnings.isEmpty() ? "Проверьте изменения перед установкой." : warnings, !warnings.isEmpty());
            rows.revalidate();
            rows.repaint();
            updateSelection();
        });
    }

    private void addChoice(Update u) {
        var row = transparent(new BorderLayout(px(10), 0));
        var box = new JCheckBox();
        box.putClientProperty("html.disable", true);
        box.setText(u.title() + "  ·  " + u.current() + "  на  " + u.target());
        box.setFont(GameStyle.body(14, true));
        var rule = new JComboBox<>(new String[]{"Предлагать", "Пропустить версию", "Закрепить текущую"});
        rule.getAccessibleContext().setAccessibleName("Обновления для " + u.title());
        var prefs = ui.config.activeMods();
        String ignored = prefs.ignoredVersions.get(u.key());
        rule.setSelectedIndex("*".equals(ignored) ? 2 : u.target().equals(ignored) ? 1 : 0);
        box.setEnabled(rule.getSelectedIndex() == 0);
        box.setSelected(box.isEnabled());
        box.addActionListener(e -> updateSelection());
        rule.addActionListener(e -> {
            int index = rule.getSelectedIndex();
            var old = new LinkedHashMap<>(prefs.ignoredVersions);
            if (index == 0) prefs.ignoredVersions.remove(u.key());
            else prefs.ignoredVersions.put(u.key(), index == 1 ? u.target() : "*");
            if (!ui.saveAppearance.getAsBoolean()) {
                prefs.ignoredVersions = old;
                dispose();
                return;
            }
            box.setEnabled(index == 0);
            box.setSelected(index == 0);
            updateSelection();
        });
        var right = transparent(new BorderLayout(px(6), 0));
        right.add(action("Изменения", false, () -> {
            var detail = paragraph(String.join("\n", u.plan().filenames()) + "\n\n"
                    + (u.changelog().isBlank() ? "Описание изменений отсутствует" : u.changelog()));
            var sp = scroll(detail);
            sp.setPreferredSize(scaledSize(460, 270));
            JOptionPane.showMessageDialog(this, sp, u.title(), JOptionPane.PLAIN_MESSAGE);
        }), BorderLayout.WEST);
        right.add(rule);
        row.add(box);
        row.add(right, BorderLayout.EAST);
        rows.add(row);
        choices.add(new Choice(u, box, rule));
    }

    private void updateSelection() {
        apply.setEnabled(choices.stream().anyMatch(c -> c.box.isSelected()));
    }

    @Override void lockActions(boolean locked) {
        for (var c : List.of(background, manual, refresh)) c.setEnabled(!locked);
        for (var choice : choices) {
            choice.rule.setEnabled(!locked);
            choice.box.setEnabled(!locked && choice.rule.getSelectedIndex() == 0);
        }
        undo.setEnabled(!locked && rollbackAvailable);
        if (locked) apply.setEnabled(false);
        else updateSelection();
    }

    private void confirm() {
        var selected = choices.stream().filter(c -> c.box.isSelected()).map(Choice::update).toList();
        if (selected.isEmpty()) return;
        var files = selected.stream().flatMap(u -> u.plan().filenames().stream()).distinct().toList();
        var body = paragraph("Будут установлены файлы вместе с зависимостями\n\n" + String.join("\n", files)
                + "\n\nПредыдущий набор можно будет восстановить.");
        var pane = scroll(body);
        pane.setPreferredSize(scaledSize(440, 220));
        if (JOptionPane.showConfirmDialog(this, pane, "Обновить моды?", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        run(true, "Проверяем и устанавливаем файлы…", () -> {
            GameSession.exclusive(game, () -> { center.service.apply(game, selected, null); return null; });
            return true;
        }, ok -> scan());
    }

    private void undo() {
        if (JOptionPane.showConfirmDialog(this, "Восстановить предыдущие версии модов этой сборки?",
                "Откат обновления", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        run(true, "Восстанавливаем моды…", () -> {
            GameSession.exclusive(game, () -> { ModUpdates.rollback(game); return null; });
            return true;
        }, ok -> scan());
    }
}

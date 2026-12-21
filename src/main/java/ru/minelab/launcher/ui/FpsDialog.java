package ru.minelab.launcher.ui;

import ru.minelab.launcher.minecraft.FpsProfile;
import ru.minelab.launcher.minecraft.LoaderType;
import ru.minelab.launcher.minecraft.GameSession;
import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static ru.minelab.launcher.ui.LauncherTheme.*;

/** A preview and opt-in flow for reversible video-setting changes. */
public final class FpsDialog extends GameDialog {
    private final Path gameDirectory;
    private final String version;
    private final LoaderType loader;
    private final Runnable openMods;
    private List<FpsProfile.Recommendation> offered = List.of();
    private final JPanel rows = LauncherPanel.transparent(new GridLayout(0, 1, 0, px(3)));
    private final Map<String, JCheckBox> selections = new LinkedHashMap<>();
    private final JButton apply = action("Применить выбранное", true, this::applySelected);
    private final JButton archive = action("В архив", false, this::archive);
    private final JButton rollback = action("Вернуть настройки", false, this::rollback);
    private final JButton mods = action("Моды для FPS", false, this::mods);

    public FpsDialog(Window owner, Path gameDirectory, String minecraftVersion, LoaderType loader, Runnable openMods) {
        super(owner, "Настройки производительности", 665, 504);
        this.gameDirectory = gameDirectory;
        this.version = minecraftVersion;
        this.loader = loader;
        this.openMods = openMods;
        setMinimumSize(scaledSize(560, 400));
        JPanel root = new JPanel(new BorderLayout(px(10), px(12)));
        root.setBorder(padding(16, 20, 12, 20));
        setContentPane(root);
        JLabel heading = text("Оптимизация графики", 20, true);
        heading.setFont(GameStyle.heading(21));
        root.add(heading, BorderLayout.NORTH);
        var center = LauncherPanel.transparent(new BorderLayout(0, px(8)));
        center.add(paragraph("Можно выбрать только нужные изменения. Эффект зависит от мира и компьютера. Закройте игру перед применением."), BorderLayout.NORTH);
        center.add(scroll(rows));
        root.add(center);
        JPanel actions = LauncherPanel.transparent(new GridLayout(1, 3, px(6), 0));
        actions.add(apply);
        var backup = LauncherPanel.transparent(new GridLayout(1, 0, px(4), 0));
        rollback.setText("Откатить");
        backup.add(rollback);
        backup.add(archive);
        actions.add(backup);
        actions.add(mods);
        var footer = LauncherPanel.transparent(new BorderLayout(0, px(8)));
        footer.add(actions);
        footer.add(status, BorderLayout.SOUTH);
        root.add(footer, BorderLayout.SOUTH);
        loadRecommendations();
    }

    private String value(String option) {
        return switch (option) {
            case "true" -> "Вкл.";
            case "false" -> "Выкл.";
            default -> option;
        };
    }

    private void loadRecommendations() {
        rows.removeAll();
        selections.clear();
        try {
            List<FpsProfile.Recommendation> choices = FpsProfile.inspect(gameDirectory, version, loader);
            offered = choices;
            for (var item : choices) {
                JCheckBox selected = new JCheckBox(item.label() + "    " + value(item.current()) + "  на  " + value(item.proposed()));
                selected.setOpaque(false);
                selected.setFont(GameStyle.body(13, true));
                selected.setSelected(false);
                selected.getAccessibleContext().setAccessibleDescription("Изменение графики. " + item.tradeoff());
                rows.add(selected);
                rows.add(text("  " + item.tradeoff(), 12, false));
                selections.put(item.key(), selected);
            }
            apply.setEnabled(!choices.isEmpty());
            note(choices.isEmpty() ? "Нет рекомендаций. Проверьте шейдеры или сохраните настройки графики в игре." : "Настройки · " + version + " · " + loader, false);
        } catch (IOException failure) {
            note(failure.getMessage(), true);
            apply.setEnabled(false);
        }
        rollback.setEnabled(FpsProfile.canRollback(gameDirectory));
        archive.setEnabled(rollback.isEnabled());
        if (rollback.isEnabled()) {
            apply.setEnabled(false);
            note("Чтобы изменить графику снова, откатите настройки или отправьте копию в архив.", false);
        }
        revalidate();
        repaint();
    }

    private List<FpsProfile.Recommendation> selected() {
        return offered.stream()
                .filter(item -> selections.get(item.key()) != null && selections.get(item.key()).isSelected()).toList();
    }

    private void applySelected() {
        List<FpsProfile.Recommendation> chosen = selected();
        if (chosen.isEmpty()) { note("Отметьте хотя бы одну настройку.", true); return; }
        if (JOptionPane.showConfirmDialog(this, "Будут изменены только выбранные параметры options.txt. Продолжить?",
                "Подтвердите изменения", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        run(true, "Применяем настройки…", () -> GameSession.exclusive(gameDirectory, () -> { FpsProfile.apply(gameDirectory, version, loader, chosen); return true; }), done -> {
            note("Настройки применены. Их можно вернуть из этого окна.", false);
            archive.setEnabled(true);
            rollback.setEnabled(true);
            apply.setEnabled(false);
        });
    }

    private void archive() {
        if (JOptionPane.showConfirmDialog(this, "Сохранить копию в папке сборки и оставить текущие настройки?\n"
                        + "Автоматический откат к этой копии станет недоступен.", "Архив настроек",
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        run(true, "Сохраняем копию…", () -> GameSession.exclusive(gameDirectory, () -> FpsProfile.archive(gameDirectory)),
                file -> {
                    loadRecommendations();
                    note("Копия сохранена в " + file.getParent().getFileName(), false);
                });
    }

    private void rollback() {
        run(true, "Проверяем резервную копию…", () -> GameSession.exclusive(gameDirectory, () -> { FpsProfile.rollback(gameDirectory); return true; }), done -> {
            note("Исходные настройки восстановлены.", false);
            loadRecommendations();
        });
    }

    @Override void lockActions(boolean locked) {
        mods.setEnabled(!locked);
        rollback.setEnabled(!locked && FpsProfile.canRollback(gameDirectory));
        archive.setEnabled(rollback.isEnabled());
        apply.setEnabled(!locked && !offered.isEmpty() && !rollback.isEnabled());
        selections.values().forEach(choice -> choice.setEnabled(!locked));
    }

    private void mods() {
        dispose();
        SwingUtilities.invokeLater(openMods);
    }
}

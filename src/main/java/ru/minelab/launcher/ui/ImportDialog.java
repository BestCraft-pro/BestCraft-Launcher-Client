package ru.minelab.launcher.ui;

import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.InstanceImport;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.CancellationException;
import java.util.List;

import static ru.minelab.launcher.ui.LauncherTheme.*;

/** Small import wizard for existing worlds and launcher profiles. */
public final class ImportDialog extends GameDialog {
    private final Path configDir;
    private final LauncherConfig config;
    private final Runnable refresh;
    private final JLabel sourceLabel = text("Выберите папку .minecraft, Prism или MultiMC", 13, false);
    private final JLabel details = text("Версия, загрузчик и размер появятся после проверки папки", 13, false);
    private final DefaultListModel<InstanceImport.World> worldModel = new DefaultListModel<>();
    private final JList<InstanceImport.World> worlds = new JList<>(worldModel);
    private final JComboBox<Target> targets = new JComboBox<>();
    private final JTextField newName = new JTextField("Импортированная сборка");
    private final JRadioButton worldsMode = new JRadioButton("Выбранные миры", true);
    private final JRadioButton profileMode = new JRadioButton("Копия сборки");
    private final JButton importButton;
    private JButton cancelButton;
    private JButton chooseButton;
    private boolean busy;
    private volatile boolean cancelled;
    private long lastMessage;
    private final JButton standard = action("Minecraft", false, () -> scan(InstanceImport.defaultFolder()));
    private InstanceImport.Profile profile;

    public ImportDialog(Window owner, Path configDir, LauncherConfig config, Runnable refresh) {
        super(owner, "Импорт миров и сборок", 620, 560);
        this.configDir = configDir;
        this.config = config;
        this.refresh = refresh == null ? () -> {} : refresh;
        JPanel root = new JPanel(new BorderLayout(px(16), px(12)));
        root.setBorder(padding(20, 22, 18, 22));
        root.setBackground(UIManager.getColor("Panel.background"));
        JPanel top = new JPanel(new BorderLayout(px(8), px(8)));
        top.setOpaque(false);
        top.add(text("Перенос из другой установки", 21, true), BorderLayout.NORTH);
        chooseButton = action("Выбрать папку…", false, this::chooseFolder);
        JPanel source = new JPanel(new BorderLayout(px(10), 0)); source.setOpaque(false);
        source.add(sourceLabel, BorderLayout.CENTER); var browse = LauncherPanel.transparent(new GridLayout(1, 0, px(6), 0));
        standard.setToolTipText("Открыть стандартную папку Minecraft");
        if (Files.isDirectory(InstanceImport.defaultFolder())) browse.add(standard);
        browse.add(chooseButton);
        source.add(browse, BorderLayout.EAST);
        top.add(source, BorderLayout.CENTER);
        top.add(details, BorderLayout.SOUTH);
        root.add(top, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(px(8), px(8))); center.setOpaque(false);
        JPanel modes = new JPanel(new FlowLayout(FlowLayout.LEFT, px(10), 0)); modes.setOpaque(false);
        ButtonGroup group = new ButtonGroup(); group.add(worldsMode); group.add(profileMode); modes.add(worldsMode); modes.add(profileMode);
        center.add(modes, BorderLayout.NORTH);
        worlds.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        worlds.setCellRenderer((list, value, index, selected, focus) -> {
            JLabel label = text(value.name() + "   ·   " + value.version() + "   ·   "
                    + new SimpleDateFormat("dd.MM.yyyy").format(new Date(value.modified())) + "   ·   " + pretty(value.bytes()), 13, selected);
            label.setOpaque(true); label.setBackground(selected ? UIManager.getColor("List.selectionBackground") : UIManager.getColor("List.background"));
            label.setForeground(selected ? UIManager.getColor("List.selectionForeground") : UIManager.getColor("List.foreground"));
            label.setBorder(padding(8, 10, 8, 10)); return label;
        });
        JScrollPane list = scroll(worlds); list.setBorder(BorderFactory.createLineBorder(UIManager.getColor("Component.borderColor")));
        center.add(list, BorderLayout.CENTER);
        JPanel targetPanel = new JPanel(new GridLayout(2, 1, 0, px(6))); targetPanel.setOpaque(false);
        for (LauncherConfig.InstanceChoice choice : config.instanceChoices()) targets.addItem(new Target(choice.id(), choice.name()));
        targets.addItem(new Target(null, "Создать новую сборку…"));
        targets.setSelectedIndex(targets.getItemCount() - 1);
        targets.getAccessibleContext().setAccessibleName("Куда перенести миры");
        newName.getAccessibleContext().setAccessibleName("Название новой сборки");
        targetPanel.add(targets); targetPanel.add(newName);
        center.add(targetPanel, BorderLayout.SOUTH);
        root.add(center, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(px(12), px(8))); bottom.setOpaque(false);
        bottom.add(status, BorderLayout.NORTH);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, px(8), 0)); buttons.setOpaque(false);
        cancelButton = action("Отмена", false, () -> {
            if (!busy) dispose();
            else { cancelled = true; note("Отменяем копирование…", false); }
        }); buttons.add(cancelButton);
        importButton = action("Импортировать", true, this::startImport); buttons.add(importButton);
        bottom.add(buttons, BorderLayout.EAST); root.add(bottom, BorderLayout.SOUTH);
        setContentPane(root);
        targets.addActionListener(e -> updateEnabled());
        worldsMode.addActionListener(e -> updateEnabled()); profileMode.addActionListener(e -> updateEnabled());
        updateEnabled();
    }

    private void chooseFolder() {
        JFileChooser chooser = new JFileChooser(); chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setFileHidingEnabled(false);
        chooser.setDialogTitle("Папка Minecraft, Prism или MultiMC");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        scan(chooser.getSelectedFile().toPath());
    }

    void scan(Path selected) {
        profile = null;
        worldModel.clear();
        updateEnabled();
        sourceLabel.setText(selected.getFileName() == null ? selected.toString() : selected.getFileName().toString());
        sourceLabel.setToolTipText("Папка · " + selected.toAbsolutePath());
        details.setText("Проверяем содержимое…");
        run(false, "Проверяем папку…", () -> InstanceImport.inspect(selected), scanned -> {
            profile = scanned;
            scanned.worlds().forEach(worldModel::addElement);
            if (!worldModel.isEmpty()) worlds.setSelectionInterval(0, worldModel.size() - 1);
            else profileMode.setSelected(true);
            details.setText("Версия · " + scanned.version() + "   /   " + scanned.loader() + "   /   " + pretty(scanned.bytes()));
            updateEnabled();
            note("Миров в папке · " + scanned.worlds().size() + ". Можно выбрать несколько.", false);
        });
    }

    private void startImport() {
        if (profile == null) return;
        var target = profileMode.isSelected() ? new Target(null, "") : selectedTarget();
        String name = target.id() == null ? newName.getText().strip() : target.label;
        if (name.isBlank()) { note("Введите название новой сборки.", true); return; }
        var paths = worlds.getSelectedValuesList().stream().map(InstanceImport.World::relativePath).toList();
        if (worldsMode.isSelected() && paths.isEmpty()) { note("Выберите хотя бы один мир.", true); return; }
        var request = new InstanceImport.Request(profile, paths, profileMode.isSelected(), target.id(), name, InstanceImport.Duplicate.FAIL);
        var dir = target.id() == null ? config.clientRoot().resolve("instances") : config.gameDirectory(target.id());
        cancelled = false;
        run(true, "Проверяем место на диске…", () -> {
            var conflicts = target.id() == null ? List.<Path>of() : paths.stream()
                    .filter(path -> Files.exists(dir.resolve(path), java.nio.file.LinkOption.NOFOLLOW_LINKS)).toList();
            return new Check(InstanceImport.available(dir), conflicts);
        }, check -> { if (!cancelled) confirm(request, dir, check); });
    }

    private record Check(long free, List<Path> conflicts) {}

    private void confirm(InstanceImport.Request request, Path dir, Check check) {
        long required = InstanceImport.required(request);
        if (required > check.free) {
            note("Недостаточно места. Нужно " + pretty(required) + ", доступно " + pretty(check.free), true);
            return;
        }
        var duplicate = InstanceImport.Duplicate.FAIL;
        if (!check.conflicts.isEmpty()) {
            var choice = JOptionPane.showOptionDialog(this, paragraph("В сборке уже есть миры\n" + check.conflicts),
                    "Совпадение имён", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                    new String[]{"Пропустить", "Создать копии", "Отмена"}, "Отмена");
            if (choice != 0 && choice != 1) return;
            duplicate = choice == 0 ? InstanceImport.Duplicate.SKIP : InstanceImport.Duplicate.COPY;
        }
        var text = "Сборка «" + request.name() + "»\n" + dir + "\n"
                + "Миров · " + request.worlds().size() + "     Нужно " + pretty(required)
                + "     Доступно " + pretty(check.free) + "\n\n"
                + (request.full() ? "Будут скопированы моды, ресурсы, шейдеры и поддерживаемые настройки. Выбирайте только доверенные моды.\n"
                        : "Моды исходной сборки останутся в прежней папке.\n")
                + "Закройте исходную игру. Сверьте версии игры, загрузчик и моды перед открытием мира. Другая версия может повредить копию."
                + (profile.warnings().isEmpty() ? "" : "\n\n" + String.join("\n", profile.warnings()));
        if (!confirmText(text, "Подтвердите перенос", true)) return;
        var operation = new InstanceImport.Request(profile, request.worlds(), request.full(), request.targetId(), request.name(), duplicate);
        cancelled = false;
        run(true, "Копируем выбранные данные…", () ->
                InstanceImport.execute(configDir, config, operation, this::progress), result -> {
            refresh.run();
            confirmText("Скопировано миров · " + result.copied() + "\n" + config.gameDirectory(result.id())
                    + "\n\n" + String.join("\n", result.skipped()), "Перенос завершён", false);
            dispose();
        });
    }

    private boolean confirmText(String text, String title, boolean confirm) {
        var pane = scroll(paragraph(text));
        pane.setPreferredSize(scaledSize(445, 220));
        if (confirm) return JOptionPane.showConfirmDialog(this, pane, title, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
        JOptionPane.showMessageDialog(this, pane, title, JOptionPane.INFORMATION_MESSAGE);
        return true;
    }

    private void progress(String file) {
        if (cancelled) throw new CancellationException("Перенос отменён. Исходные данные сохранены.");
        long now = System.nanoTime();
        if (now - lastMessage < 100_000_000L) return;
        lastMessage = now;
        SwingUtilities.invokeLater(() -> { if (busy) note("Копируем " + file, false); });
    }

    private Target selectedTarget() { return (Target) targets.getSelectedItem(); }

    private void updateEnabled() {
        worlds.setEnabled(!busy && profile != null);
        targets.setEnabled(!busy && worldsMode.isSelected());
        newName.setEnabled(!busy && (profileMode.isSelected() || selectedTarget().id() == null));
        importButton.setEnabled(!busy && profile != null);
        if (profileMode.isSelected() && selectedTarget().id() != null) targets.setSelectedIndex(targets.getItemCount() - 1);
    }

    @Override void lockActions(boolean locked) {
        busy = locked;
        profileMode.setEnabled(!locked);
        worldsMode.setEnabled(!locked);
        chooseButton.setEnabled(!locked);
        standard.setEnabled(!locked);
        updateEnabled();
    }

    static String pretty(long bytes) {
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < 4) { value /= 1024; unit++; }
        return String.format(java.util.Locale.ROOT, "%.1f %s", value, List.of("Б", "КБ", "МБ", "ГБ", "ТБ").get(unit));
    }
    private record Target(String id, String label) { @Override public String toString() { return label; } }
}

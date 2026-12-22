package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatClientProperties;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.LoaderType;
import ru.minelab.launcher.minecraft.MinecraftVersion;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.util.List;

import static ru.minelab.launcher.ui.LauncherTheme.*;

final class LauncherPanel extends JPanel {
    final JTextField nickname = new JTextField();
    final JComboBox<MinecraftVersion> versions = new JComboBox<>();
    final JComboBox<LoaderType> loaders = new JComboBox<>(LoaderType.values());
    final JComboBox<LauncherConfig.InstanceChoice> instances = new JComboBox<>();
    final JButton manageInstances = button("Управлять…", null, "tool");
    final LaunchButton play = new LaunchButton();
    final JButton settings = new GameButton(GameButton.Kind.MENU, "Настройки", LauncherIcon.SETTINGS, null);
    final JButton fps = button("FPS", null, "tool");
    final JButton advanced = button("Java и память", LauncherIcon.SETTINGS, "nav");
    final JButton importBuild = button("Импорт", LauncherIcon.FOLDER, "tool");
    final JButton createInstance = button("Создать сборку", LauncherIcon.ADD, "nav");
    final JButton directory = button("Папка игры", LauncherIcon.FOLDER, "nav");
    final JButton website = button("Сайт BestCraft", LauncherIcon.GLOBE, "nav");
    final JButton telegram = button("Telegram", LauncherIcon.TELEGRAM, "nav");
    final JButton theme = button("", LauncherIcon.MOON, "tool");
    final ServerPanel servers;
    BestCraftLogin login;
    final JButton download = button("Скачать", LauncherIcon.DOWNLOAD, "nav");
    final JButton cancelJava = button("Отменить загрузку", null, "nav");
    final JButton mods = button("Моды", LauncherIcon.CUBE, "tool");
    final JComboBox<VersionGroup> group = new JComboBox<>();
    private List<MinecraftVersion> catalog = List.of();
    private final JProgressBar progress = new JProgressBar();
    private final JLabel status = label(" ", 13, Font.PLAIN);
    private boolean busy;

    final LauncherConfig config;
    final CampScene camp;
    final GameDeck deck;
    final GameSheets sheets;
    final JPanel editor;
    private final JPanel feedback = new JPanel(new BorderLayout(px(10), 0));
    private final Timer hideNotice = new Timer(3600, e -> feedback.setVisible(false));
    private Component rankingOrigin;
    java.util.function.BooleanSupplier saveAppearance = () -> true;

    LauncherPanel(LauncherConfig config, Image logo) {
        super(null);
        this.config = config;
        GameStyle.usePixel(config.pixelFont);
        updateThemeButton(config.darkTheme);
        servers = new ServerPanel(config);
        camp = new CampScene(this, logo);
        deck = new GameDeck(camp, servers);
        editor = form();
        sheets = new GameSheets(this);
        setupFeedback();
        add(sheets);
        add(feedback);
        add(deck);
        nickname.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Никнейм");
        nickname.getAccessibleContext().setAccessibleName("Никнейм");
        nickname.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { changed(); }
            public void removeUpdate(DocumentEvent e) { changed(); }
            public void changedUpdate(DocumentEvent e) { changed(); }
            private void changed() { clearNicknameError(); updateNickname(); }
        });
        updateNickname();
        servers.onSelectionChanged(this::serverChanged);
        serverChanged();
        servers.back.addActionListener(e -> showHome());
        settings.addActionListener(e -> sheets.settings());
        versions.addActionListener(e -> {
            servers.setVersion(versions.getSelectedItem() instanceof MinecraftVersion v ? v.id() : "");
            updateBuild();
        });
        loaders.addActionListener(e -> updateBuild());
        instances.addActionListener(e -> updateBuild());
        registerKeyboardAction(e -> {
            if (sheets.isVisible()) sheets.close();
            else if (servers.isVisible()) showHome();
        }, KeyStroke.getKeyStroke("ESCAPE"), WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
    }

    private void updateBuild() {
        if (!(instances.getSelectedItem() instanceof LauncherConfig.InstanceChoice instance)) return;
        String version = versions.getSelectedItem() instanceof MinecraftVersion v ? v.id() : "Версия не выбрана";
        play.describe(instance.name(), version + " " + loaders.getSelectedItem());
        camp.active.describe(instance.name(), version + " · " + loaders.getSelectedItem(),
                BuildIcons.icon(instances.getSelectedIndex(), 40));
    }

    @Override public boolean isOptimizedDrawingEnabled() { return false; }

    @Override public void doLayout() {
        deck.setBounds(0, 0, getWidth(), getHeight());
        sheets.setBounds(0, 0, getWidth(), getHeight());
        int left = CampScene.sidebarWidth(getWidth()) + px(38);
        int width = Math.min(px(470), getWidth() - left - px(384));
        feedback.setBounds(left, px(27), Math.max(px(230), width), px(48));
    }

    void updateNickname() {
        String name = nickname.getText().strip();
        if (name.isBlank()) name = "Никнейм";
        camp.profile.setText(login != null && login.accountName() != null ? login.accountName() : name);
        camp.revalidate();
        camp.repaint();
    }

    private void serverChanged() {
        var entry = servers.list.getSelectedValue();
        String caption = entry == null ? "Топ серверов BestCraft" : "Топ серверов · " + entry.name();
        camp.selected.describe(caption, "Открыть рейтинг", null);
        camp.revalidate();
    }

    void editNickname() {
        if (nickname.isEnabled()) sheets.profile();
    }

    void showBuilds() {
        if (!busy) sheets.builds();
    }

    void toggleNight() {
        config.nightCamp = !config.nightCamp;
        if (!saveAppearance.getAsBoolean()) config.nightCamp = !config.nightCamp;
        camp.refresh();
    }

    void refreshAppearance() {
        GameStyle.usePixel(config.pixelFont);
        servers.refreshAppearance();
        camp.refresh();
        revalidate();
        repaint();
    }

    void showFavorites() {
        sheets.close();
        if (!servers.isVisible()) openServers();
        servers.showFavorites();
        servers.search.requestFocusInWindow();
    }

    void showServers() {
        if (sheets.isVisible()) return;
        if (servers.isVisible()) {
            showHome();
            return;
        }
        openServers();
        servers.refreshFavorites();
        servers.search.requestFocusInWindow();
    }

    private void openServers() {
        rankingOrigin = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        deck.showRanking(true);
    }

    void showHome() {
        if (!servers.isVisible()) return;
        deck.showRanking(false);
        (rankingOrigin == camp.selected ? camp.selected : camp.servers).requestFocusInWindow();
        rankingOrigin = null;
    }

    private void setupFeedback() {
        hideNotice.setRepeats(false);
        feedback.setVisible(false);
        feedback.setBackground(GameStyle.PANEL);
        feedback.setBorder(padding(4, 12, 4, 12));
        status.putClientProperty("html.disable", true);
        status.setFont(GameStyle.body(13, false));
        status.setIconTextGap(px(8));
        progress.setVisible(false);
        progress.setPreferredSize(scaledSize(0, 3));
        cancelJava.setVisible(false);
        feedback.add(status);
        feedback.add(progress, BorderLayout.SOUTH);
        feedback.add(cancelJava, BorderLayout.EAST);
    }

    private static JButton compact(JButton button, String title) {
        button.setText("");
        button.setPreferredSize(scaledSize(40, 48));
        button.setToolTipText(title);
        button.getAccessibleContext().setAccessibleName(title);
        return button;
    }

    enum VersionGroup {
        RELEASE("Релизы", "release"), SNAPSHOT("Снапшоты", "snapshot"),
        BETA("Beta", "old_beta"), ALPHA("Alpha", "old_alpha"), OTHER("Прочие", "");

        private final String label;
        private final String type;

        VersionGroup(String label, String type) {
            this.label = label;
            this.type = type;
        }

        static VersionGroup of(MinecraftVersion version) {
            for (var group : values()) {
                if (group.type.equals(version.type())) return group;
            }
            return OTHER;
        }

        @Override public String toString() { return label; }
    }

    void setInstances(List<LauncherConfig.InstanceChoice> choices, String activeId) {
        var model = new DefaultComboBoxModel<>(choices.toArray(LauncherConfig.InstanceChoice[]::new));
        choices.stream().filter(choice -> choice.id().equals(activeId)).findFirst().ifPresent(choice -> {
            model.setSelectedItem(choice);
            instances.setToolTipText("Сборка «" + choice.name() + "»");
        });
        instances.setModel(model);
        updateBuild();
    }

    List<MinecraftVersion> availableVersions() {
        return catalog;
    }

    void setVersions(List<MinecraftVersion> all, String savedId) {
        catalog = List.copyOf(all);
        restoreVersion(savedId);
    }

    void restoreVersion(String savedId) {
        DefaultComboBoxModel<VersionGroup> groups = new DefaultComboBoxModel<>();
        for (var type : VersionGroup.values()) {
            if (catalog.stream().anyMatch(v -> VersionGroup.of(v) == type)) groups.addElement(type);
        }
        var saved = catalog.stream().filter(v -> v.id().equals(savedId)).findFirst();
        saved.ifPresent(v -> groups.setSelectedItem(VersionGroup.of(v)));
        group.setModel(groups);
        filterVersions(saved.orElse(null));
    }

    private void filterVersions(MinecraftVersion saved) {
        var filtered = catalog.stream().filter(v -> VersionGroup.of(v) == group.getSelectedItem());
        var model = new DefaultComboBoxModel<>(filtered.toArray(MinecraftVersion[]::new));
        if (saved != null) model.setSelectedItem(saved);
        versions.setModel(model);
        // setModel alone does not notify the listener that saves the selected release.
        if (model.getSize() > 0) versions.setSelectedItem(model.getSelectedItem());
    }

    private JPanel form() {
        JPanel form = transparent(new BorderLayout(px(16), 0));
        form.setBorder(padding(8, 16, 0, 16));
        styleCombo(versions);
        styleCombo(group);
        group.addActionListener(event -> filterVersions(null));
        group.getAccessibleContext().setAccessibleName("Категория версии Minecraft");
        styleCombo(loaders);
        styleCombo(instances);

        JPanel fields = transparent(new GridLayout(3, 1, 0, px(12)));
        instances.getAccessibleContext().setAccessibleName("Активная сборка");
        versions.getAccessibleContext().setAccessibleName("Версия Minecraft");
        loaders.getAccessibleContext().setAccessibleName("Загрузчик");
        for (var combo : List.of(instances, versions, loaders, group)) {
            font(combo, Font.PLAIN, 14);
            combo.putClientProperty(FlatClientProperties.STYLE, "padding: 4,8,4,4");
        }
        JPanel instance = transparent(new BorderLayout(px(4), 0));
        instance.add(instances);
        manageInstances.setIcon(LauncherIcon.SETTINGS);
        instance.add(compact(manageInstances, "Управлять сборками"), BorderLayout.EAST);
        fields.add(launchField("Сборка", instance, instances));
        JPanel version = transparent(new BorderLayout(px(4), 0));
        group.setPreferredSize(scaledSize(100, 48));
        version.add(group, BorderLayout.WEST);
        version.add(versions);
        fields.add(launchField("Версия Minecraft", version, versions));
        JPanel loader = transparent(new BorderLayout(px(4), 0));
        loader.add(loaders);
        loader.add(compact(mods, "Моды выбранной сборки"), BorderLayout.EAST);
        fields.add(launchField("Загрузчик", loader, loaders));
        form.add(fields);
        download.setToolTipText("Скачать выбранную версию без запуска игры");

        return form;
    }

    private static JPanel launchField(String text, JPanel fields, JComponent control) {
        JPanel group = transparent(new BorderLayout(0, px(4)));
        JLabel label = label(text, 12, Font.PLAIN);
        label.setLabelFor(control);
        label.setForeground(GameStyle.TEXT);
        label.setBorder(padding(0, 4, 0, 0));
        group.add(label, BorderLayout.NORTH);
        group.add(fields);
        return group;
    }

    static JPanel field(String caption, JComponent input) {
        JPanel field = transparent(new BorderLayout(0, px(6)));
        JLabel label = label(caption, 14, Font.BOLD);
        label.setLabelFor(input);
        label.setBorder(padding(0, 2, 0, 0));
        font(input, Font.PLAIN, 15);
        input.setPreferredSize(scaledSize(0, 51));
        input.setMinimumSize(scaledSize(0, 46));
        field.add(label, BorderLayout.NORTH);
        field.add(input);
        return field;
    }

    private void styleCombo(JComboBox<?> combo) {
        combo.setMaximumRowCount(8);
        combo.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focus) {
                putClientProperty("html.disable", true);
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (combo == instances && value != null)
                    setIcon(BuildIcons.icon(index < 0 ? instances.getSelectedIndex() : index, 24));
                else setIcon(null);
                setIconTextGap(px(8));
                setBorder(index < 0 ? null : padding(7, 14, 7, 14));
                if (value == null) {
                    setText(progress.isVisible() ? "Загрузка…" : "Нет версий");
                }
                return this;
            }
        });
    }

    void updateThemeButton(boolean dark) {
        theme.setIcon(dark ? LauncherIcon.SUN : LauncherIcon.MOON);
        theme.setToolTipText(dark ? "Включить светлую тему" : "Включить тёмную тему");
        theme.getAccessibleContext().setAccessibleName(theme.getToolTipText());
    }

    void showNicknameError() {
        nickname.putClientProperty(FlatClientProperties.OUTLINE, FlatClientProperties.OUTLINE_ERROR);
        editNickname();
        nickname.requestFocusInWindow();
        setStatus("Введите от 3 до 16 символов — латинские буквы, цифры и _", true);
    }

    private void clearNicknameError() {
        if (nickname.getClientProperty(FlatClientProperties.OUTLINE) != null) {
            nickname.putClientProperty(FlatClientProperties.OUTLINE, null);
            setStatus("Версии загружены", false);
        }
    }

    void showSettingsSaved() {
        if (versions.getItemCount() > 0 && nickname.getClientProperty(FlatClientProperties.OUTLINE) == null) {
            setStatus("Настройки сохранены", false);
        }
    }

    void setStatus(String message, boolean error) {
        status.setForeground(error ? new Color(0xffb49e) : GameStyle.TEXT);
        hideNotice.stop();
        if (busy || error || !message.startsWith("Версии загружены")) {
            feedback.setVisible(true);
            if (!busy) hideNotice.restart();
        } else feedback.setVisible(false);
        status.setIcon(error ? LauncherIcon.ERROR : progress.isVisible() ? null : LauncherIcon.CHECK);
        status.setText(message);
        status.setToolTipText(message);
    }

    boolean isBusy() {
        return busy;
    }

    void gameStarted() {
        play.setText("В игре");
        progress.setIndeterminate(false);
        progress.setVisible(false);
        setStatus("Minecraft запущен", false);
    }

    void setBusy(boolean busy) {
        this.busy = busy;
        if (busy) {
            hideNotice.stop();
            sheets.close();
        } else if (feedback.isVisible()) hideNotice.restart();
        camp.friends.setEnabled(!busy);
        camp.builds.setEnabled(!busy);
        camp.transfer.setEnabled(!busy);
        camp.folder.setEnabled(!busy);
        camp.active.setEnabled(!busy);
        createInstance.setEnabled(!busy);
        importBuild.setEnabled(!busy);
        advanced.setEnabled(!busy);
        fps.setEnabled(!busy && versions.getItemCount() > 0);
        camp.performance.setEnabled(fps.isEnabled());
        boolean retry = versions.getItemCount() == 0;
        play.setEnabled(!busy);
        play.setText(busy ? (retry ? "Загрузка…" : "Подготовка…") : retry ? "Повторить" : "Играть");
        play.setIcon(busy ? null : retry ? LauncherIcon.RETRY : LauncherIcon.PLAY);
        group.setEnabled(!busy && !retry);
        download.setEnabled(!busy && !retry);
        camp.download.setEnabled(download.isEnabled());
        mods.setEnabled(!busy && !retry);
        camp.catalog.setEnabled(mods.isEnabled());
        servers.setGameActions(!busy, !busy && !retry);
        settings.setEnabled(!busy);
        directory.setEnabled(!busy);
        instances.setEnabled(!busy);
        manageInstances.setEnabled(!busy);
        nickname.setEnabled(!busy || retry);
        camp.profile.setEnabled(nickname.isEnabled());
        versions.setEnabled(!busy && !retry);
        loaders.setEnabled(!busy);
        progress.setIndeterminate(busy);
        progress.setVisible(busy);
    }

    static JButton button(String text, LauncherIcon icon, String style) {
        JButton button = new JButton(text, icon);
        button.putClientProperty(FlatClientProperties.STYLE_CLASS, style);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        font(button, Font.PLAIN, 14);
        button.setPreferredSize(new Dimension(button.getPreferredSize().width, px(44)));
        return button;
    }

    static JLabel label(String text, int size, int style) {
        JLabel label = new JLabel(text);
        font(label, style, size);
        return label;
    }

    static JPanel transparent(LayoutManager layout) {
        JPanel panel = new JPanel(layout);
        panel.setOpaque(false);
        return panel;
    }

    static class Card extends JPanel {
        Card() {
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            int w = getWidth(), h = getHeight(), arc = px(12);
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            RoundRectangle2D shape = new RoundRectangle2D.Float(.5f, .5f, w - 1, h - 1, arc, arc);
            g.setColor(getBackground());
            g.fill(shape);
            g.setColor(UIManager.getColor("BC.edge"));
            g.draw(shape);
            g.dispose();
        }
    }
}

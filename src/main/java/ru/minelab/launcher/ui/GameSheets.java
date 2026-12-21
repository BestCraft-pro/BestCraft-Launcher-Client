package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatClientProperties;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.config.LauncherConfig.HomeBackground;
import ru.minelab.launcher.minecraft.LoaderType;
import ru.minelab.launcher.minecraft.MinecraftVersion;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.List;

import static ru.minelab.launcher.ui.GameStyle.*;
import static ru.minelab.launcher.ui.LauncherPanel.transparent;
import static ru.minelab.launcher.ui.LauncherTheme.*;

/** Modal controls replace the active scene in the focus cycle until dismissed. */
final class GameSheets extends JPanel {
    private final LauncherPanel ui;
    private BufferedImage backdrop;
    private Component previous;
    private String previousNickname;

    GameSheets(LauncherPanel ui) {
        super(new GridBagLayout());
        this.ui = ui;
        setVisible(false);
        addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (getComponentCount() != 0 && !getComponent(0).getBounds().contains(e.getPoint())) close();
            }
        });
    }

    @Override protected void paintComponent(Graphics g) {
        if (backdrop != null) {
            ((Graphics2D) g).setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(backdrop, 0, 0, getWidth(), getHeight(), null);
        }
        g.setColor(new Color(9, 9, 15, 150));
        g.fillRect(0, 0, getWidth(), getHeight());
    }

    private Color surface() {
        return new Color(0x1e1f26);
    }

    void close() {
        if (!isVisible()) return;
        if (ui.login != null) {
            ui.login.bindSaveButton(null);
            ui.login.cancel();
        }
        if (previousNickname != null) {
            ui.nickname.setText(previousNickname);
            previousNickname = null;
        }
        setVisible(false);
        removeAll();
        backdrop = null;
        ui.deck.setVisible(true);
        if (ui.getRootPane() != null) ui.getRootPane().setDefaultButton(ui.play);
        if (previous != null && previous.isShowing()) previous.requestFocusInWindow();
        else (ui.servers.isVisible() ? ui.servers.back : ui.camp.servers).requestFocusInWindow();
        previous = null;
        ui.revalidate();
        ui.repaint();
    }

    private void showSheet(String title, JPanel content, int width, JButton submit, JComponent focus) {
        if (!isVisible()) {
            previous = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            var full = ui.deck.snapshot();
            if (full != null) {
                backdrop = new BufferedImage(Math.max(1, full.getWidth() / 7),
                        Math.max(1, full.getHeight() / 7), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = backdrop.createGraphics();
                smooth(g);
                g.drawImage(full, 0, 0, backdrop.getWidth(), backdrop.getHeight(), null);
                g.dispose();
            }
            ui.deck.setVisible(false);
        }
        removeAll();
        JPanel panel = new JPanel(new BorderLayout(0, px(16))) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                smooth(g);
                g.setColor(surface());
                g.fillRoundRect(0, 0, getWidth(), getHeight(), px(18), px(18));
                g.setColor(new Color(255,255,255,43));
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, px(18), px(18));
                g.dispose();
            }
        };
        styleControls(content);
        panel.setOpaque(false);
        panel.setBorder(padding(16, 22, 22, 22));
        JPanel header = transparent(new BorderLayout());
        JLabel caption = text(title, true);
        caption.setFont(heading(20));
        header.add(caption);
        JButton cross = action("×", false, this::close);
        cross.getAccessibleContext().setAccessibleName("Закрыть");
        cross.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, px(25)));
        cross.setPreferredSize(scaledSize(34, 34));
        header.add(cross, BorderLayout.EAST);
        panel.add(header, BorderLayout.NORTH);
        panel.add(content);
        if (submit != null) panel.add(submit, BorderLayout.SOUTH);
        panel.setPreferredSize(new Dimension(px(width), panel.getPreferredSize().height));
        add(panel);
        if (ui.getRootPane() != null) ui.getRootPane().setDefaultButton(submit);
        setVisible(true);
        revalidate();
        repaint();
        SwingUtilities.invokeLater(() -> {
            if (focus != null && focus.isShowing()) focus.requestFocusInWindow();
        });
    }

    private JLabel text(String title, boolean bold) {
        JLabel label = new JLabel();
        label.putClientProperty("html.disable", true);
        label.setText(title);
        label.setFont(body(14, bold));
        label.setForeground(TEXT);
        return label;
    }

    private static void styleControls(Container panel) {
        for (Component child : panel.getComponents()) {
            if (child instanceof JComboBox<?> combo) {
                combo.putClientProperty(FlatClientProperties.STYLE,
                        "padding: 4,9,4,6; background: #14151a; foreground: #fafafe; "
                                + "buttonBackground: #14151a; buttonEditableBackground: #14151a; buttonFocusedBackground: #292633; "
                                + "buttonArrowColor: #d7d7e4; buttonHoverArrowColor: #b28aff; buttonPressedArrowColor: #b28aff; "
                                + "borderColor: #40414d; focusedBorderColor: #b28aff");
            } else if (child instanceof JTextField field) {
                field.setBackground(new Color(0x14151a));
                field.setForeground(TEXT);
                field.setCaretColor(TEXT);
            } else if (child instanceof JButton b && !(b instanceof GameButton)) {
                b.putClientProperty(FlatClientProperties.STYLE,
                        "background: #303139; foreground: #fafafe; borderWidth: 0; hoverBackground: #41424e; pressedBackground: #373743; focusedBackground: #41424e");
                b.registerKeyboardAction(e -> b.doClick(0), KeyStroke.getKeyStroke("ENTER"), WHEN_FOCUSED);
            } else if (child instanceof JPanel p) styleControls(p);
        }
    }

    JButton action(String title, boolean primary, Runnable click) {
        var b = new JButton(title);
        b.setBackground(primary ? new Color(0x8750ee) : surface().brighter());
        b.setForeground(TEXT);
        b.setFont(heading(14));
        b.setPreferredSize(scaledSize(0, 44));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setDefaultCapable(false);
        b.putClientProperty(FlatClientProperties.STYLE, primary
                ? "borderWidth: 0; hoverBackground: #a471ff; focusedBackground: #9b6bf5; pressedBackground: #7841cd"
                : "borderWidth: 0; hoverBackground: #42434f; focusedBackground: #42434f");
        b.registerKeyboardAction(e -> b.doClick(0), KeyStroke.getKeyStroke("ENTER"), WHEN_FOCUSED);
        b.addActionListener(e -> click.run());
        return b;
    }

    void profile() {
        JPanel form = transparent(new BorderLayout(0, px(10)));
        JTextField name = ui.nickname;
        previousNickname = name.getText();
        name.setPreferredSize(scaledSize(0, 42));
        name.setFont(body(16, false));
        if (ui.login != null) form.add(ui.login.panel, BorderLayout.NORTH);
        JPanel game = transparent(new BorderLayout(0, px(7)));
        game.setBorder(padding(8, 0, 0, 0));
        var title = text("Ник для игры в Minecraft", true);
        title.setLabelFor(name);
        JPanel gameTitle = transparent(new GridLayout(2, 1, 0, px(3)));
        gameTitle.add(title);
        var license = text("Для лицензионных серверов нужен аккаунт Minecraft.", false);
        license.setFont(body(13, false));
        license.setForeground(MUTED);
        gameTitle.add(license);
        game.add(gameTitle, BorderLayout.NORTH);
        game.add(name);
        form.add(game);
        JLabel hint = text("3–16 символов, латинские буквы, цифры и _", false);
        hint.setFont(body(13, false));
        form.add(hint, BorderLayout.SOUTH);
        var apply = action("Сохранить ник", true, () -> {
            String nickname = name.getText().strip();
            if (!nickname.matches("[A-Za-z0-9_]{3,16}")) {
                name.putClientProperty("JComponent.outline", "error");
                hint.setForeground(new Color(0xffbb95));
                name.requestFocusInWindow();
                return;
            }
            previousNickname = null;
            name.setText(nickname);
            close();
        });
        if (ui.login != null) ui.login.bindSaveButton(apply);
        showSheet("Профиль", form, 490, apply, name);
        name.selectAll();
    }

    void builds() {
        JPanel list = transparent(new GridLayout(0, 1, 0, px(5)));
        GameButton focus = null;
        for (int i = 0; i < ui.instances.getItemCount(); i++) {
            var choice = ui.instances.getItemAt(i);
            final int index = i;
            var row = new GameButton(GameButton.Kind.ROW, choice.name(), null, () -> {
                close();
                ui.instances.setSelectedIndex(index);
            });
            String version = ui.config.instanceMinecraftVersion(choice.id());
            String loader = ui.config.instanceLoader(choice.id());
            if (i == ui.instances.getSelectedIndex()) {
                row.setSelected(true);
                focus = row;
                if (ui.versions.getSelectedItem() != null) version = ui.versions.getSelectedItem().toString();
                loader = ui.loaders.getSelectedItem().toString();
            } else {
                try { loader = LoaderType.valueOf(loader).toString(); }
                catch (IllegalArgumentException ignored) { loader = LoaderType.VANILLA.toString(); }
            }
            row.describe(choice.name(), (version.isBlank() ? "Последний релиз" : version) + " · " + loader,
                    BuildIcons.icon(i, 40));
            row.setPreferredSize(scaledSize(0, 62));
            list.add(row);
        }
        JScrollPane scroll = new JScrollPane(list);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setPreferredSize(new Dimension(px(410), Math.min(px(310), list.getPreferredSize().height)));
        scroll.getVerticalScrollBar().setUnitIncrement(px(40));
        JPanel content = transparent(new BorderLayout(0, px(12)));
        content.add(scroll);
        JPanel actions = transparent(new GridLayout(1, 3, px(8), 0));
        actions.add(action("+  Создать", false, () -> { close(); ui.createInstance.doClick(0); }));
        actions.add(action("Импорт", false, () -> { close(); ui.importBuild.doClick(0); }));
        actions.add(action("Параметры", false, this::editor));
        content.add(actions, BorderLayout.SOUTH);
        showSheet("Мои сборки", content, 475, null, focus);
        GameButton selected = focus;
        if (selected != null) SwingUtilities.invokeLater(() -> list.scrollRectToVisible(selected.getBounds()));
    }

    void editor() {
        JPanel content = transparent(new BorderLayout(0, px(16)));
        content.add(ui.editor);
        JPanel actions = transparent(new GridLayout(1, 2, px(9), 0));
        actions.add(ui.download);
        actions.add(ui.directory);
        content.add(actions, BorderLayout.SOUTH);
        showSheet("Параметры сборки", content, 500, action("Готово", true, this::close), ui.versions);
    }

    private JPanel setting(String label, JComponent input) {
        JPanel row = transparent(new BorderLayout(px(10), 0));
        JLabel name = text(label, true);
        name.setLabelFor(input);
        input.setPreferredSize(scaledSize(240, 38));
        input.setFont(body(14, false));
        row.add(name);
        row.add(input, BorderLayout.EAST);
        return row;
    }

    private JPanel backgroundPicker(ButtonGroup group) {
        JPanel picker = transparent(new BorderLayout(0, px(6)));
        picker.add(text("Фон главного экрана", true), BorderLayout.NORTH);
        JPanel choices = transparent(new GridLayout(1, 0, px(8), 0));
        for (var scene : HomeBackground.values()) {
            String name = switch (scene) {
                case CABIN -> "Домик";
                case WINTER_LAKE -> "Озеро";
                case CAMPFIRE -> "Костёр";
                case FIREPLACE -> "Камин";
            };
            var choice = new JToggleButton(name, CampScene.preview(scene));
            choice.setHorizontalTextPosition(SwingConstants.CENTER);
            choice.setVerticalTextPosition(SwingConstants.BOTTOM);
            choice.setFont(body(13, true));
            choice.putClientProperty(FlatClientProperties.STYLE,
                    "background: #303139; foreground: #fafafe; hoverBackground: #41424e; "
                            + "selectedBackground: #7745dc; selectedForeground: #ffffff; borderColor: #44444f; "
                            + "focusedBorderColor: #c9abff; margin: 4,4,4,4");
            choice.setActionCommand(scene.name());
            choice.setSelected(ui.config.homeBackground == scene);
            group.add(choice);
            choices.add(choice);
        }
        picker.add(choices);
        return picker;
    }

    void settings() {
        LauncherConfig config = ui.config;
        JPanel content = transparent(new BorderLayout(0, px(12)));
        JPanel fields = transparent(new GridLayout(0, 1, 0, px(8)));
        JComboBox<MinecraftVersion> versions = new JComboBox<>(ui.availableVersions().toArray(MinecraftVersion[]::new));
        versions.setMaximumRowCount(8);
        versions.setSelectedItem(ui.versions.getSelectedItem());
        versions.setEnabled(versions.getItemCount() > 0);
        JComboBox<LoaderType> loaders = new JComboBox<>(LoaderType.values());
        loaders.setSelectedItem(ui.loaders.getSelectedItem());
        JComboBox<String> font = new JComboBox<>(new String[]{"Rubik", "Pixelify Sans"});
        font.setSelectedIndex(config.pixelFont ? 1 : 0);
        JCheckBox motion = new JCheckBox();
        motion.setOpaque(false);
        motion.setSelected(config.animations);
        fields.add(setting("Версия", versions));
        fields.add(setting("Загрузчик", loaders));
        fields.add(setting("Шрифт меню", font));
        fields.add(setting("Анимации", motion));
        content.add(text(String.valueOf(ui.instances.getSelectedItem()), true), BorderLayout.NORTH);
        var backgrounds = new ButtonGroup();
        JPanel options = transparent(new BorderLayout(0, px(12)));
        options.add(fields, BorderLayout.NORTH);
        options.add(backgroundPicker(backgrounds));
        content.add(options);
        JPanel tools = transparent(new FlowLayout(FlowLayout.LEADING, px(6), 0));
        tools.add(ui.advanced);
        ui.fps.setToolTipText("Настройки производительности");
        tools.add(ui.fps);
        for (var tool : List.of(ui.theme, ui.website, ui.telegram)) {
            if (!tool.getText().isEmpty()) {
                tool.setToolTipText(tool.getText());
                tool.getAccessibleContext().setAccessibleName(tool.getText());
                tool.setText("");
            }
            tool.setPreferredSize(scaledSize(42, 42));
            tools.add(tool);
        }
        content.add(tools, BorderLayout.SOUTH);
        var save = action("Сохранить", true, () -> {
            boolean oldFont = config.pixelFont, oldMotion = config.animations;
            var oldBackground = config.homeBackground;
            config.homeBackground = HomeBackground.valueOf(backgrounds.getSelection().getActionCommand());
            config.pixelFont = font.getSelectedIndex() == 1;
            config.animations = motion.isSelected();
            if (!ui.saveAppearance.getAsBoolean()) {
                config.homeBackground = oldBackground;
                config.pixelFont = oldFont;
                config.animations = oldMotion;
                return;
            }
            if (versions.getSelectedItem() instanceof MinecraftVersion v && !v.equals(ui.versions.getSelectedItem()))
                ui.restoreVersion(v.id());
            ui.loaders.setSelectedItem(loaders.getSelectedItem());
            close();
            ui.refreshAppearance();
        });
        showSheet("Настройки", content, 474, save, font);
    }
}

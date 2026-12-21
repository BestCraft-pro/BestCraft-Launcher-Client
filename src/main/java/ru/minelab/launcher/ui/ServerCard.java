package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatClientProperties;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.util.function.Consumer;

import static ru.minelab.launcher.ui.LauncherPanel.*;
import static ru.minelab.launcher.ui.LauncherTheme.*;

/** The only action that starts a connection is the explicit Join button. */
final class ServerCard extends JPanel {
    private final JLabel name = new JLabel();
    private final JLabel online = new JLabel();
    private final JLabel badge = new JLabel("", SwingConstants.CENTER);
    private final JLabel compatibility = new JLabel();
    private final JLabel ad = new JLabel("Реклама");
    final JButton favorite = button("", LauncherIcon.STAR, "nav");
    final JButton address = button("", LauncherIcon.COPY, "tool");
    final JButton save = button("В Minecraft", LauncherIcon.ADD, "tool");
    final JButton join = button("Подключиться", LauncherIcon.JOIN, null);
    private Entry server;
    private boolean allowSave;
    private boolean allowJoin;
    private final Timer reset = new Timer(1500, e -> {
        if (server != null) address.setText(server.address());
    });

    ServerCard() {
        super(new BorderLayout(0, px(7)));
        setOpaque(false);
        setBorder(padding(12, 0, 0, 0));
        for (JLabel label : new JLabel[]{name, compatibility, online}) label.putClientProperty("html.disable", true);
        reset.setRepeats(false);
        address.addActionListener(e -> copyAddress(Toolkit.getDefaultToolkit().getSystemClipboard()));
        address.setHorizontalTextPosition(SwingConstants.LEADING);
        address.setPreferredSize(scaledSize(0, 36));
        save.setToolTipText("Добавить в список серверов Minecraft активной сборки");
        save.getAccessibleContext().setAccessibleName("Добавить в Minecraft");
        favorite.setPreferredSize(scaledSize(40, 40));
        favorite.setMargin(new Insets(0, 0, 0, 0));
        badge.setPreferredSize(scaledSize(36, 36));
        ad.setToolTipText("Пока действует размещение, сервер возвращается в список сетевой игры при запуске");

        JPanel header = transparent(new BorderLayout(px(10), 0));
        header.add(badge, BorderLayout.WEST);
        JPanel title = transparent(new GridLayout(2, 1));
        JPanel identity = transparent(new BorderLayout(px(6), 0));
        identity.add(name);
        identity.add(ad, BorderLayout.EAST);
        title.add(identity);
        JPanel stats = transparent(new BorderLayout(px(8), 0));
        stats.add(online, BorderLayout.WEST);
        stats.add(compatibility);
        title.add(stats);
        header.add(title);
        header.add(favorite, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);
        add(address);

        JPanel actions = transparent(new BorderLayout(px(8), 0));
        save.setPreferredSize(scaledSize(156, 42));
        join.setPreferredSize(scaledSize(0, 42));
        join.putClientProperty(FlatClientProperties.STYLE,
                "hoverBackground: #9163ea; focusedBackground: #9163ea; pressedBackground: #683bbf; borderWidth: 0");
        actions.add(save, BorderLayout.WEST);
        actions.add(join);
        add(actions, BorderLayout.SOUTH);
        refreshAppearance();
        setGameActions(false, false);
    }

    void refreshAppearance() {
        name.setFont(GameStyle.heading(16));
        font(online, Font.BOLD, 12);
        ad.setFont(GameStyle.body(12, true));
        compatibility.setFont(GameStyle.body(12, false));
        address.setFont(GameStyle.body(13, false));
        save.setFont(GameStyle.body(14, true));
        join.setFont(GameStyle.heading(14));
        online.setForeground(UIManager.getColor("BC.success"));
        ad.setForeground(UIManager.getColor("BC.gold"));
        compatibility.setForeground(UIManager.getColor("BC.muted"));
        join.setBackground(UIManager.getColor("BC.play"));
        join.setForeground(UIManager.getColor("BC.playInk"));
        revalidate();
    }

    @Override protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        g.setColor(UIManager.getColor("BC.edge"));
        g.fillRect(0, 0, getWidth(), px(1));
    }

    void bind(Consumer<Entry> onSave, Consumer<Entry> onJoin) {
        save.addActionListener(e -> { if (server != null) onSave.accept(server); });
        join.addActionListener(e -> { if (server != null) onJoin.accept(server); });
    }

    void setGameActions(boolean canSave, boolean canJoin) {
        allowSave = canSave;
        allowJoin = canJoin;
        boolean available = server != null && !server.host().isBlank();
        save.setEnabled(available && canSave);
        join.setEnabled(available && canJoin);
        address.setEnabled(available);
    }

    void display(Entry entry, Icon icon, boolean starred, String version, boolean promoted) {
        reset.stop();
        server = entry;
        setGameActions(allowSave, allowJoin);
        setVisible(entry != null);
        if (entry == null) return;
        setServerIcon(icon);
        ad.setVisible(promoted);
        favorite.setIcon(starred ? LauncherIcon.STARRED : LauncherIcon.STAR);
        favorite.setToolTipText(starred ? "Убрать из избранного" : "В избранное");
        favorite.getAccessibleContext().setAccessibleName(favorite.getToolTipText());
        name.setText(entry.name());
        name.setToolTipText("Сервер " + entry.name());
        String delay = entry.latencyMs() >= 0 ? "  ·  " + entry.latencyMs() + " мс" : "";
        online.setText(onlineText(entry) + delay);
        online.setToolTipText(online.getText() + " по данным мониторинга BestCraft");
        var status = ServerCompatibility.check(version, entry.versions());
        compatibility.setText(switch (status) {
            case SUPPORTED -> "Подходит " + version + "";
            case UNSUPPORTED -> "Другая версия";
            case UNKNOWN -> entry.versions().isBlank() ? "Версии не указаны" : "Версии " + entry.versions();
        });
        compatibility.setToolTipText(entry.versions().isBlank() ? null : "Версии сервера — " + entry.versions());
        if (entry.host().isBlank()) {
            address.setText("Нет публичного адреса Java");
            address.setToolTipText(null);
            address.setIcon(null);
            address.getAccessibleContext().setAccessibleName(address.getText());
            join.setToolTipText("Подключение по адресу Java недоступно");
            return;
        }
        address.setIcon(LauncherIcon.COPY);
        address.setText(entry.address());
        address.setToolTipText("Копировать адрес " + entry.address());
        address.getAccessibleContext().setAccessibleName("Копировать адрес " + entry.address());
        join.setToolTipText(status == ServerCompatibility.Status.UNSUPPORTED
                ? "Выбрать сборку для " + entry.versions() : "Подключиться к " + entry.address());
    }

    void setServerIcon(Icon icon) {
        badge.setIcon(icon == null ? LauncherIcon.BLOCK : icon);
    }

    static String count(int value) {
        return String.format(java.util.Locale.ROOT, "%,d", value).replace(',', ' ');
    }

    static String onlineText(Entry entry) {
        if (entry.players() < 0) return "Нет данных об онлайне";
        boolean capacityKnown = entry.capacity() > 0 && entry.capacity() >= entry.players();
        return "●  " + count(entry.players()) + (capacityKnown ? " / " + count(entry.capacity()) : " онлайн");
    }

    void copyAddress(java.awt.datatransfer.Clipboard clipboard) {
        if (server == null || server.host().isBlank()) return;
        try {
            clipboard.setContents(new StringSelection(server.address()), null);
            address.setText("Скопировано");
        } catch (IllegalStateException unavailable) {
            address.setText("Буфер занят");
        }
        reset.restart();
    }
}

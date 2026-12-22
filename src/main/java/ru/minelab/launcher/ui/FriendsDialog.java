package ru.minelab.launcher.ui;

import ru.minelab.launcher.auth.BestCraftClient.*;
import ru.minelab.launcher.auth.BestCraftClient.Action;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.util.List;

import static ru.minelab.launcher.ui.LauncherPanel.transparent;
import static ru.minelab.launcher.ui.LauncherTheme.*;

/** A snapshot belongs to a single verified account. No address or public presence is requested. */
final class FriendsDialog extends GameDialog {
    record Choice(String username, String code, String displayName) {
        @Override public String toString() { return "Choice[redacted]"; }
    }
    private record Row(Friend friend, Offer offer) {
        String username() { return friend.username(); }
        @Override public String toString() {
            if (offer != null) return "Приглашение в мир   ·   " + friend.displayName() + "   @" + username();
            String state = switch (friend.state()) {
                case FRIEND -> "Друг";
                case INCOMING -> "Входящая заявка";
                case OUTGOING -> "Заявка отправлена";
                case BLOCKED -> "Заблокирован";
            };
            return state + "   ·   " + friend.displayName() + "   @" + friend.username();
        }
    }

    private record Snapshot(Friends friends, List<Offer> offers, boolean invitationsUnavailable) {}
    private Snapshot last;
    private final JButton enter = action("Ввести код мира", false, () -> select(new Choice(null, null, null)));
    private final Social social;
    private final boolean playing;
    private final JList<Row> list = new JList<>();
    private final JTextField target = new JTextField();
    private final JCheckBox allow = new JCheckBox("Принимать заявки");
    private final JPanel commands = transparent(new FlowLayout(FlowLayout.LEADING, px(6), 0));
    private final JButton send = action("Добавить", true, this::request);
    private final JButton refresh = action("Обновить", false, () -> reload(false));
    private final Timer timer = new Timer(15000, e -> reload(true));
    private final JPanel center = transparent(new CardLayout());
    private final JLabel empty = text("Здесь появятся друзья, заявки и приглашения в мир.", 14, false);
    private boolean loading;
    private boolean accepting;
    private Choice choice;

    FriendsDialog(Window owner, Social social, boolean playing) {
        super(owner, "Друзья BestCraft", 656, 526);
        this.social = social;
        this.playing = playing;
        var root = new JPanel(new BorderLayout(0, px(10)));
        root.setBorder(padding(16, 20, 16, 20));
        var intro = transparent(new GridLayout(0, 1, 0, px(6)));
        var heading = transparent(new BorderLayout(px(10), 0));
        var me = text("@" + social.username(), 14, true);
        me.setToolTipText("@" + social.username());
        heading.add(me);
        heading.add(action("Копировать имя", false, this::copy), BorderLayout.EAST);
        intro.add(heading);
        var search = transparent(new BorderLayout(px(8), 0));
        target.putClientProperty("JTextField.placeholderText", "Вставьте @имя аккаунта BestCraft");
        target.getAccessibleContext().setAccessibleName("Имя друга на BestCraft.pro");
        target.addActionListener(e -> request());
        search.add(target);
        search.add(send, BorderLayout.EAST);
        intro.add(search);
        var options = transparent(new BorderLayout(px(6), 0));
        allow.addActionListener(e -> {
            boolean next = allow.isSelected();
            allow.setSelected(accepting);
            change(next ? Action.ALLOW_REQUESTS : Action.DENY_REQUESTS, null);
        });
        options.add(allow);
        options.add(refresh, BorderLayout.EAST);
        intro.add(options);
        root.add(intro, BorderLayout.NORTH);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(px(38));
        list.setFixedCellWidth(1);
        list.setFont(GameStyle.body(14, false));
        list.getAccessibleContext().setAccessibleName("Друзья, заявки и приглашения");
        list.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) actions(); });
        center.add(scroll(list), "list");
        empty.setHorizontalAlignment(SwingConstants.CENTER);
        center.add(empty, "empty");
        root.add(center);
        var bottom = transparent(new BorderLayout(0, px(7)));
        bottom.add(commands, BorderLayout.NORTH);
        var help = transparent(new GridLayout(0, 1, 0, px(3)));
        help.add(text(playing ? "В меню паузы откройте мир для сети. Затем выберите друга и пригласите его."
                : "В одиночной игре откройте мир для сети в меню паузы и вернитесь сюда.", 12, false));
        help.add(status);
        bottom.add(help);
        var close = transparent(new BorderLayout(px(6), 0));
        if (!playing) close.add(enter, BorderLayout.WEST);
        close.add(action("Закрыть", false, this::dispose), BorderLayout.EAST);
        bottom.add(close, BorderLayout.SOUTH);
        root.add(bottom, BorderLayout.SOUTH);
        setContentPane(root);
        allow.setEnabled(false);
        timer.start();
        reload(false);
    }

    Choice choice() { return choice; }

    private void select(Choice selected) {
        choice = selected;
        dispose();
    }

    private void copy() {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection("@" + social.username()), null);
            note("Отправьте это имя другу, чтобы он мог добавить вас.", false);
        } catch (IllegalStateException | SecurityException unavailable) {
            note("Буфер обмена недоступен.", true);
        }
    }

    private void request() {
        String name = target.getText().strip();
        if (!name.matches("@?[A-Za-z0-9._-]{1,80}") || name.replace("@", "").equalsIgnoreCase(social.username())) {
            note("Укажите @имя другого игрока из его профиля BestCraft.", true);
            return;
        }
        change(Action.REQUEST, name);
    }

    private void actions() {
        commands.removeAll();
        var row = list.getSelectedValue();
        list.setToolTipText(row == null ? null : "@" + row.username());
        if (row != null) {
            if (row.offer() != null) {
                if (!playing) commands.add(action("Открыть приглашение", true,
                        () -> select(new Choice(null, row.offer().code(), row.friend().displayName()))));
            } else {
                switch (row.friend().state()) {
                    case INCOMING -> {
                        addCommand("Принять", Action.ACCEPT, row);
                        addCommand("Отклонить", Action.DECLINE, row);
                    }
                    case OUTGOING -> addCommand("Отозвать заявку", Action.CANCEL, row);
                    case BLOCKED -> addCommand("Разблокировать", Action.UNBLOCK, row);
                    case FRIEND -> {
                        if (playing) commands.add(action("Пригласить в мир", true,
                                () -> select(new Choice(row.username(), null, row.friend().displayName()))));
                        addCommand("Удалить", Action.REMOVE, row);
                    }
                }
                if (row.friend().state() != Relationship.BLOCKED) addCommand("Заблокировать", Action.BLOCK, row);
            }
        }
        commands.revalidate();
        commands.repaint();
    }

    private void addCommand(String title, Action action, Row row) {
        commands.add(action(title, action == Action.ACCEPT, () -> {
            if ((action == Action.BLOCK || action == Action.REMOVE) && JOptionPane.showConfirmDialog(
                    this, title + " @" + row.username() + "?", "Друзья", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            change(action, row.username());
        }));
    }

    private Snapshot snapshot() throws Exception {
        var friends = social.list();
        if (playing || friends.entries().stream().noneMatch(f -> f.state() == Relationship.FRIEND))
            return new Snapshot(friends, List.of(), false);
        try {
            return new Snapshot(friends, social.invitations(), false);
        } catch (IOException failure) {
            if (failure instanceof RequestFailure error && (error.status == 401 || error.status == 403)) throw failure;
            return new Snapshot(friends, List.of(), true);
        }
    }

    private void change(Action action, String name) {
        loading = true;
        run(true, "Сохраняем…", () -> {
            social.change(action, name);
            return snapshot();
        }, snapshot -> {
            if (action == Action.REQUEST) target.setText("");
            display(snapshot, false);
            if (action == Action.REQUEST && !snapshot.invitationsUnavailable()) note("Заявка отправлена.", false);
        });
    }

    private void reload(boolean background) {
        if (loading) return;
        loading = true;
        run(false, background ? status.getText() : "Загружаем друзей…", this::snapshot, snapshot -> display(snapshot, background));
    }

    private void display(Snapshot snapshot, boolean background) {
        loading = false;
        if (background && snapshot.equals(last) && !snapshot.invitationsUnavailable()) return;
        boolean changed = !snapshot.equals(last);
        last = snapshot;
        if (snapshot.invitationsUnavailable()) note("Список друзей доступен. Приглашения временно недоступны.", true);
        else note("Список обновляется автоматически.", false);
        if (!changed) return;
        allow.setEnabled(true);
        accepting = snapshot.friends().allowRequests();
        allow.setSelected(accepting);
        Row previous = list.getSelectedValue();
        var rows = new java.util.ArrayList<Row>();
        for (var offer : snapshot.offers()) {
            snapshot.friends().entries().stream()
                    .filter(friend -> friend.state() == Relationship.FRIEND && friend.username().equals(offer.username()))
                    .findFirst().ifPresent(friend -> rows.add(new Row(friend, offer)));
        }
        for (var state : List.of(Relationship.INCOMING, Relationship.FRIEND, Relationship.OUTGOING, Relationship.BLOCKED))
            for (var friend : snapshot.friends().entries()) if (friend.state() == state) rows.add(new Row(friend, null));
        list.setListData(rows.toArray(Row[]::new));
        ((CardLayout) center.getLayout()).show(center, rows.isEmpty() ? "empty" : "list");
        if (!rows.isEmpty()) list.setSelectedIndex(Math.max(0, rows.indexOf(previous)));
        actions();
    }

    @Override void failed(Throwable failure) {
        loading = false;
        last = null;
        if (failure instanceof RequestFailure error) {
            if (error.status == 401 || error.status == 403) {
                timer.stop();
                list.setListData(new Row[0]);
                lockActions(true);
            }
            note(switch (error.status) {
                case 400 -> "Проверьте имя друга.";
                case 401, 403 -> "Войдите заново и разрешите доступ к друзьям.";
                case 404 -> "Игрок не найден или не принимает заявки.";
                case 409 -> "Список изменился. Обновите его и проверьте заявки.";
                case 429 -> "Достигнут лимит. Повторите позже.";
                default -> "Не удалось обновить список. Повторите позже.";
            }, true);
        } else note("Нет связи с BestCraft. Обновите список позже.", true);
    }

    @Override void lockActions(boolean locked) {
        for (var c : List.of(allow, refresh, send, target, list, enter)) c.setEnabled(!locked);
        for (var c : commands.getComponents()) c.setEnabled(!locked);
    }

    @Override public void dispose() {
        timer.stop();
        super.dispose();
    }
}

package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatClientProperties;
import ru.minelab.launcher.auth.BestCraftClient;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog;
import ru.minelab.launcher.minecraft.MapPlaces;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.MouseInputAdapter;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import static ru.minelab.launcher.ui.LauncherPanel.*;
import static ru.minelab.launcher.ui.LauncherTheme.*;

final class ServerPanel extends LauncherPanel.Card {
    private final LauncherConfig config;
    private AccountFavorites account;
    enum LocalFavorites {
        GUEST(""), OFFLINE("Гостевое избранное. Повторите вход в профиле"),
        NO_ACCESS("Войдите заново и разрешите синхронизацию избранного"),
        EXPIRED("Срок входа истёк. Войдите снова в профиле");

        final String note;
        LocalFavorites(String note) { this.note = note; }
    }

    private LocalFavorites local = LocalFavorites.GUEST;
    private final JPanel syncBar = transparent(new BorderLayout(px(4), 0));
    private final JLabel syncNote = label("", 12, Font.PLAIN);
    private final JButton merge = button("Добавить", null, "nav");
    private final JButton skip = button("Не переносить", null, "nav");
    final ServerFilters filters = new ServerFilters(this::applyFilters);
    private List<Entry> currentPage = List.of();
    private final BestCraftCatalog catalog = new BestCraftCatalog();
    private final ExecutorService requests = Executors.newFixedThreadPool(4);
    private final Map<Entry, Icon> icons = new HashMap<>();
    private final java.util.Set<Entry> favoriteIcons = new java.util.HashSet<>();
    private final JLabel title = new JLabel("Топ серверов");
    final JButton back = button("×", null, "nav");
    final JButton fullRanking = button("BestCraft.pro", LauncherIcon.GLOBE, "nav");
    private final JButton retry = button("Повторить", LauncherIcon.RETRY, "tool");
    private final JPanel empty = transparent(new GridBagLayout());
    private Runnable selectionChanged = () -> {};
    private final JLabel notice = label("", 13, Font.PLAIN);
    private final JScrollPane scroll = new JScrollPane();
    private final Timer expiry = new Timer(0, e -> expirePlaces());
    private List<Entry> organic = List.of();
    // Immutable snapshot shared with the game preparation worker.
    private volatile List<Entry> featured = List.of();
    private final Timer debounce = new Timer(350, e -> reload());
    private Future<?> request;
    private int revision;
    private boolean started;
    private BestCraftCatalog.Ranking source = BestCraftCatalog.Ranking.DEFAULT;
    private int hoverRow = -1;
    private List<Entry> results = List.of();
    private List<Entry> ranking = List.of();
    private List<MapPlaces.Reservation> placements = List.of();
    final JTextField search = new JTextField();
    final JList<Entry> list = new JList<>();
    final ServerCard card = new ServerCard();

    ServerPanel(LauncherConfig config) {
        setLayout(new BorderLayout(0, px(10)));
        setBorder(padding(12, 16, 16, 16));
        this.config = config;
        back.setToolTipText("Закрыть список (Esc)");
        back.getAccessibleContext().setAccessibleName("Закрыть список серверов");
        back.setPreferredSize(scaledSize(34, 34));
        fullRanking.setToolTipText("Открыть полный рейтинг BestCraft.pro");
        fullRanking.getAccessibleContext().setAccessibleName(fullRanking.getToolTipText());
        fullRanking.setPreferredSize(scaledSize(146, 34));
        JPanel heading = transparent(new BorderLayout(0, px(6)));
        JPanel bar = transparent(new BorderLayout(px(4), 0));
        bar.add(title);
        JPanel actions = transparent(new BorderLayout(px(4), 0));
        actions.add(fullRanking);
        actions.add(back, BorderLayout.EAST);
        bar.add(actions, BorderLayout.EAST);
        heading.add(bar, BorderLayout.NORTH);
        JPanel toolbar = transparent(new BorderLayout(px(4), 0));
        search.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Поиск сервера");
        search.getAccessibleContext().setAccessibleName("Поиск сервера по названию или IP");
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        JButton find = action(LauncherIcon.SEARCH, "Найти сервер");
        find.addActionListener(e -> search.postActionEvent());
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_LEADING_COMPONENT, find);
        toolbar.add(search);
        JButton refresh = action(LauncherIcon.RETRY, "Обновить список серверов");
        refresh.addActionListener(e -> {
            refreshFavorites();
            if (filters.favorites()) return;
            search.setText("");
            if (filters.personal()) filters.source.setSelectedItem(ServerFilters.Source.ALL);
            else reload();
        });
        toolbar.add(refresh, BorderLayout.EAST);
        heading.add(toolbar);
        filters.bindFilters(() -> account != null && filters.favorites() ? account.entries() : currentPage);
        filters.source.addActionListener(e -> changeSource());
        filters.favoritesButton.addActionListener(e -> {
            if (filters.favorites()) filters.source.setSelectedItem(ServerFilters.Source.ALL);
            else showFavorites();
        });
        var lower = transparent(new BorderLayout(0, px(4)));
        lower.add(filters);
        syncBar.add(syncNote);
        var choices = transparent(new GridLayout(1, 2, px(4), 0));
        merge.setToolTipText("Добавить локальное избранное в BestCraft без дублей");
        skip.setToolTipText("Оставить локальные серверы только в гостевом списке");
        merge.addActionListener(e -> { if (account != null) account.merge(config.favorites); });
        skip.addActionListener(e -> { if (account != null) account.merge(List.of()); });
        choices.add(merge);
        choices.add(skip);
        syncBar.add(choices, BorderLayout.EAST);
        syncBar.setVisible(false);
        lower.add(syncBar, BorderLayout.SOUTH);
        heading.add(lower, BorderLayout.SOUTH);
        add(heading, BorderLayout.NORTH);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(px(46));
        MouseInputAdapter hover = new MouseInputAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int row = list.locationToIndex(e.getPoint());
                hover(row >= 0 && list.getCellBounds(row, row).contains(e.getPoint()) ? row : -1);
            }

            @Override public void mouseExited(MouseEvent e) { hover(-1); }
        };
        list.addMouseMotionListener(hover);
        list.addMouseListener(hover);
        list.setFixedCellWidth(1); // The viewport determines the width even for long names.
        list.setCellRenderer(new ServerRow());
        ToolTipManager.sharedInstance().registerComponent(list);
        list.getAccessibleContext().setAccessibleName("Серверы BestCraft");
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateSelection();
        });
        list.registerKeyboardAction(e -> (card.address.isEnabled() ? card.address : card.favorite).requestFocusInWindow(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), WHEN_FOCUSED);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        JPanel info = transparent(new BorderLayout(0, px(12)));
        info.add(notice);
        retry.setPreferredSize(scaledSize(162, 40));
        retry.addActionListener(e -> reload());
        info.add(retry, BorderLayout.SOUTH);
        empty.add(info);
        notice.setHorizontalAlignment(SwingConstants.CENTER);
        add(scroll);
        add(card, BorderLayout.SOUTH);
        message("Загрузка серверов…");

        for (String shortcut : List.of("ctrl F", "meta F")) {
            registerKeyboardAction(e -> {
                search.requestFocusInWindow();
                search.selectAll();
            }, KeyStroke.getKeyStroke(shortcut), WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        }
        // Keep Enter local to the catalogue instead of invoking the window's default Play button.
        registerKeyboardAction(e -> {
            Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            if (focus instanceof AbstractButton button && button.isEnabled()) button.doClick(0);
        }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        debounce.setRepeats(false);
        search.registerKeyboardAction(e -> search.postActionEvent(), KeyStroke.getKeyStroke("ENTER"), WHEN_FOCUSED);
        search.registerKeyboardAction(e -> {
            if (!list.isSelectionEmpty()) list.requestFocusInWindow();
        }, KeyStroke.getKeyStroke("DOWN"), WHEN_FOCUSED);
        search.addActionListener(e -> {
            if (filters.personal()) applyFilters();
            else reload();
        });
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { filter(); }
            public void removeUpdate(DocumentEvent e) { filter(); }
            public void changedUpdate(DocumentEvent e) { filter(); }
        });
        refreshAppearance();
    }

    void onSelectionChanged(Runnable callback) {
        selectionChanged = callback;
    }

    Icon selectedIcon() {
        return icons.get(list.getSelectedValue());
    }

    void refreshAppearance() {
        title.setFont(GameStyle.heading(19));
        syncNote.setFont(GameStyle.body(12, false));
        merge.setFont(GameStyle.body(12, true));
        skip.setFont(GameStyle.body(12, false));
        back.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, px(24)));
        fullRanking.setFont(GameStyle.body(13, true));
        fullRanking.setForeground(UIManager.getColor("BC.gold"));
        search.setFont(GameStyle.body(14, false));
        filters.source.setFont(GameStyle.body(13, true));
        notice.setFont(GameStyle.body(14, true));
        card.refreshAppearance();
        revalidate();
        repaint();
    }

    private void hover(int row) {
        if (row == hoverRow) return;
        hoverRow = row;
        list.repaint();
    }

    void setPlacements(List<MapPlaces.Reservation> placements) {
        this.placements = List.copyOf(placements);
        expiry.stop();
        expiry.setRepeats(false);
        placements.stream().map(MapPlaces.Reservation::endsAt).min(Instant::compareTo).ifPresent(end -> {
            long delay = Math.min(end.getEpochSecond() - Instant.now().getEpochSecond() + 1, 86400);
            expiry.setInitialDelay((int) Math.max(1, delay * 1000));
            expiry.start();
        });
    }

    private void expirePlaces() {
        Instant now = Instant.now();
        setPlacements(placements.stream().filter(p -> p.active(now)).toList());
        featured = featured.stream().filter(entry -> MapPlaces.reserved(placements, entry, now).isPresent()).toList();
        ranking = MapPlaces.combine(featured, organic);
        if (search.getText().isBlank()) currentPage = ranking;
        applyFilters();
    }

    List<Entry> resolvePartners(List<MapPlaces.Reservation> places) throws InterruptedException {
        return catalog.featured(places, featured);
    }

    void start(Consumer<Entry> save, Consumer<Entry> join) {
        card.bind(save, join);
        started = true;
        reload();
    }

    void showFavorites() {
        filters.compatible.setSelected(false);
        filters.minimum.setValue(0);
        if (filters.mode.getItemCount() > 0) filters.mode.setSelectedIndex(0);
        search.setText("");
        filters.source.setSelectedItem(ServerFilters.Source.FAVORITES);
    }

    void bindFavorites(Path directory, BestCraftClient api, String token, long owner,
                       java.util.function.IntConsumer accessLost) {
        unbindFavorites();
        account = new AccountFavorites(directory, api, token, owner, List.copyOf(config.favorites),
                this::favoritesChanged, accessLost);
        favoritesChanged();
    }

    void unbindFavorites() {
        if (account == null) return;
        account.close();
        account = null;
        icons.keySet().removeAll(favoriteIcons);
        favoriteIcons.clear();
        if (filters.favorites()) search.setText("");
        favoritesChanged();
    }

    void localFavorites(LocalFavorites reason) {
        if (local == reason) return;
        local = reason;
        favoritesChanged();
    }

    void refreshFavorites() {
        if (account != null) {
            account.refresh();
        } else if (filters.favorites()) applyFilters();
    }

    boolean toggleAccountFavorite(Entry entry) {
        if (account == null) return false;
        account.toggle(entry);
        return true;
    }

    private boolean starred(Entry entry) {
        return account == null ? config.isFavorite(entry.address()) : account.contains(entry);
    }

    private void updateSyncBar() {
        int count = account == null ? 0 : account.candidates(config.favorites);
        boolean ask = count > 0 && account.status().isEmpty();
        String status = account != null ? account.status()
                : filters.favorites() || local == LocalFavorites.OFFLINE ? local.note : "";
        syncNote.setText(ask ? "На сайт? · " + count : status);
        syncNote.setToolTipText(ask ? "Добавить серверы с этого устройства в избранное аккаунта?" : status);
        merge.getParent().setVisible(ask);
        syncBar.setVisible(ask || !status.isEmpty() && !(filters.favorites() && account != null && account.entries().isEmpty()));
    }

    private void favoritesChanged() {
        if (account != null && !favoriteIcons.isEmpty()) {
            var active = new java.util.HashSet<>(account.entries());
            icons.keySet().removeIf(e -> favoriteIcons.contains(e) && !active.contains(e));
            favoriteIcons.retainAll(active);
        }
        if (filters.favorites()) applyFilters();
        else {
            updateSyncBar();
            updateSelection();
        }
        revalidate();
        repaint();
    }

    void close() {
        if (account != null) account.close();
        expiry.stop();
        debounce.stop();
        requests.shutdownNow();
    }

    void setGameActions(boolean canSave, boolean canJoin) {
        card.setGameActions(canSave, canJoin);
    }

    private void changeSource() {
        debounce.stop();
        revision++;
        if (request != null) request.cancel(true);
        if (filters.personal()) {
            if (filters.favorites() && account != null) refreshFavorites();
            filters.resetPage();
            return;
        }
        if (source != filters.ranking()) {
            source = filters.ranking();
            organic = ranking = currentPage = List.of();
            icons.clear();
        }
        filters.resetPage();
        reload();
    }

    private void filter() {
        if (requests.isShutdown()) return;
        revision++;
        if (request != null) request.cancel(true);
        String query = search.getText().strip().toLowerCase(Locale.ROOT);
        setPage(ranking.stream().filter(entry -> entry.name().toLowerCase(Locale.ROOT).contains(query)
                || entry.address().toLowerCase(Locale.ROOT).contains(query)).toList());
        if (!filters.personal()) {
            if (results.isEmpty()) message("Поиск…");
            debounce.restart();
        }
    }

    private void reload() {
        if (!started || requests.isShutdown() || filters.personal()) return;
        BestCraftCatalog.Ranking selectedRanking = filters.ranking();
        debounce.stop();
        if (request != null) request.cancel(true);
        int current = ++revision;
        Instant now = Instant.now();
        var placements = this.placements.stream().filter(p -> p.active(now)).toList();
        String query = search.getText().strip();
        if (results.isEmpty() && !filters.personal()) message("Загрузка серверов…");
        request = requests.submit(() -> {
            try {
                List<Entry> response = catalog.search(query, selectedRanking);
                List<Entry> partners = query.isEmpty() ? catalog.featured(placements, response) : List.of();

                SwingUtilities.invokeLater(() -> {
                    if (current != revision || requests.isShutdown()) return;
                    search.setToolTipText(null);
                    if (query.isEmpty()) {
                        Instant received = Instant.now();
                        featured = partners.stream().filter(entry ->
                                MapPlaces.reserved(this.placements, entry, received).isPresent()).toList();
                    }
                    showServers(response);
                    for (Entry entry : currentPage) {
                        if (!entry.icon().isBlank()) requests.execute(() -> loadIcon(entry, current));
                    }
                });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                SwingUtilities.invokeLater(() -> {
                    if (current != revision || requests.isShutdown()) return;
                    if (results.isEmpty()) message("Каталог недоступен", true);
                    else search.setToolTipText("Каталог недоступен. Показаны сохранённые результаты.");
                });
            }
        });
    }

    private void loadIcon(Entry entry, int current) {
        loadIcon(entry, current, null);
    }

    private void loadIcon(Entry entry, int current, AccountFavorites owner) {
        try {
            BufferedImage image = catalog.icon(entry);
            if (image == null) return;
            Icon icon = new ImageIcon(image.getScaledInstance(px(36), px(36), Image.SCALE_SMOOTH));
            SwingUtilities.invokeLater(() -> {
                if (requests.isShutdown() || (owner == null ? current != revision
                        : owner != account || !favoriteIcons.contains(entry))) return;
                icons.put(entry, icon);
                list.repaint();
                if (entry.equals(list.getSelectedValue())) {
                    card.setServerIcon(icon);
                    selectionChanged.run();
                }
            });
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // Missing server icons don't prevent selecting or joining a server.
        }
    }

    private void message(String text) {
        message(text, false);
    }

    private void message(String text, boolean canRetry) {
        retry.setVisible(canRetry);
        hover(-1);
        results = List.of();
        list.setListData(new Entry[0]);
        notice.setText(text);
        scroll.setViewportView(empty);
        updateSelection();
    }

    void showServers(List<Entry> page) {
        if (requests.isShutdown()) return;
        if (search.getText().isBlank()) {
            organic = List.copyOf(page);
            ranking = MapPlaces.combine(featured, organic);
            page = ranking;
        }
        setPage(page);
    }

    private void setPage(List<Entry> page) {
        currentPage = page;
        icons.keySet().removeIf(e -> !ranking.contains(e) && !page.contains(e) && !favoriteIcons.contains(e));
        filters.resetPage();
    }

    void setVersion(String version) {
        filters.version = version;
        if (filters.compatible.isSelected()) filters.resetPage();
        else updateSelection();
    }

    void applyFilters() {
        boolean favorites = filters.favorites();
        title.setText(!favorites ? "Топ серверов" : account == null ? "На устройстве" : "Избранное сайта");
        filters.favoritesButton.setIcon(favorites ? LauncherIcon.SERVERS : LauncherIcon.STAR);
        filters.favoritesButton.setText(favorites ? "К рейтингу" : "Избранное");
        updateSyncBar();
        var page = filters.apply(config, currentPage, ranking, search.getText(), account == null ? null : account.entries());
        if (page.isEmpty()) {
            if (filters.favorites() && (account == null ? config.favorites.isEmpty() : account.entries().isEmpty())) {
                message(account != null && !account.status().isEmpty()
                        ? account.status() : "Нажмите звезду в карточке сервера");
            } else if (filters.source.getSelectedItem() == ServerFilters.Source.RECENT && config.recentServers.isEmpty()) {
                message("Нет недавних серверов");
            } else message("Ничего не найдено");
            return;
        }
        hover(-1);
        Entry previous = list.getSelectedValue();
        results = page;
        if (account != null && filters.favorites() && !requests.isShutdown()) {
            var owner = account;
            for (var entry : page) {
                if (!entry.icon().isBlank() && favoriteIcons.add(entry))
                    requests.execute(() -> loadIcon(entry, 0, owner));
            }
        }
        list.setValueIsAdjusting(true);
        list.setListData(page.toArray(Entry[]::new));
        if (scroll.getViewport().getView() != list) scroll.setViewportView(list);
        Entry selected = page.stream().filter(e -> previous != null && (previous.serverId() > 0
                ? previous.serverId() == e.serverId() : previous.address().equals(e.address())))
                .findFirst().orElse(page.getFirst());
        list.setSelectedValue(selected, true);
        list.setValueIsAdjusting(false);
    }

    private void updateSelection() {
        Entry selected = list.getSelectedValue();
        card.display(selected, icons.get(selected), selected != null && starred(selected),
                filters.version, selected != null && promoted(selected));
        card.favorite.setEnabled(selected != null && (account == null || account.canEdit(selected)));
        if (account != null && selected != null && account.pending(selected))
            card.favorite.setToolTipText("Ожидает синхронизации");
        selectionChanged.run();
        list.repaint();
    }

    private static JButton action(LauncherIcon icon, String title) {
        JButton button = button("", icon, "nav");
        button.setPreferredSize(scaledSize(36, 40));
        button.setToolTipText(title);
        button.getAccessibleContext().setAccessibleName(title);
        return button;
    }

    private boolean promoted(Entry entry) {
        return MapPlaces.reserved(placements, entry, Instant.now()).isPresent();
    }

    // Never renumber a filtered list. Older responses can omit the position field.
    private String position(Entry entry) {
        if (filters.personal()) return "";
        if (entry.position() > 0) return Integer.toString(entry.position());
        for (int i = 0; i < organic.size(); i++) {
            Entry ranked = organic.get(i);
            if (ranked.address().equalsIgnoreCase(entry.address())) {
                return Integer.toString(ranked.position() > 0 ? ranked.position() : i + 1);
            }
        }
        return "";
    }

    private final class ServerRow extends JPanel implements ListCellRenderer<Entry> {
        private final JLabel rank = new JLabel("", SwingConstants.CENTER);
        private final JLabel icon = new JLabel();
        private final JLabel name = label("", 14, Font.BOLD);
        private final JLabel detail = label("", 12, Font.PLAIN);
        private final JLabel players = label("", 13, Font.PLAIN);
        private boolean selected;
        private boolean focused;
        private boolean hovered;

        ServerRow() {
            super(new BorderLayout(px(8), 0));
            setBorder(padding(4, 8, 4, 8));
            setOpaque(false);
            icon.setPreferredSize(scaledSize(36, 36));
            icon.setHorizontalAlignment(SwingConstants.CENTER);
            rank.setPreferredSize(scaledSize(32, 36));
            rank.setFont(GameStyle.body(14, true));
            name.setFont(GameStyle.body(14, true));
            detail.setFont(GameStyle.body(12, false));
            font(players, Font.BOLD, 13);
            JPanel prefix = transparent(new BorderLayout(px(6), 0));
            prefix.add(rank, BorderLayout.WEST);
            prefix.add(icon);
            add(prefix, BorderLayout.WEST);
            JPanel text = transparent(new GridLayout(2, 1));
            name.putClientProperty("html.disable", true);
            detail.putClientProperty("html.disable", true);
            text.add(name);
            text.add(detail);
            add(text);
            add(players, BorderLayout.EAST);
        }

        @Override public Component getListCellRendererComponent(JList<? extends Entry> source, Entry entry,
                                                                 int index, boolean selected, boolean focus) {
            this.selected = selected;
            focused = focus;
            hovered = index == hoverRow;
            icon.setIcon(icons.getOrDefault(entry, LauncherIcon.CUBE));
            name.setText(entry.name());
            name.setIcon(starred(entry) ? LauncherIcon.STARRED : null);
            name.setForeground(source.getForeground());
            boolean promoted = promoted(entry);
            String place = promoted ? "" : position(entry);
            rank.setText(place);
            rank.setForeground(UIManager.getColor(List.of("1", "2", "3").contains(place) ? "BC.gold" : "BC.muted"));
            String ad = promoted ? "Реклама · " : "";
            String status = ServerCard.onlineText(entry);
            String subtitle = entry.host().isBlank() ? "Избранное BestCraft" : entry.address();
            detail.setText(ad + subtitle);
            detail.setForeground(UIManager.getColor(promoted ? "BC.gold" : "BC.muted"));
            players.setVisible(entry.players() >= 0);
            players.setForeground(UIManager.getColor("BC.success"));
            if (players.isVisible()) players.setText("●  " + ServerCard.count(entry.players()));
            String summary = (place.isEmpty() ? "Сервер " : "Место " + place + " · ")
                    + entry.name() + " · " + subtitle + " · " + ad + status;
            setToolTipText(summary);
            getAccessibleContext().setAccessibleName(summary);
            return this;
        }

        @Override protected void paintComponent(Graphics g) {
            int w = getWidth(), h = getHeight(), pad = px(2);
            if (selected || hovered) {
                g.setColor(UIManager.getColor(selected ? "BC.selected" : "BC.hover"));
                g.fillRoundRect(0, pad, w, h - 2 * pad, px(8), px(8));
            }
            if (selected) {
                g.setColor(UIManager.getColor("BC.accent"));
                g.fillRect(0, px(8), px(4), h - px(16));
            }
            if (focused) {
                g.setColor(UIManager.getColor("BC.accent"));
                g.drawRoundRect(0, pad, w - 1, h - 2 * pad - 1, px(8), px(8));
            }
        }
    }
}

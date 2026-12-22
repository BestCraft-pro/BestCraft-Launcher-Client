package ru.minelab.launcher.ui;

import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Ranking;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static ru.minelab.launcher.ui.LauncherPanel.*;
import static ru.minelab.launcher.ui.LauncherTheme.*;

final class ServerFilters extends JPanel {
    enum Source {
        ALL("Общий рейтинг"), VOTES("Топ по голосам"), ONLINE("Топ по онлайну"),
        FAVORITES("Избранное"), RECENT("Недавние");
        private final String label;
        Source(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    final JComboBox<Source> source = new JComboBox<>(Source.values());
    final JButton favoritesButton = button("Избранное", LauncherIcon.STAR, "nav");
    final JCheckBox compatible = new JCheckBox("Подходит выбранная версия");
    final JSpinner minimum = new JSpinner(new SpinnerNumberModel(0, 0, 1000000, 1));
    final JComboBox<String> mode = new JComboBox<>();
    private final JButton filters = button("", LauncherIcon.FILTER, "tool");
    private final JPanel pagination = transparent(new BorderLayout());
    private final JButton previous = button("‹", null, "nav");
    private final JButton next = button("›", null, "nav");
    private final JLabel pages = label("", 13, Font.PLAIN);
    private final Runnable changed;
    private int page;
    String version = "";

    ServerFilters(Runnable changed) {
        super(new BorderLayout(0, px(4)));
        this.changed = changed;
        JPanel row = transparent(new BorderLayout(px(4), 0));
        source.getAccessibleContext().setAccessibleName("Раздел каталога");
        row.add(source);
        filters.setPreferredSize(scaledSize(36, 36));
        filters.setToolTipText("Фильтры по версии, онлайну и режиму игры");
        filters.getAccessibleContext().setAccessibleName("Фильтры серверов");
        var actions = transparent(new BorderLayout(px(4), 0));
        favoritesButton.setPreferredSize(scaledSize(150, 36));
        actions.add(favoritesButton);
        actions.add(filters, BorderLayout.EAST);
        row.add(actions, BorderLayout.EAST);
        add(row);
        previous.setPreferredSize(scaledSize(40, 30));
        next.setPreferredSize(scaledSize(40, 30));
        previous.getAccessibleContext().setAccessibleName("Предыдущая страница");
        next.getAccessibleContext().setAccessibleName("Следующая страница");
        pages.setHorizontalAlignment(SwingConstants.CENTER);
        previous.addActionListener(e -> { page--; changed.run(); });
        next.addActionListener(e -> { page++; changed.run(); });
        pagination.add(previous, BorderLayout.WEST);
        pagination.add(pages);
        pagination.add(next, BorderLayout.EAST);
        pagination.setVisible(false);
        add(pagination, BorderLayout.SOUTH);
    }

    void resetPage() {
        page = 0;
        changed.run();
    }

    boolean personal() {
        return source.getSelectedItem() == Source.FAVORITES || source.getSelectedItem() == Source.RECENT;
    }

    Ranking ranking() {
        return switch ((Source) source.getSelectedItem()) {
            case ONLINE -> Ranking.ONLINE;
            case VOTES -> Ranking.VOTES;
            case ALL, FAVORITES, RECENT -> Ranking.DEFAULT;
        };
    }

    List<Entry> apply(LauncherConfig config, List<Entry> current, List<Entry> ranking, String query) {
        return apply(config, current, ranking, query, null);
    }

    boolean favorites() { return source.getSelectedItem() == Source.FAVORITES; }

    List<Entry> apply(LauncherConfig config, List<Entry> current, List<Entry> ranking, String query,
                      List<Entry> account) {
        Stream<Entry> entries = current.stream();
        if (account != null && favorites()) {
            String text = query.strip().toLowerCase(Locale.ROOT);
            entries = account.stream().filter(e -> e.name().toLowerCase(Locale.ROOT).contains(text)
                    || e.address().toLowerCase(Locale.ROOT).contains(text));
        } else if (personal()) {
            var saved = source.getSelectedItem() == Source.FAVORITES ? config.favorites : config.recentServers;
            String text = query.strip().toLowerCase(Locale.ROOT);
            entries = saved.stream().map(bookmark -> Stream.concat(current.stream(), ranking.stream())
                            .filter(e -> e.address().equalsIgnoreCase(bookmark.address())).findFirst()
                            .orElseGet(() -> Entry.saved(bookmark)))
                    .filter(e -> e.name().toLowerCase(Locale.ROOT).contains(text)
                            || e.address().toLowerCase(Locale.ROOT).contains(text));
        }
        int players = (int) minimum.getValue();
        List<Entry> matches = entries.filter(e -> players == 0 || e.players() >= players)
                .filter(e -> !compatible.isSelected() || ServerCompatibility.check(version, e.versions())
                        == ServerCompatibility.Status.SUPPORTED)
                .filter(e -> mode.getSelectedIndex() <= 0 || e.modes().contains(mode.getSelectedItem()))
                .toList();
        int last = Math.max(0, (matches.size() - 1) / 12);
        page = Math.clamp(page, 0, last);
        pagination.setVisible(last > 0);
        pages.setText((page + 1) + " / " + (last + 1));
        previous.setEnabled(page > 0);
        next.setEnabled(page < last);
        return matches.subList(page * 12, Math.min(matches.size(), page * 12 + 12));
    }

    void bindFilters(java.util.function.Supplier<List<Entry>> entries) {
        filters.addActionListener(event -> {
            boolean oldCompatible = compatible.isSelected();
            Object oldMinimum = minimum.getValue();
            String oldMode = mode.getSelectedIndex() > 0 ? (String) mode.getSelectedItem() : null;
            mode.removeAllItems();
            mode.addItem("Все режимы");
            var available = entries.get().stream().flatMap(e -> e.modes().stream()).distinct().sorted().toList();
            available.forEach(mode::addItem);
            if (oldMode != null) {
                if (!available.contains(oldMode)) mode.addItem(oldMode);
                mode.setSelectedItem(oldMode);
            }
            JPanel fields = transparent(new GridLayout(0, 1, 0, px(4)));
            fields.add(compatible);
            JLabel players = new JLabel("Игроков онлайн от");
            players.setLabelFor(minimum);
            fields.add(players);
            fields.add(minimum);
            JLabel modes = new JLabel("Режим игры");
            modes.setLabelFor(mode);
            fields.add(modes);
            fields.add(mode);
            int action = JOptionPane.showOptionDialog(this, fields, "Фильтры серверов",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null,
                    new String[]{"Применить", "Сбросить", "Отмена"}, "Применить");
            if (action == 1) {
                compatible.setSelected(false);
                minimum.setValue(0);
                mode.setSelectedIndex(0);
            } else if (action != 0) {
                compatible.setSelected(oldCompatible);
                minimum.setValue(oldMinimum);
                mode.setSelectedItem(oldMode == null ? mode.getItemAt(0) : oldMode);
                return;
            }
            boolean active = compatible.isSelected() || (int) minimum.getValue() > 0 || mode.getSelectedIndex() > 0;
            filters.setIcon(active ? LauncherIcon.CHECK : LauncherIcon.FILTER);
            resetPage();
        });
    }
}

package ru.minelab.launcher.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.auth.BestCraftClient;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Ranking;
import ru.minelab.launcher.minecraft.MapPlaces;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static ru.minelab.launcher.ui.LauncherTheme.*;

class ServerPanelTest {
    private static final List<Entry> SERVERS = IntStream.rangeClosed(1, 12)
            .mapToObj(i -> new Entry("Мир " + i, "server" + i + ".example", 25565, i, "1.21.11", "",
                    i, 100, i, List.of("Выживание")))
            .toList();

    @Test
    void accountFavoritesSearchPublicAddressesAndVersionsButNeverUsePrivateConnections() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var filters = new ServerFilters(() -> {});
            filters.source.setSelectedItem(ServerFilters.Source.FAVORITES);
            var connection = new BestCraftClient.JavaConnection("java.example.test", 25565, List.of("1.21.1"), 50, 8L);
            var visible = Entry.favorite(new BestCraftClient.Favorite(1, 2, "Public", 20, null, connection, List.of("PvP")));
            var hidden = Entry.favorite(new BestCraftClient.Favorite(3, 5, "Private", 10, null, null, List.of()));
            var all = List.of(visible, hidden);
            var guest = LauncherConfig.defaults();
            filters.version = "1.21.1";
            filters.compatible.setSelected(true);
            assertEquals(List.of(visible), filters.apply(guest, List.of(), List.of(), "JAVA.EXAMPLE", all));
            filters.compatible.setSelected(false);
            assertEquals(all, filters.apply(guest, List.of(), List.of(), "", all));
            var card = new ServerCard();
            card.setGameActions(true, true);
            card.display(hidden, null, true, filters.version, false);
            assertFalse(card.address.isEnabled());
            assertFalse(card.join.isEnabled());
            assertFalse(card.save.isEnabled());
            assertThrows(IllegalStateException.class, hidden::target);
            card.display(visible, null, true, filters.version, false);
            assertTrue(card.address.isEnabled());
            assertTrue(card.join.isEnabled());
            assertTrue(card.save.isEnabled());
            assertEquals("java.example.test", card.address.getText());
            assertEquals(List.of("PvP"), visible.modes());
        });
    }

    @Test
    void legacyMapPreferencesDoNotAffectTheSelectedBuild(@TempDir Path dir) throws Exception {
        for (boolean oldMode : new boolean[]{true, false}) {
            Files.writeString(dir.resolve("config.json"), "{\"interactiveMap\":" + oldMode + "}");
            var config = ConfigStore.loadOrCreate(dir);
            config.activeSettings().selectedMinecraftVersion = "1.21.11";
            ConfigStore.save(dir, config);
            var restored = ConfigStore.loadOrCreate(dir);
            assertEquals("1.21.11", restored.activeSettings().selectedMinecraftVersion);
        }
    }

    @Test
    void selectionFilteringAndLaunchActionsAtMinimumSize() throws Exception {
        for (boolean dark : new boolean[]{true, false}) {
            edt(() -> {
                install(dark);
                var servers = new ServerPanel(LauncherConfig.defaults());
                try {
                    servers.setSize(scaledSize(444, 552));
                    servers.setVersion("1.21.11");
                    servers.showServers(SERVERS);
                    servers.setGameActions(true, true);
                    layout(servers);
                    checkVisible(servers.back, servers.fullRanking, servers.search, servers.filters.source, servers.list);
                    assertTrue(servers.list.getVisibleRect().height >= 4 * servers.list.getFixedCellHeight());
                    ServerCard card = servers.card;
                    checkVisible(card.address, card.save, card.join, card.favorite);
                    assertFalse(card.save.getBounds().intersects(card.join.getBounds()));
                    assertTrue(card.join.getHeight() >= px(40));

                    List<Entry> joins = new ArrayList<>();
                    List<Entry> saves = new ArrayList<>();
                    card.bind(saves::add, joins::add);
                    servers.list.setSelectedIndex(2);
                    assertEquals(SERVERS.get(2).address(), card.address.getText());
                    servers.list.setSelectedIndex(1);
                    Entry second = SERVERS.get(1);
                    servers.search.setText("SERVER2.");
                    assertEquals(1, servers.list.getModel().getSize());
                    assertEquals(second, servers.list.getSelectedValue());
                    assertEquals(second.address(), card.address.getText());
                    assertTrue(rowText(servers, 0).startsWith("Место 2 "));
                    assertTrue(joins.isEmpty());

                    var clipboard = new Clipboard("test");
                    card.copyAddress(clipboard);
                    assertEquals(second.address(), clipboard.getData(DataFlavor.stringFlavor));
                    card.save.doClick(0);
                    assertEquals(List.of(second), saves);
                    assertTrue(joins.isEmpty());
                    card.join.doClick(0);
                    assertEquals(List.of(second), joins);
                    servers.setGameActions(false, false);
                    assertFalse(card.save.isEnabled());
                    assertFalse(card.join.isEnabled());
                    servers.search.setText("missing");
                    assertFalse(card.isVisible());
                    servers.search.setText("");
                    assertTrue(card.isVisible());
                    assertEquals(12, servers.list.getModel().getSize());
                } finally {
                    servers.close();
                }
                return null;
            });
        }
    }

    @Test
    void paidRowsAreLabelledAndOtherServersKeepTheirOriginalPosition() throws Exception {
        edt(() -> {
            install(true);
            var panel = new ServerPanel(LauncherConfig.defaults());
            try {
                var now = Instant.now();
                panel.setPlacements(List.of(new MapPlaces.Reservation(MapPlaces.Site.LIGHTHOUSE, 3,
                        now.minusSeconds(1), now.plusSeconds(60))));
                panel.showServers(SERVERS);
                panel.filters.minimum.setValue(3);
                panel.applyFilters();
                assertEquals(10, panel.list.getModel().getSize());
                assertTrue(rowText(panel, 0).contains("Реклама"));
                assertFalse(rowText(panel, 0).contains("Маяк"));
                assertTrue(rowText(panel, 1).startsWith("Место 4 "));
                panel.search.setText("запрос");
                panel.showServers(List.of(new Entry("Запрос", "new.example", 25565, 50, "", "")));
                assertFalse(rowText(panel, 0).contains("Место"));
                panel.showServers(List.of(new Entry("Запрос", "new.example", 25565, 50, "", "",
                        99, 120, 10, List.of(), 87)));
                assertTrue(rowText(panel, 0).startsWith("Место 87 "));
                panel.showServers(List.of());
                assertFalse(panel.card.isVisible());
            } finally {
                panel.close();
            }
            return null;
        });
    }

    @Test
    void switchingRankingsClearsPreviousResultsAndPreservesTheQuery() throws Exception {
        edt(() -> {
            install(false);
            var view = new ServerPanel(LauncherConfig.defaults());
            try {
                assertEquals(Ranking.DEFAULT, view.filters.ranking());
                view.showServers(SERVERS);
                view.filters.source.setSelectedItem(ServerFilters.Source.ONLINE);
                assertEquals(Ranking.ONLINE, view.filters.ranking());
                assertTrue(view.list.getSelectionModel().isSelectionEmpty());
                assertFalse(view.card.isVisible());
                view.showServers(SERVERS.reversed());
                assertEquals(SERVERS.getLast(), view.list.getSelectedValue());
                assertTrue(rowText(view, 0).startsWith("Место 1 "));
                view.search.setText("server3.");
                assertTrue(rowText(view, 0).startsWith("Место 10 "));
                view.filters.source.setSelectedItem(ServerFilters.Source.VOTES);
                assertEquals(Ranking.VOTES, view.filters.ranking());
                assertEquals("server3.", view.search.getText());
                assertEquals(0, view.list.getModel().getSize());
                view.filters.source.setSelectedItem(ServerFilters.Source.RECENT);
                assertEquals(Ranking.DEFAULT, view.filters.ranking());
                assertTrue(view.filters.personal());
            } finally {
                view.close();
            }
            return null;
        });
    }

    @Test
    void enterInSearchAndListNeverStartsGameOrConnects() throws Exception {
        edt(() -> {
            install(false);
            var config = LauncherConfig.defaults();
            config.toggleFavorite(SERVERS.getFirst().bookmark());
            var servers = new ServerPanel(config);
            try {
                var root = new JRootPane();
                var play = new JButton("Играть");
                play.addActionListener(e -> fail("Unexpected launch"));
                root.setDefaultButton(play);
                root.setContentPane(servers);
                servers.showServers(SERVERS);
                servers.filters.source.setSelectedItem(ServerFilters.Source.FAVORITES);
                assertNotNull(servers.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                        .get(KeyStroke.getKeyStroke("ENTER")));
                var actions = new ArrayList<Entry>();
                servers.card.bind(actions::add, actions::add);
                servers.card.setGameActions(true, true);
                for (JComponent control : List.of(servers.search, servers.list)) {
                    Object key = control.getInputMap().get(KeyStroke.getKeyStroke("ENTER"));
                    Action action = control.getActionMap().get(key);
                    assertNotNull(action);
                    assertTrue(action.isEnabled());
                    action.actionPerformed(new ActionEvent(control, 0, ""));
                }
                assertEquals(SERVERS.getFirst(), servers.list.getSelectedValue());
                assertTrue(actions.isEmpty());
            } finally {
                servers.close();
            }
            return null;
        });
    }

    private static String rowText(ServerPanel panel, int index) {
        Entry entry = panel.list.getModel().getElementAt(index);
        return panel.list.getCellRenderer().getListCellRendererComponent(panel.list, entry, index, false, false)
                .getAccessibleContext().getAccessibleName();
    }

    private static void checkVisible(JComponent... controls) {
        for (var c : controls) {
            assertTrue(c.isFocusable(), c.getAccessibleContext().getAccessibleName());
            assertTrue(c.isVisible());
            assertTrue(c.getWidth() > 0 && c.getHeight() > 0, c.getAccessibleContext().getAccessibleName());
            if (!(c instanceof JList<?>)) {
                assertEquals(c.getSize(), c.getVisibleRect().getSize(), c.getAccessibleContext().getAccessibleName());
            } else assertFalse(c.getVisibleRect().isEmpty());
        }
    }

    private static void layout(Container parent) {
        parent.doLayout();
        for (Component component : parent.getComponents()) {
            if (component instanceof Container child) layout(child);
        }
    }

    private static <T> T edt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }
}

package ru.minelab.launcher.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;
import ru.minelab.launcher.minecraft.MapPlaces;
import ru.minelab.launcher.minecraft.MapPlaces.Site;

import javax.swing.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MapPlacesTest {
    private static final Entry FIRST = entry(1, 23, "1.21", "Выживание");
    private static final Entry SECOND = entry(2, 101, "1.19.1-1.20.4", "RPG");
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final String PLACE = """
            {"site":"LIGHTHOUSE", "serverId":2, "startsAt":"2026-01-01T00:00:00Z",
             "endsAt":"2026-01-08T00:00:00Z"}
            """;

    private static Entry entry(long id, int players, String versions, String mode) {
        return new Entry("Мир " + id, "game" + id + ".example", 25565, players, versions, "",
                id, 500, 35, List.of(mode));
    }

    @Test
    void reservationsHaveHalfOpenIntervalsAndRejectConflicts(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("map-placements.json");
        assertTrue(MapPlaces.read(file, START).isEmpty());
        Files.writeString(file, "{\"placements\":[" + PLACE + "]}");
        assertEquals(1, MapPlaces.read(file, START).size());
        assertTrue(MapPlaces.read(file, START.minusSeconds(1)).isEmpty());
        assertTrue(MapPlaces.read(file, START.plusSeconds(7 * 86400)).isEmpty());
        for (String invalid : List.of(PLACE.replace("LIGHTHOUSE", "UNKNOWN"), PLACE.replace(":2,", ":0,"),
                PLACE + "," + PLACE.replace("LIGHTHOUSE", "BRIDGE"), PLACE + "," + PLACE.replace(":2,", ":3,"))) {
            Files.writeString(file, "{\"placements\":[" + invalid + "]}");
            assertThrows(IOException.class, () -> MapPlaces.read(file, START));
        }
    }

    @Test
    void placementOverridesRankAndSurvivesFiltering() throws Exception {
        var placement = new MapPlaces.Reservation(Site.LIGHTHOUSE, 2, Instant.EPOCH, Instant.MAX);
        assertEquals(List.of(SECOND, FIRST), MapPlaces.combine(List.of(SECOND), List.of(FIRST, SECOND)));
        assertEquals(Site.LIGHTHOUSE, MapPlaces.reserved(List.of(placement), SECOND, START).orElseThrow());
        assertTrue(MapPlaces.reserved(List.of(placement), FIRST, START).isEmpty());
        assertTrue(MapPlaces.reserved(List.of(), SECOND, START).isEmpty());
    }

    @Test
    void favoritesAndHistorySurviveRestartAndDoNotDependOnRank(@TempDir Path dir) throws Exception {
        var config = ConfigStore.loadOrCreate(dir);
        config.toggleFavorite(SECOND.bookmark());
        for (int i = 1; i < 16; i++) config.rememberServer(entry(i, 0, "", "").bookmark());
        config.rememberServer(FIRST.bookmark());
        config.rememberServer(FIRST.bookmark());
        ConfigStore.save(dir, config);
        var restored = ConfigStore.loadOrCreate(dir);
        assertTrue(restored.isFavorite(SECOND.address()));
        assertEquals(12, restored.recentServers.size());
        assertEquals(FIRST.bookmark(), restored.recentServers.getFirst());
        assertEquals(15, restored.recentServers.get(1).serverId());
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(false);
            ServerPanel panel = new ServerPanel(restored);
            try {
                panel.showServers(List.of(FIRST));
                panel.filters.source.setSelectedItem(ServerFilters.Source.FAVORITES);
                assertEquals(SECOND.address(), panel.list.getSelectedValue().address());
                assertEquals(-1, panel.list.getSelectedValue().players());
                panel.filters.source.setSelectedItem(ServerFilters.Source.RECENT);
                assertEquals(12, panel.list.getModel().getSize());
                assertEquals(FIRST, panel.list.getSelectedValue());
                panel.search.setText("game15.");
                assertEquals(1, panel.list.getModel().getSize());
                assertEquals(15, panel.list.getSelectedValue().serverId());
            } finally {
                panel.close();
            }
        });
        restored.toggleFavorite(SECOND.bookmark());
        assertTrue(restored.favorites.isEmpty());
    }

    @Test
    void impossibleServerCapacityIsNotAdvertised() {
        assertEquals("●  501 онлайн", ServerCard.onlineText(entry(3, 501, "", "")));
        assertEquals("●  23 / 500", ServerCard.onlineText(FIRST));
    }

    @Test
    void filtersCombineOnlineVersionAndMode() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var filters = new ServerFilters(() -> {});
            var all = List.of(FIRST, SECOND);
            var config = LauncherConfig.defaults();
            filters.version = "1.21.11";
            filters.compatible.setSelected(true);
            assertEquals(List.of(FIRST), filters.apply(config, all, all, ""));
            filters.minimum.setValue(100);
            assertTrue(filters.apply(config, all, all, "").isEmpty());
            filters.compatible.setSelected(false);
            filters.mode.addItem("Все");
            filters.mode.addItem("RPG");
            filters.mode.setSelectedIndex(1);
            assertEquals(List.of(SECOND), filters.apply(config, all, all, ""));
        });
    }
}

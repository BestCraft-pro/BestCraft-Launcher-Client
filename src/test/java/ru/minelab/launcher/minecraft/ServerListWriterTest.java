package ru.minelab.launcher.minecraft;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerListWriterTest {
    @TempDir
    Path game;

    private static final BestCraftCatalog.Entry PARTNER = new BestCraftCatalog.Entry(
            "Берег", "beach.example.net", 25565, 20, "", "", 3, 100, 8, List.of());
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final MapPlaces.Reservation LIGHTHOUSE = new MapPlaces.Reservation(
            MapPlaces.Site.LIGHTHOUSE, 3, NOW, NOW.plusSeconds(60));

    private boolean sync(Instant now) throws IOException {
        return ServerListWriter.syncPlaces(game, List.of(LIGHTHOUSE), List.of(PARTNER), now);
    }

    @Test
    void restoresRemovedPartnerOnNextLaunchWithoutTouchingPersonalRows() throws Exception {
        Path file = game.resolve("servers.dat");
        ServerListWriter.addServer(game, "Мой мир", "local.example.net");
        var personal = BinaryTagIO.reader().read(file);
        assertTrue(sync(NOW));
        var after = BinaryTagIO.reader().read(file);
        var rows = after.getList("servers");
        assertEquals(2, rows.size());
        assertEquals(PARTNER.address(), rows.getCompound(1).getString("ip"));
        assertTrue(rows.getCompound(1).getString("name").contains("Реклама"));
        assertFalse(sync(NOW.plusSeconds(1)));
        BinaryTagIO.writer().write(personal, file);
        assertTrue(sync(NOW.plusSeconds(2)));
        assertEquals(after, BinaryTagIO.reader().read(file));
        assertTrue(sync(LIGHTHOUSE.endsAt()));
        assertEquals(personal, BinaryTagIO.reader().read(file));
        assertFalse(sync(LIGHTHOUSE.endsAt()));
    }

    @Test
    void hiddenDirectConnectionDoesNotBlockAVisibleEntry() throws IOException {
        var hidden = entry("Личный", PARTNER.address()).putBoolean("hidden", true);
        var root = CompoundBinaryTag.builder().put("servers", ListBinaryTag.from(List.of(hidden))).build();
        var file = game.resolve("servers.dat");
        BinaryTagIO.writer().write(root, file);
        assertTrue(sync(NOW));
        assertFalse(sync(NOW));
        var rows = BinaryTagIO.reader().read(file).getList("servers");
        assertEquals(2, rows.size());
        assertEquals(hidden, rows.getCompound(0));
        assertFalse(rows.getCompound(1).getBoolean("hidden"));
        assertTrue(sync(LIGHTHOUSE.endsAt()));
        assertEquals(root, BinaryTagIO.reader().read(file));
        assertTrue(ServerListWriter.addServer(game, "Видимый", PARTNER.address()));
        assertFalse(sync(NOW));
        assertEquals(hidden, BinaryTagIO.reader().read(file).getList("servers").getCompound(0));
    }

    @Test
    void manuallySavingAPartnerKeepsItAfterThePlacementEnds() throws IOException {
        assertTrue(sync(NOW));
        assertTrue(ServerListWriter.addServer(game, "Мой берег", PARTNER.address()));
        assertFalse(sync(NOW));
        assertFalse(sync(LIGHTHOUSE.endsAt()));
        assertEquals(ListBinaryTag.from(List.of(entry("Мой берег", PARTNER.address()))),
                BinaryTagIO.reader().read(game.resolve("servers.dat")).getList("servers"));
    }

    @Test
    void neverTakesOverOrDeletesAPlayersEntry() throws Exception {
        var file = game.resolve("servers.dat");
        ServerListWriter.addServer(game, "Личный", "BEACH.EXAMPLE.NET:25565");
        byte[] before = Files.readAllBytes(file);
        assertFalse(sync(NOW));
        assertFalse(sync(LIGHTHOUSE.endsAt()));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void preservesEditsAndFailsClosedOnMalformedList() throws Exception {
        var file = game.resolve("servers.dat");
        assertTrue(sync(NOW));
        var root = BinaryTagIO.reader().read(file);
        var renamed = root.getList("servers").getCompound(0).putString("name", "Любимый мир");
        BinaryTagIO.writer().write(root.put("servers", ListBinaryTag.from(List.of(renamed))), file);
        assertFalse(sync(LIGHTHOUSE.endsAt()));
        assertEquals(renamed, BinaryTagIO.reader().read(file).getList("servers").getCompound(0));
        Files.writeString(file, "broken");
        assertThrows(IOException.class, () -> sync(NOW));
        assertEquals("broken", Files.readString(file));
    }

    @Test
    void onlyCurrentlyReservedIdsCanAppear() throws Exception {
        assertFalse(sync(NOW.minusSeconds(1)));
        var other = new BestCraftCatalog.Entry("Other", "other.example.net", 25565, 123, "", "");
        assertFalse(ServerListWriter.syncPlaces(game, List.of(LIGHTHOUSE), List.of(other), NOW));
        assertFalse(Files.exists(game.resolve("servers.dat")));
    }

    @Test
    void createsVanillaListWithoutForcingAResourcePack() throws IOException {
        assertTrue(ServerListWriter.addServer(game, "Сервер 🐱", "play.example.net"));

        assertEquals(ListBinaryTag.from(List.of(entry("Сервер 🐱", "play.example.net"))),
                BinaryTagIO.reader().read(game.resolve("servers.dat")).getList("servers"));
    }

    @Test
    void appendsInOrderAndPreservesRootNameAndExistingTags() throws IOException {
        CompoundBinaryTag first = entry("Первый", "first.example.net")
                .putBoolean("acceptTextures", false)
                .putString("icon", "data:image/png;base64,abc")
                .putByteArray("custom", new byte[]{1, 2, 3});
        CompoundBinaryTag second = entry("Второй", "second.example.net")
                .put("settings", CompoundBinaryTag.builder().putIntArray("pins", new int[]{5, 6}).build());
        CompoundBinaryTag before = CompoundBinaryTag.builder()
                .putInt("DataVersion", 4567)
                .put("servers", ListBinaryTag.from(List.of(first, second)))
                .build();
        Path serverFile = game.resolve("servers.dat");
        BinaryTagIO.writer().writeNamed(Map.entry("Example root", before), serverFile);
        Files.writeString(game.resolve("servers.dat_old"), "backup");

        assertTrue(ServerListWriter.addServer(game, "Третий", "third.example.net"));

        CompoundBinaryTag after = before.put("servers", ListBinaryTag.from(List.of(
                first, second, entry("Третий", "third.example.net"))));
        assertEquals(Map.entry("Example root", after), BinaryTagIO.reader().readNamed(serverFile));
        assertEquals("backup", Files.readString(game.resolve("servers.dat_old")));
    }

    @Test
    void duplicateIsANoOpWithDefaultPortCaseAndIpv6Brackets() throws IOException {
        assertTrue(ServerListWriter.addServer(game, "Первый", "PLAY.Example.net:25565"));
        assertTrue(ServerListWriter.addServer(game, "IPv6", "[2001:DB8::1]:25565"));
        Path serverFile = game.resolve("servers.dat");
        byte[] before = Files.readAllBytes(serverFile);

        assertFalse(ServerListWriter.addServer(game, "Повтор", "play.example.net"));
        assertFalse(ServerListWriter.addServer(game, "Повтор IPv6", "2001:db8::1"));
        assertArrayEquals(before, Files.readAllBytes(serverFile));
        assertTrue(ServerListWriter.addServer(game, "Другой порт", "play.example.net:25566"));
    }

    @Test
    void concurrentRequestsPreserveBothServers() throws Exception {
        BinaryTagIO.writer().write(CompoundBinaryTag.builder().put("servers", ListBinaryTag.empty()).build(),
                game.resolve("servers.dat"));

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> ServerListWriter.addServer(game, "Первый", "first.example.net"));
            var second = executor.submit(() -> ServerListWriter.addServer(game, "Второй", "second.example.net"));
            assertTrue(first.get());
            assertTrue(second.get());
        }

        var servers = BinaryTagIO.reader().read(game.resolve("servers.dat")).getList("servers");
        assertEquals(2, servers.size());
        assertTrue(servers.stream().anyMatch(entry("Первый", "first.example.net")::equals));
        assertTrue(servers.stream().anyMatch(entry("Второй", "second.example.net")::equals));
    }

    @Test
    void refusesToReplaceCorruptList() throws IOException {
        Path serverFile = game.resolve("servers.dat");
        byte[] corrupt = {10, 0, 0, 9, 0, 7};
        Files.write(serverFile, corrupt);

        assertThrows(IOException.class, () -> ServerListWriter.addServer(game, "Тест", "play.example.net"));
        assertArrayEquals(corrupt, Files.readAllBytes(serverFile));
    }

    @Test
    void refusesToReplaceDocumentWithUnexpectedServersTag() throws IOException {
        Path serverFile = game.resolve("servers.dat");
        BinaryTagIO.writer().write(CompoundBinaryTag.builder().putString("servers", "old").build(), serverFile);
        byte[] before = Files.readAllBytes(serverFile);

        assertThrows(IOException.class, () -> ServerListWriter.addServer(game, "Тест", "play.example.net"));
        assertArrayEquals(before, Files.readAllBytes(serverFile));
    }

    @Test
    void failureDuringWriteKeepsTheOriginalAndRemovesTheTemporaryFile() throws IOException {
        ServerListWriter.addServer(game, "Первый", "first.example.net");
        Path serverFile = game.resolve("servers.dat");
        byte[] before = Files.readAllBytes(serverFile);

        assertThrows(IOException.class,
                () -> ServerListWriter.addServer(game, "X".repeat(65_536), "second.example.net"));
        assertArrayEquals(before, Files.readAllBytes(serverFile));
        try (var files = Files.list(game)) {
            assertEquals(List.of(serverFile), files.toList());
        }
    }

    private static CompoundBinaryTag entry(String name, String address) {
        return CompoundBinaryTag.builder().putString("name", name).putString("ip", address).build();
    }
}

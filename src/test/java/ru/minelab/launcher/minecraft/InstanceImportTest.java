package ru.minelab.launcher.minecraft;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InstanceImportTest {
    @TempDir Path temp;

    @Test void inspectFindsMinecraftAndWorldsWithoutFollowingLinks() throws Exception {
        Path game = temp.resolve("source/.minecraft"); Files.createDirectories(game.resolve("saves/World/region"));
        Files.writeString(game.resolve("saves/World/level.dat"), "data");
        Files.writeString(game.resolve("saves/World/region/r.0.0.mca"), "region");
        Files.createDirectories(game.resolve("versions/1.20.1-fabric"));
        try { Files.createSymbolicLink(game.resolve("saves/outside"), temp); } catch (UnsupportedOperationException | java.io.IOException ignored) { }
        InstanceImport.Profile found = InstanceImport.inspect(temp.resolve("source"));
        assertEquals("1.20.1-fabric", found.version());
        assertEquals("fabric", found.loader());
        assertEquals(1, found.worlds().size());
    }

    @Test void importsWorldWithoutOverwritingExistingAndKeepsSource() throws Exception {
        Path game = temp.resolve("source"); Path world = game.resolve("saves/World");
        Files.createDirectories(world.resolve("region")); Files.writeString(world.resolve("level.dat"), "level");
        Files.writeString(world.resolve("region/a.mca"), "region");
        InstanceImport.Profile found = InstanceImport.inspect(game);
        Path configDir = temp.resolve("config"); LauncherConfig config = ConfigStore.loadOrCreate(configDir); config.client.clientDirectory = temp.resolve("client").toString();
        String id = InstanceImport.importWorlds(configDir, config, "default", null, found, List.of(found.worlds().getFirst().relativePath()));
        assertEquals("default", id);
        assertEquals("level", Files.readString(config.gameDirectory(id).resolve("saves/World/level.dat")));
        assertTrue(Files.exists(world.resolve("level.dat")));
        assertThrows(Exception.class, () -> InstanceImport.importWorlds(configDir, config, id, null, found, List.of(found.worlds().getFirst().relativePath())));
    }

    @Test void profileImportCopiesAllowlistedFilesOnly() throws Exception {
        Path game = temp.resolve("source"); Files.createDirectories(game.resolve("mods")); Files.createDirectories(game.resolve("config"));
        Files.writeString(game.resolve("mods/ok.jar"), "jar"); Files.writeString(game.resolve("mods/run.sh"), "script");
        Files.writeString(game.resolve("options.txt"), "options"); Files.writeString(game.resolve("token.json"), "secret");
        Files.writeString(game.resolve("config/private.txt"), "private");
        InstanceImport.Profile found = InstanceImport.inspect(game);
        Path configDir = temp.resolve("config-store"); LauncherConfig config = ConfigStore.loadOrCreate(configDir); config.client.clientDirectory = temp.resolve("client").toString();
        String id = InstanceImport.importProfile(configDir, config, "Migrated", found);
        Path destination = config.gameDirectory(id);
        assertTrue(Files.exists(destination.resolve("mods/ok.jar")));
        assertTrue(Files.exists(destination.resolve("options.txt")));
        assertFalse(Files.exists(destination.resolve("mods/run.sh")));
        assertFalse(Files.exists(destination.resolve("token.json")));
        assertFalse(Files.exists(destination.resolve("config/private.txt")));
    }

    @Test void importsSelectedPrismWorldWithDimensionsAndSafeSettings() throws Exception {
        Path source = temp.resolve("Призм");
        Path game = source.resolve(".minecraft");
        Path dir = game.resolve("saves/Замок");
        Files.createDirectories(dir.resolve("DIM-1/region"));
        Files.createDirectories(dir.resolve("DIM1/region"));
        Files.writeString(dir.resolve("DIM-1/region/r.0.0.mca"), "nether");
        Files.writeString(dir.resolve("DIM1/region/r.0.1.mca"), "end");
        Files.writeString(dir.resolve("level.dat"), "level");
        Files.createDirectories(game.resolve("saves/Второй"));
        Files.writeString(game.resolve("saves/Второй/level.dat"), "other");
        Files.createDirectories(game.resolve("config"));
        Files.writeString(game.resolve("config/graphics.json"), "{\"shadows\":true}");
        Files.writeString(game.resolve("config/account.toml"), "access_token = 'test-fixture'");
        Files.writeString(source.resolve("mmc-pack.json"), """
                {"components":[{"uid":"net.minecraft","version":"1.21.1"},{"uid":"net.fabricmc.fabric-loader"}]}""");
        var profile = InstanceImport.inspect(source);
        var configDir = temp.resolve("config");
        var config = ConfigStore.loadOrCreate(configDir);
        config.client.clientDirectory = temp.resolve("client").toString();
        var result = InstanceImport.execute(configDir, config, new InstanceImport.Request(profile,
                List.of(Path.of("saves/Замок")), true, null, "Новая", InstanceImport.Duplicate.FAIL), f -> {});
        var target = config.gameDirectory(result.id());
        assertEquals(1, result.copied());
        assertEquals("1.21.1", config.activeSettings().selectedMinecraftVersion);
        assertEquals("FABRIC", config.activeSettings().selectedLoaderType);
        assertTrue(Files.exists(target.resolve("config/graphics.json")));
        assertFalse(Files.exists(target.resolve("config/account.toml")));
        assertFalse(Files.exists(target.resolve("saves/Второй")));
        assertEquals("nether", Files.readString(target.resolve("saves/Замок/DIM-1/region/r.0.0.mca")));
        assertEquals("end", Files.readString(target.resolve("saves/Замок/DIM1/region/r.0.1.mca")));
    }

    @Test void duplicateCanBeSkippedOrCopiedWithoutOverwriting() throws Exception {
        var old = temp.resolve("старый");
        var w = Path.of("saves/Мир");
        Files.createDirectories(old.resolve(w));
        Files.writeString(old.resolve(w).resolve("level.dat"), "original");
        var dir = temp.resolve("config");
        var config = ConfigStore.loadOrCreate(dir);
        config.client.clientDirectory = temp.resolve("game").toString();
        var profile = InstanceImport.inspect(old);
        Files.createDirectories(config.gameDirectory().resolve(w));
        var existing = config.gameDirectory().resolve(w).resolve("level.dat");
        Files.writeString(existing, "newer");
        for (var mode : List.of(InstanceImport.Duplicate.SKIP, InstanceImport.Duplicate.COPY)) {
            var result = InstanceImport.execute(dir, config, new InstanceImport.Request(profile, List.of(w), false,
                    "default", "", mode), f -> {});
            assertEquals(mode == InstanceImport.Duplicate.SKIP ? 0 : 1, result.copied());
            assertEquals("newer", Files.readString(existing));
        }
        assertEquals("original", Files.readString(config.gameDirectory().resolve("saves/Мир (1)/level.dat")));
    }

    @Test void cancellationConfigConflictAndOpenWorldPreserveSourceAndNoPartialBuild() throws Exception {
        var old = temp.resolve("source");
        var file = old.resolve("saves/World/level.dat");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "source");
        Path configDir = temp.resolve("config");
        var config = ConfigStore.loadOrCreate(configDir);
        config.client.clientDirectory = temp.resolve("client").toString();
        var scanned = InstanceImport.inspect(old);
        var paths = List.of(Path.of("saves/World"));
        var request = new InstanceImport.Request(scanned, paths, true, null, "Import", InstanceImport.Duplicate.FAIL);
        assertThrows(java.util.concurrent.CancellationException.class, () -> InstanceImport.execute(configDir,
                config, request, f -> { throw new java.util.concurrent.CancellationException(); }));
        try (var channel = java.nio.channels.FileChannel.open(file.resolveSibling("session.lock"),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            assertThrows(java.io.IOException.class, () -> InstanceImport.execute(configDir, config, request, f -> {}));
        }
        var other = ConfigStore.loadOrCreate(configDir);
        other.darkTheme = !other.darkTheme;
        ConfigStore.save(configDir, other);
        assertThrows(java.io.IOException.class, () -> InstanceImport.execute(configDir, config, request, f -> {}));
        assertEquals("source", Files.readString(file));
        assertEquals(1, config.instanceChoices().size());
        try (var dirs = Files.list(config.clientRoot().resolve("instances"))) { assertEquals(0, dirs.count()); }
    }

    @Test void refusesReplacedSavesDirectoryAndRedirectedDestination() throws Exception {
        var old = temp.resolve("old");
        var world = Path.of("saves/World");
        Files.createDirectories(old.resolve(world));
        Files.writeString(old.resolve(world).resolve("level.dat"), "unchanged");
        var scan = InstanceImport.inspect(old);
        var dir = temp.resolve("config");
        var config = ConfigStore.loadOrCreate(dir);
        config.client.clientDirectory = temp.resolve("client").toString();
        var outside = Files.createDirectory(temp.resolve("outside"));
        Files.createDirectories(config.gameDirectory());
        var saves = config.gameDirectory().resolve("saves");
        Files.createSymbolicLink(saves, outside);
        assertThrows(java.io.IOException.class, () -> InstanceImport.importWorlds(dir, config, "default", "", scan, List.of(world)));
        assertFalse(Files.exists(outside.resolve("World")));
        Files.delete(saves);
        Files.move(old.resolve("saves"), outside.resolve("saves"));
        Files.createSymbolicLink(old.resolve("saves"), outside.resolve("saves"));
        assertThrows(java.io.IOException.class, () -> InstanceImport.importWorlds(dir, config, "default", "", scan, List.of(world)));
        assertFalse(Files.exists(config.gameDirectory().resolve(world)));
    }

    @Test void readsCompressedWorldMetadataAndRejectsNestedDestination() throws Exception {
        var game = temp.resolve("old");
        var world = Files.createDirectories(game.resolve("saves/World"));
        try (var out = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(
                Files.newOutputStream(world.resolve("level.dat"))))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(10); out.writeUTF("Data");
            out.writeByte(8); out.writeUTF("LevelName"); out.writeUTF("Старый замок");
            out.writeByte(10); out.writeUTF("Version");
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("1.20.4");
            out.write(new byte[3]);
        }
        var scan = InstanceImport.inspect(game);
        assertEquals("Старый замок", scan.worlds().getFirst().name());
        assertEquals("1.20.4", scan.worlds().getFirst().version());
        var config = LauncherConfig.defaults();
        config.client.clientDirectory = world.resolve("data/nested").toString();
        assertThrows(java.io.IOException.class, () -> InstanceImport.importProfile(temp.resolve("config"), config, "Copy", scan));
        assertFalse(Files.exists(world.resolve("data")));
    }

    @Test void impossibleSpaceRequirementLeavesNoPartialData() throws Exception {
        var game = Files.createDirectories(temp.resolve("old/mods")).getParent().toRealPath();
        var profile = new InstanceImport.Profile(game, game, "1.21.1", "fabric", List.of(), Long.MAX_VALUE, List.of());
        var config = LauncherConfig.defaults();
        config.client.clientDirectory = temp.resolve("client").toString();
        var failure = assertThrows(java.io.IOException.class, () ->
                InstanceImport.importProfile(temp.resolve("config"), config, "New", profile));
        assertTrue(failure.getMessage().contains("Недостаточно места"));
        assertEquals(1, config.instanceChoices().size());
    }
}

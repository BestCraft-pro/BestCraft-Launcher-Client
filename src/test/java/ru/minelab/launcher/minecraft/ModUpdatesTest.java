package ru.minelab.launcher.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModUpdatesTest {
    @TempDir Path temp;
    private ModInstaller installer;
    private ModUpdates updates;
    private Path game;
    private Path mods;
    private JsonObject old;
    private JsonObject next;
    private JsonObject response;
    private boolean corrupt;
    private boolean interrupt;

    @BeforeEach
    void prepare() throws Exception {
        var config = LauncherConfig.defaults();
        config.client.clientDirectory = temp.toString();
        game = config.gameDirectory();
        mods = game.resolve("mods");
        old = version(1);
        next = version(2);
        response = old;
        installer = new ModInstaller(config, url -> {
            if (url.contains("/version?")) {
                var versions = new JsonArray();
                versions.add(response);
                return versions;
            }
            return JsonParser.parseString("""
                    {"id":"abc","title":"A","project_type":"mod","client_side":"required"}""");
        }, (uri, staged, size) -> {
            if (interrupt) throw new InterruptedException();
            Files.writeString(staged, corrupt ? "XX" : uri.getPath().contains("one") ? "11" : "22");
        });
        updates = new ModUpdates(installer, new ModCatalog(installer), hashes -> {
            var json = new JsonObject();
            for (var hash : hashes) json.add(hash, old);
            return json;
        });
    }

    private JsonObject version(int sequence) throws IOException {
        var name = sequence == 1 ? "one" : "two";
        var sample = Files.writeString(temp.resolve("sample"), sequence == 1 ? "11" : "22");
        return JsonParser.parseString("""
                {"project_id":"abc","id":"v%d","version_number":"0.%d","version_type":"release",
                "game_versions":["1.21"],"loaders":["fabric"],"changelog":"Notes","date_published":"2025-01-0%dT00:00:00Z",
                "files":[{"url":"https://cdn.modrinth.com/%s.jar","filename":"%s.jar","hashes":{"sha1":"%s"},"size":2}]}"""
                .formatted(sequence, sequence, sequence, name, name, Sha1.hex(sample))).getAsJsonObject();
    }

    private void install() throws Exception {
        installer.install(installer.resolve("abc", "1.21", LoaderType.FABRIC), null);
        response = next;
    }

    private List<ModUpdates.Update> check() throws Exception {
        return updates.check(game, "1.21", LoaderType.FABRIC).updates();
    }

    @Test
    void updateAndRollbackPreserveTheUsersFiles() throws Exception {
        install();
        var user = Files.writeString(mods.resolve("local.jar"), "local data");
        var selected = check();
        assertEquals(1, selected.size());
        var update = selected.getFirst();
        assertEquals("0.1", update.current());
        assertEquals("0.2", update.target());
        assertEquals("Notes", update.changelog());
        assertFalse(ModUpdates.canRollback(game));
        assertEquals("11", Files.readString(mods.resolve("one.jar")));
        assertThrows(IOException.class, () -> updates.apply(temp.resolve("another"), selected, null));
        updates.apply(game, selected, null);
        assertEquals("22", Files.readString(mods.resolve("two.jar")));
        assertFalse(Files.exists(mods.resolve("one.jar")));
        assertTrue(check().isEmpty());
        assertTrue(ModUpdates.canRollback(game));
        assertThrows(IOException.class, () -> updates.apply(game, selected, null));
        ModUpdates.rollback(game);
        assertFalse(Files.exists(mods.resolve("two.jar")));
        assertEquals("11", Files.readString(mods.resolve("one.jar")));
        assertEquals("local data", Files.readString(user));
        assertFalse(ModUpdates.canRollback(game));
        assertEquals("v1", ModStore.read(game).get("MODRINTH:abc").versionId());
    }

    @Test
    void refusesToReplaceFilesChangedSinceScanOrAfterUpdate() throws Exception {
        install();
        var selected = check();
        Files.writeString(mods.resolve("one.jar"), "user edits");
        assertThrows(IOException.class, () -> updates.apply(game, selected, null));
        assertEquals("user edits", Files.readString(mods.resolve("one.jar")));
        Files.writeString(mods.resolve("one.jar"), "11");
        updates.apply(game, selected, null);
        Files.writeString(mods.resolve("two.jar"), "other edits");
        assertThrows(IOException.class, () -> ModUpdates.rollback(game));
        assertEquals("other edits", Files.readString(mods.resolve("two.jar")));
        assertTrue(ModUpdates.canRollback(game));
    }

    @Test
    void corruptDownloadAndCancellationKeepTheWholeOriginalSet() throws Exception {
        install();
        var selected = check();
        corrupt = true;
        assertThrows(IOException.class, () -> updates.apply(game, selected, null));
        interrupt = true;
        assertThrows(InterruptedException.class, () -> updates.apply(game, selected, null));
        assertFalse(ModUpdates.canRollback(game));
        assertEquals("11", Files.readString(mods.resolve("one.jar")));
        assertFalse(Files.exists(mods.resolve("two.jar")));
        assertEquals("v1", ModStore.read(game).get("MODRINTH:abc").versionId());
    }

    @Test
    void manualIdentificationRequiresUnambiguousPrimaryHashAndPreservesOriginalName() throws Exception {
        Files.createDirectories(mods);
        var jar = Files.writeString(mods.resolve("renamed.jar"), "11");
        response = next;
        assertTrue(updates.check(game, "1.21", LoaderType.FABRIC, false).updates().isEmpty());
        var duplicate = Files.copy(jar, mods.resolve("duplicate.jar"));
        assertTrue(check().isEmpty());
        Files.delete(duplicate);
        var selected = check();
        assertEquals(1, selected.size());
        updates.apply(game, selected, null);
        assertFalse(Files.exists(jar));
        assertEquals(Set.of("MODRINTH:abc"), ModUpdates.installed(game));
        ModUpdates.rollback(game);
        assertEquals("11", Files.readString(jar));
        assertTrue(ModUpdates.installed(game).isEmpty());
    }

    @Test
    void preflightReportsKnownConflictsAndUnselectedChanges() throws Exception {
        install();
        var plan = installer.resolve("abc", "1.21", LoaderType.FABRIC);
        assertThrows(IOException.class, () -> installer.preview(plan));
        assertEquals("11", Files.readString(mods.resolve("one.jar")));
        assertFalse(Files.exists(mods.resolve("two.jar")));
    }

    @Test
    void duplicateLoaderIdIsRejectedAcrossDifferentNamesAndContents() throws Exception {
        Files.createDirectories(mods);
        var original = mods.resolve("elsewhere.jar");
        writeMod(original, "first");
        var downloaded = temp.resolve("download.jar");
        writeMod(downloaded, "second");
        var source = old.getAsJsonArray("files").get(0).getAsJsonObject();
        source.getAsJsonObject("hashes").addProperty("sha1", Sha1.hex(downloaded));
        source.addProperty("size", Files.size(downloaded));
        var plan = installer.resolve("abc", "1.21", LoaderType.FABRIC);
        assertThrows(IOException.class, () -> ModStore.apply(game, plan.files, java.util.Map.of(),
                (uri, staged, size) -> Files.copy(downloaded, staged), null));
        assertFalse(Files.exists(mods.resolve("one.jar")));
        assertTrue(Files.exists(original));
    }

    private static void writeMod(Path path, String version) throws IOException {
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("fabric.mod.json"));
            JsonObject descriptor = new JsonObject();
            descriptor.addProperty("id", "sample");
            descriptor.addProperty("version", version);
            zip.write(descriptor.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    @Test
    void skipsUnstableOlderOrIncompatibleVersions() throws Exception {
        install();
        next.addProperty("version_type", "beta");
        assertTrue(check().isEmpty());
        next.addProperty("version_type", "release");
        next.addProperty("date_published", "2024-01-01T00:00:00Z");
        assertTrue(check().isEmpty());
        assertTrue(updates.check(game, "1.20", LoaderType.FABRIC).updates().isEmpty());
        assertTrue(updates.check(game, "1.21", LoaderType.FORGE).updates().isEmpty());
        assertTrue(updates.check(game, "1.21", LoaderType.VANILLA).updates().isEmpty());
    }
}

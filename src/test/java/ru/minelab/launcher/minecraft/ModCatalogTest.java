package ru.minelab.launcher.minecraft;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.ModCatalog.Source;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ModCatalogTest {
    @TempDir Path temp;

    @Test
    void searchFiltersAndCacheAreScopedToQueryAndPlatform() throws Exception {
        var online = new AtomicBoolean(true);
        var catalog = new ModCatalog(null, null, url -> {
            if (!online.get()) throw new IOException("offline");
            String decoded = URLDecoder.decode(url, StandardCharsets.UTF_8);
            for (var term : List.of("query=a&b", "versions:1.21.8", "categories:fabric",
                    "categories:magic", "offset=12", "project_type:mod")) assertTrue(decoded.contains(term));
            return JsonParser.parseString("""
                    {"hits":[{"project_id":"Id1","slug":"one","author":"A","title":"One","gallery":["photo"]}],
                     "total_hits":25}""");
        });
        var result = catalog.search(Source.ALL, "a&b", "magic", "1.21.8", LoaderType.FABRIC, 1);
        assertEquals(1, result.projects().size());
        assertTrue(result.more());
        assertEquals("MODRINTH:Id1", result.projects().getFirst().key());
        assertEquals(List.of("photo"), result.projects().getFirst().gallery());
        assertTrue(result.warnings().getFirst().contains("BESTCRAFT_CURSEFORGE_API_KEY"));
        online.set(false);
        var cached = catalog.search(Source.MODRINTH, "a&b", "magic", "1.21.8", LoaderType.FABRIC, 1);
        assertEquals(result.projects(), cached.projects());
        assertTrue(cached.warnings().getFirst().contains("кэша"));
        assertTrue(catalog.search(Source.MODRINTH, "different", "magic", "1.21.8", LoaderType.FABRIC, 1).projects().isEmpty());
        assertThrows(IOException.class, () -> catalog.image("https://cdn.modrinth.com@localhost/test.jpg"));
        assertThrows(IOException.class, () -> catalog.image("http://cdn.modrinth.com/test.jpg"));
    }

    @Test
    void curseForgeDependencyPlanPersistsExactVersionsAndNoApiKey() throws Exception {
        var config = LauncherConfig.defaults();
        config.client.clientDirectory = temp.toString();
        String hash = Sha1.hex(Files.writeString(temp.resolve("sample"), "ok"));
        List<String> downloaded = new ArrayList<>();
        var installer = new ModInstaller(config, url -> fail("Unexpected Modrinth"), (url, target, size) -> {
            downloaded.add(url.toString());
            Files.writeString(target, "ok");
        });
        AtomicBoolean restricted = new AtomicBoolean(false);
        ModCatalog catalog = new ModCatalog(installer, "fixture", url -> {
            if (url.contains("/mods/search")) {
                assertTrue(url.contains("gameId=432&classId=6"));
                assertTrue(url.contains("modLoaderType=4"));
                return JsonParser.parseString("""
                        {"data":[{"id":12,"name":"Project","slug":"project","authors":[{"name":"Author"}]}]}""");
            }
            int id = url.contains("/mods/12") ? 12 : 13;
            if (url.contains("/files?")) {
                return JsonParser.parseString("""
                        {"data":[{"modId":%d,"id":%d,"fileName":"mod%d.jar","fileLength":2,"isAvailable":true,
                        "gameVersions":["Fabric","1.21.8"],"fileDate":"2025-01-02T00:00:00Z","releaseType":1,
                        "hashes":[{"algo":1,"value":"%s"}],"downloadUrl":"https://mediafilez.forgecdn.net/files/%d.jar",
                        "dependencies":%s}]}""".formatted(id, id * 10, id, hash, id,
                        id == 12 ? "[{\"modId\":13,\"relationType\":3}]" : "[]"));
            }
            return JsonParser.parseString("""
                    {"data":{"gameId":432,"classId":6,"id":%d,"allowModDistribution":%b,"name":"Test"}}"""
                    .formatted(id, !restricted.get()));
        });
        var hit = catalog.search(Source.CURSEFORGE, "", "", "1.21.8", LoaderType.FABRIC, 0).projects().getFirst();
        assertEquals("Author", hit.author());
        assertEquals("https://www.curseforge.com/minecraft/mc-mods/project", hit.url());
        var plan = catalog.resolve(hit, "1.21.8", LoaderType.FABRIC);
        assertEquals(Source.CURSEFORGE, plan.source());
        assertEquals(List.of("mod13.jar", "mod12.jar"), plan.filenames());
        assertEquals(4, plan.size());
        installer.install(plan, null);
        installer.install(plan, null);
        assertEquals(2, downloaded.size());
        var game = config.gameDirectory();
        assertEquals(Set.of("CURSEFORGE:12", "CURSEFORGE:13"), ModUpdates.installed(game));
        var index = ModStore.read(game);
        assertEquals("120", index.get(hit.key()).versionId());
        assertNull(index.get(hit.key()).uri());
        assertFalse(Files.readString(game.resolve(".bestcraft-mods/index.json")).contains("fixture"));
        restricted.set(true);
        assertThrows(IOException.class, () -> catalog.resolve(hit, "1.21.8", LoaderType.FABRIC));
        assertEquals(2, downloaded.size());
    }

    @Test
    void requiredChecksumsAndRestrictedDownloadHosts() {
        for (String endpoint : List.of("https://other.invalid/file.jar", "http://media.forgecdn.net/file.jar",
                "https://media.forgecdn.net:9090/file.jar", "https://media.forgecdn.net@other.invalid/file.jar")) {
            assertThrows(IOException.class, () -> ModInstaller.checkedFile(Source.CURSEFORGE, "1", "1", "1", "Test",
                    "", true, "mod.jar", endpoint, "a".repeat(40), 3, java.util.Map.of(), Set.of()));
        }
    }
}

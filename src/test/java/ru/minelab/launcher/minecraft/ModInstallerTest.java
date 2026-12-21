package ru.minelab.launcher.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModInstallerTest {
    private static final String VERSION = "1.21.8";
    private static final String CDN = "https://cdn.modrinth.com/data/";
    private static final String FILTER = "/version?loaders=%5B%22fabric%22%5D&game_versions=%5B%221.21.8%22%5D";

    @TempDir
    Path root;

    private LauncherConfig config;
    private ModInstaller installer;
    private Path mods;
    private String sha1;
    private final Map<String, JsonElement> responses = new LinkedHashMap<>();
    private final List<String> downloaded = new ArrayList<>();

    @BeforeEach
    void prepare() throws IOException {
        config = LauncherConfig.defaults();
        config.client.clientDirectory = root.toString();
        mods = config.gameDirectory().resolve("mods");
        sha1 = Sha1.hex(Files.writeString(root.resolve("sample"), "ok"));
        installer = new ModInstaller(config, this::getFixture, (url, target, size) -> {
            assertEquals(2, size);
            downloaded.add(url.toString());
            Files.writeString(target, "ok");
        });
        responses.put("/project/test-mod", project("Root123", "test-mod", "mod", "optional"));
    }

    @Test
    void resolvesRequiredDependenciesBeforeWritingAndIgnoresOptionalOnes() throws Exception {
        JsonObject main = version("main", "Root123", VERSION, "fabric", "main.jar");
        main.add("dependencies", array(
                dependency("Dep123", "version2", "required"),
                dependency("NeverFetched", null, "optional")));
        responses.put("/project/Root123" + FILTER, array(main));
        responses.put("/project/Dep123", project("Dep123", "required-library", "mod", "required"));
        responses.put("/version/version2", version("version2", "Dep123", VERSION, "fabric", "library.jar"));

        ModInstaller.ModPlan plan = installer.resolve("test-mod", VERSION, LoaderType.FABRIC);

        assertEquals("test-mod", plan.projectName());
        assertEquals(List.of("library.jar", "main.jar"), plan.filenames());
        assertFalse(Files.exists(mods));
        assertTrue(downloaded.isEmpty());

        installer.install(plan, null);
        installer.install(plan, null);

        assertEquals(List.of(CDN + "library.jar", CDN + "main.jar"), downloaded);
        assertEquals("ok", Files.readString(mods.resolve("main.jar")));
        assertEquals("ok", Files.readString(mods.resolve("library.jar")));
    }

    @Test
    void installsRequiredModsOnlyInSelectedInstance() throws Exception {
        responses.put("/project/Root123" + FILTER, array(version("main", "Root123", VERSION, "fabric", "main.jar")));
        String original = config.activeInstanceId();
        String instance = config.createInstance("Fabric");
        config.selectInstance(instance);
        config.activeMods().modrinthProjects.add("test-mod");
        Path instanceMods = config.gameDirectory().resolve("mods");

        installer.installRequiredMods(VERSION, LoaderType.FABRIC, null);
        assertEquals("ok", Files.readString(instanceMods.resolve("main.jar")));

        config.selectInstance(original);
        installer.installRequiredMods(VERSION, LoaderType.FABRIC, null);
        assertFalse(Files.exists(mods));
        assertEquals(List.of(CDN + "main.jar"), downloaded);
    }

    @Test
    void rejectsServerOnlyProjectAndIncompatibleVersion() {
        responses.put("/project/test-mod", project("Root123", "test-mod", "mod", "unsupported"));

        assertThrows(IOException.class, () -> installer.resolve("test-mod", VERSION, LoaderType.FABRIC));

        responses.put("/project/test-mod", project("Root123", "test-mod", "mod", "optional"));
        responses.put("/project/Root123" + FILTER,
                array(version("main", "Root123", "1.20.1", "fabric", "main.jar")));

        assertThrows(IOException.class, () -> installer.resolve("test-mod", VERSION, LoaderType.FABRIC));
        assertTrue(downloaded.isEmpty());
    }

    @Test
    void rejectsIneligibleFileMetadataBeforeStartingDownloads() {
        for (String filename : List.of("../main.jar", "CON.jar", "bad\nname.jar", "main.zip")) {
            responses.put("/project/Root123" + FILTER, array(version("main", "Root123", VERSION, "fabric", filename)));
            assertThrows(IOException.class, () -> installer.resolve("test-mod", VERSION, LoaderType.FABRIC));
        }
        JsonObject main = version("main", "Root123", VERSION, "fabric", "main.jar");
        main.getAsJsonArray("files").get(0).getAsJsonObject().addProperty("url", "https://example.test/main.jar");
        responses.put("/project/Root123" + FILTER, array(main));
        assertThrows(IOException.class, () -> installer.resolve("test-mod", VERSION, LoaderType.FABRIC));
        assertTrue(downloaded.isEmpty());
    }

    @Test
    void preservesAnExistingDifferentJarWithoutDownloading() throws Exception {
        responses.put("/project/Root123" + FILTER, array(version("main", "Root123", VERSION, "fabric", "main.jar")));
        Path existing = Files.createDirectories(mods).resolve("main.jar");
        Files.writeString(existing, "different");

        ModInstaller.ModPlan plan = installer.resolve("test-mod", VERSION, LoaderType.FABRIC);

        assertThrows(IOException.class, () -> installer.install(plan, null));
        assertEquals("different", Files.readString(existing));
        assertTrue(downloaded.isEmpty());
    }

    @Test
    void corruptDownloadLeavesNoPublishedJarsOrTemporaryFiles() throws Exception {
        responses.put("/project/Root123" + FILTER, array(version("main", "Root123", VERSION, "fabric", "main.jar")));
        ModInstaller corrupted = new ModInstaller(config, this::getFixture,
                (url, target, size) -> Files.writeString(target, "NO"));

        ModInstaller.ModPlan plan = corrupted.resolve("test-mod", VERSION, LoaderType.FABRIC);
        assertThrows(IOException.class, () -> corrupted.install(plan, null));

        try (var files = Files.list(mods)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void vanillaAndLegacyVoiceChatSkipAutomaticDownloads() throws Exception {
        config.mods.modrinthProjects.add("simple-voice-chat");
        installer.installRequiredMods(VERSION, LoaderType.FABRIC, null);
        config.mods.modrinthProjects.add("test-mod");
        installer.installRequiredMods(VERSION, LoaderType.VANILLA, null);

        assertFalse(Files.exists(mods));
        assertTrue(downloaded.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> installer.resolve("test-mod", VERSION, LoaderType.VANILLA));
    }

    private JsonElement getFixture(String url) {
        String path = url.substring("https://api.modrinth.com/v2".length());
        JsonElement response = responses.get(path);
        if (response == null) {
            throw new AssertionError("Unexpected Modrinth request: " + url);
        }
        return response;
    }

    private JsonObject project(String id, String slug, String type, String clientSide) {
        JsonObject project = new JsonObject();
        project.addProperty("id", id);
        project.addProperty("slug", slug);
        project.addProperty("title", slug);
        project.addProperty("project_type", type);
        project.addProperty("client_side", clientSide);
        return project;
    }

    private JsonObject version(String id, String projectId, String gameVersion, String loader, String filename) {
        JsonObject version = new JsonObject();
        version.addProperty("id", id);
        version.addProperty("project_id", projectId);
        version.addProperty("version_type", "release");
        version.addProperty("date_published", "2026-01-08T12:00:00Z");
        JsonArray games = new JsonArray();
        games.add(gameVersion);
        version.add("game_versions", games);
        JsonArray loaders = new JsonArray();
        loaders.add(loader);
        version.add("loaders", loaders);
        JsonObject hashes = new JsonObject();
        hashes.addProperty("sha1", sha1);
        JsonObject file = new JsonObject();
        file.addProperty("filename", filename);
        file.addProperty("url", CDN + "main.jar");
        if (filename.equals("library.jar")) {
            file.addProperty("url", CDN + "library.jar");
        }
        file.addProperty("size", 2);
        file.addProperty("primary", true);
        file.add("hashes", hashes);
        version.add("files", array(file));
        return version;
    }

    private static JsonObject dependency(String projectId, String versionId, String type) {
        JsonObject dependency = new JsonObject();
        dependency.addProperty("project_id", projectId);
        dependency.addProperty("version_id", versionId);
        dependency.addProperty("dependency_type", type);
        return dependency;
    }

    private static JsonArray array(JsonElement... elements) {
        JsonArray array = new JsonArray();
        for (JsonElement element : elements) {
            array.add(element);
        }
        return array;
    }
}

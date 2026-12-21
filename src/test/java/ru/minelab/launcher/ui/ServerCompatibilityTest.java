package ru.minelab.launcher.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;
import ru.minelab.launcher.minecraft.MinecraftVersion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static ru.minelab.launcher.ui.ServerCompatibility.Status.*;

class ServerCompatibilityTest {
    @Test
    void matchesRangesAndBranchesByNumber() {
        assertEquals(SUPPORTED, ServerCompatibility.check("1.21.1", "1.21.1-26.3.0"));
        assertEquals(SUPPORTED, ServerCompatibility.check("26.3", "1.21.1-26.3.0"));
        assertEquals(UNSUPPORTED, ServerCompatibility.check("26.3.1", "1.21.1-26.3.0"));
        assertEquals(UNSUPPORTED, ServerCompatibility.check("1.21", "1.21.1-26.3.0"));
        assertEquals(SUPPORTED, ServerCompatibility.check("1.21.11", "1.8, 1.21"));
        assertEquals(UNSUPPORTED, ServerCompatibility.check("1.210.1", "1.8, 1.21"));
        assertEquals(SUPPORTED, ServerCompatibility.check("1.21.11", "1.20-1.21"));
        assertEquals(UNSUPPORTED, ServerCompatibility.check("1.21.11", "1.21.1"));
        assertEquals(UNSUPPORTED, ServerCompatibility.check("1.21.4-rc1", "1.21.4"));
        assertEquals(UNSUPPORTED, ServerCompatibility.check("1.21.11", "1.21.2-1.21.9"));
        assertEquals(UNSUPPORTED, ServerCompatibility.check("1.21.2", "1.21.1, 1.21.3"));
    }

    @Test
    void missingOrMalformedRangesDoNotDecideCompatibility() {
        assertEquals(UNKNOWN, ServerCompatibility.check("1.21.11", ""));
        assertEquals(UNKNOWN, ServerCompatibility.check("1.21.11", "1.22-1.21, 1.21-, 1.123456789012345"));
        assertEquals(UNKNOWN, ServerCompatibility.check("", "1.21.1"));
        assertEquals(SUPPORTED, ServerCompatibility.check("1.21.4", "1.21.8-1.21.1, 1.21.4"));
    }

    @Test
    void existingBuildIsSelectedUsingItsSavedVersion() {
        LauncherConfig config = LauncherConfig.defaults();
        String previousId = config.activeInstanceId();
        config.activeSettings().selectedMinecraftVersion = "26.1";
        String existing = config.createInstance("Выживание");
        config.selectInstance(existing);
        config.activeSettings().selectedMinecraftVersion = "1.21.4";
        config.activeSettings().selectedLoaderType = "FABRIC";
        config.selectInstance(previousId);

        var choices = ServerCompatibility.choices(config, server("1.21"),
                List.of(release("1.21.4"), release("1.21.11")), "26.1");
        assertEquals(List.of("1.21.4", "1.21.11", "26.1"),
                choices.stream().map(ServerCompatibility.Selection::version).toList());
        assertEquals(previousId, config.activeInstanceId());

        choices.getFirst().apply(config);
        assertEquals(existing, config.activeInstanceId());
        assertEquals("FABRIC", config.activeSettings().selectedLoaderType);
        assertEquals("26.1", config.instanceMinecraftVersion(previousId));
    }

    @Test
    void createsIsolatedVanillaBuildWithLatestMatchingManifestRelease(@TempDir Path directory) throws IOException {
        var config = ConfigStore.loadOrCreate(directory);
        String previousId = config.activeInstanceId();
        config.activeSettings().selectedMinecraftVersion = "1.21.2";
        config.activeSettings().selectedLoaderType = "FORGE";
        var choices = ServerCompatibility.choices(config, server("1.21.4-1.21"),
                List.of(release("1.21.9"), release("1.22"), release("1.21.11"),
                        new MinecraftVersion("1.21.12", "snapshot", "", "", "")),
                "1.21.2");
        assertEquals(previousId, config.activeInstanceId());
        assertEquals("1.21.11", choices.getFirst().version());
        assertTrue(choices.getLast().usesCurrentInstance());

        ConfigStore.updateInstances(directory, config, choices.getFirst()::apply);
        var reloaded = ConfigStore.loadOrCreate(directory);
        assertNotEquals(previousId, reloaded.activeInstanceId());
        assertEquals("1.21.11", reloaded.activeSettings().selectedMinecraftVersion);
        assertEquals("VANILLA", reloaded.activeSettings().selectedLoaderType);
        reloaded.selectInstance(previousId);
        assertEquals("1.21.2", reloaded.activeSettings().selectedMinecraftVersion);
        assertEquals("FORGE", reloaded.activeSettings().selectedLoaderType);
    }

    @Test
    void currentVersionRemainsAvailableIfNoManifestReleaseMatches() {
        var config = LauncherConfig.defaults();
        var choices = ServerCompatibility.choices(config, server("1.8"),
                List.of(release("1.21.5"), release("26.1")), "26.1");
        assertEquals(1, choices.size());
        assertEquals("26.1", choices.getFirst().version());
        assertTrue(choices.getFirst().usesCurrentInstance());
        choices.getFirst().apply(config);
        assertEquals(1, config.instanceChoices().size());
    }

    private static Entry server(String supportedVersions) {
        return new Entry("Выживание", "example.com", 25565, 40, supportedVersions, "");
    }

    private static MinecraftVersion release(String id) {
        return new MinecraftVersion(id, "release", "", "", "");
    }
}

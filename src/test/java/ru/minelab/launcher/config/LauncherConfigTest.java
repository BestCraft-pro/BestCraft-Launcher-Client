package ru.minelab.launcher.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LauncherConfigTest {
    @TempDir
    Path tempDirectory;

    @Test
    void updatePolicyIsPersistedPerInstanceAndSkippedVersionsExpire() throws IOException {
        var config = ConfigStore.loadOrCreate(tempDirectory);
        var primary = config.activeInstanceId();
        config.activeMods().checkUpdates = false;
        config.activeMods().ignoredVersions.put("MODRINTH:A", "1.1");
        config.activeMods().ignoredVersions.put("CURSEFORGE:34", "*");
        config.selectInstance(config.createInstance("Adventure"));
        ConfigStore.save(tempDirectory, config);
        var restored = ConfigStore.loadOrCreate(tempDirectory);
        assertTrue(restored.activeMods().checkUpdates);
        assertTrue(restored.activeMods().offer("MODRINTH:A", "1.1"));
        restored.selectInstance(primary);
        assertFalse(restored.activeMods().checkUpdates);
        assertFalse(restored.activeMods().offer("MODRINTH:A", "1.1"));
        assertTrue(restored.activeMods().offer("MODRINTH:A", "1.2"));
        assertFalse(restored.activeMods().offer("CURSEFORGE:34", "5"));
    }

    @Test
    void menuPreferencesSurviveRestartAndLegacySettingsEnableAnimations() throws IOException {
        Files.writeString(tempDirectory.resolve("config.json"), "{\"interactiveMap\":false}");
        LauncherConfig config = ConfigStore.loadOrCreate(tempDirectory);
        assertTrue(config.animations);
        assertFalse(config.nightCamp);
        assertFalse(config.pixelFont);
        config.animations = false;
        config.nightCamp = true;
        config.pixelFont = true;
        ConfigStore.save(tempDirectory, config);

        LauncherConfig reloaded = ConfigStore.loadOrCreate(tempDirectory);
        assertFalse(Files.readString(tempDirectory.resolve("config.json")).contains("interactiveMap"));
        assertFalse(reloaded.animations);
        assertTrue(reloaded.nightCamp);
        assertTrue(reloaded.pixelFont);
    }

    @Test
    void defaultsUseBcLauncherName() {
        assertEquals("BCLauncher", LauncherConfig.defaults().launcherName);
        assertEquals("VANILLA", LauncherConfig.defaults().client.selectedLoaderType);
        assertTrue(LauncherConfig.defaults().mods.modrinthProjects.isEmpty());
    }

    @Test
    void legacyConfigDropsForcedVoiceChatAndKeepsOtherMods() throws IOException {
        Path configFile = tempDirectory.resolve("config.json");
        Files.writeString(configFile, """
                {
                  "client": {"autoJoinServer":true, "rewriteServerList":true, "minMinecraftVersion":"1.21.8"},
                  "mods": {"installSimpleVoiceChat": true,
                           "modrinthProjects": ["simple-voice-chat", "lithium", "Simple-Voice-Chat"]}
                }
                """);
        ConfigStore.loadOrCreate(tempDirectory);
        LauncherConfig config = ConfigStore.loadOrCreate(tempDirectory);
        assertEquals(java.util.List.of("lithium"), config.mods.modrinthProjects);
        String saved = Files.readString(configFile);
        for (String obsolete : java.util.List.of("autoJoinServer", "rewriteServerList", "minMinecraftVersion",
                "installSimpleVoiceChat", "simple-voice-chat")) {
            org.junit.jupiter.api.Assertions.assertFalse(saved.contains(obsolete));
        }
    }

    @Test
    void loadingLegacyDefaultNameMigratesAndPersistsBcLauncherName() throws IOException {
        Path configFile = tempDirectory.resolve("config.json");
        Files.writeString(configFile, """
                {
                  "launcherName": "MagicMC Launcher",
                  "launcherVersion": "1.0.1-optifix",
                  "server": {"name": "MagicMC", "host": "play.magicmc.fun", "port": 25565},
                  "client": {"clientDirectory": "${user.home}/.magicmc-client"}
                }
                """);

        LauncherConfig config = ConfigStore.loadOrCreate(tempDirectory);

        assertEquals("BCLauncher", config.launcherName);
        assertTrue(Files.readString(configFile).contains("\"launcherName\": \"BCLauncher\""));
    }

    @Test
    void passwordLoginSettingsAreOnlyPreservedForExistingProfiles() throws IOException {
        Path configFile = tempDirectory.resolve("config.json");
        ConfigStore.loadOrCreate(tempDirectory);
        assertFalse(Files.readString(configFile).contains("\"auth\""));
        Files.writeString(configFile, """
                {"auth":{"loginUrl":"https://legacy.example.test/login","requestTimeoutSeconds":7}}
                """);
        var existing = ConfigStore.loadOrCreate(tempDirectory);
        assertEquals("https://legacy.example.test/login", existing.auth.loginUrl);
        assertEquals(7, existing.auth.requestTimeoutSeconds);
        assertTrue(Files.readString(configFile).contains("https://legacy.example.test/login"));
    }

    @Test
    void loadingCustomValuesPreservesThem() throws IOException {
        Path configFile = tempDirectory.resolve("config.json");
        Files.writeString(configFile, """
                {
                  "launcherName": "My Custom Launcher",
                  "server": {"name": "My server", "host": "mc.example.test", "port": 25566},
                  "client": {
                    "clientDirectory": "${user.home}/games/my-minecraft",
                    "selectedMinecraftVersion": "1.21.9",
                    "selectedLoaderType": "FORGE",
                    "javaPath": "/legacy/bin/java",
                    "xms": "2G",
                    "xmx": "6G"
                  }
                }
                """);

        LauncherConfig config = ConfigStore.loadOrCreate(tempDirectory);

        assertEquals("My Custom Launcher", config.launcherName);
        assertEquals("mc.example.test:25566", config.server.address());
        assertEquals("${user.home}/games/my-minecraft", config.client.clientDirectory);
        assertTrue(config.isDefaultInstance(config.activeInstanceId()));
        assertEquals(config.clientRoot().resolve("game"), config.gameDirectory());
        assertEquals("1.21.9", config.activeSettings().selectedMinecraftVersion);
        assertEquals("FORGE", config.activeSettings().selectedLoaderType);
        assertEquals("/legacy/bin/java", config.effectiveJavaPath());
        assertEquals("2G", config.activeSettings().xms);
        assertEquals("6G", config.activeSettings().xmx);
    }

    @Test
    void instancesPreserveIndependentSettingsAndStableGameDirectories() throws IOException {
        LauncherConfig config = LauncherConfig.defaults();
        config.client.clientDirectory = tempDirectory.resolve("client").toString();
        String defaultId = config.activeInstanceId();
        config.renameInstance(defaultId, "Первая");
        config.activeSettings().selectedMinecraftVersion = "1.21.4";
        config.activeSettings().selectedLoaderType = "FORGE";
        config.activeMods().modrinthProjects.add("lithium");
        Path defaultGame = config.gameDirectory();
        Path sharedCache = config.cacheDirectory();
        Path world = Files.createDirectories(defaultGame.resolve("saves/first"));

        String addedId = config.createInstance("../ fabric");
        assertEquals(addedId, UUID.fromString(addedId).toString());
        assertEquals(defaultId, config.activeInstanceId());
        config.selectInstance(addedId);
        assertEquals("VANILLA", config.activeSettings().selectedLoaderType);
        assertTrue(config.activeMods().modrinthProjects.isEmpty());
        config.activeSettings().selectedMinecraftVersion = "1.20.1";
        config.activeSettings().selectedLoaderType = "FABRIC";
        config.activeSettings().javaPath = "/alternate/bin/java";
        config.activeSettings().xms = "512M";
        config.activeSettings().xmx = "2G";
        config.activeMods().modrinthProjects.add("sodium");
        Path addedGame = config.clientRoot().resolve("instances").resolve(addedId).resolve("game");
        assertEquals(addedGame, config.gameDirectory());
        assertEquals(sharedCache, config.cacheDirectory());
        Path installedMod = Files.createFile(Files.createDirectories(addedGame.resolve("mods")).resolve("sodium.jar"));

        ConfigStore.updateInstances(tempDirectory, config, current -> current.renameInstance(addedId, "Вторая"));
        LauncherConfig reloaded = ConfigStore.loadOrCreate(tempDirectory);

        assertEquals(addedId, reloaded.activeInstanceId());
        assertEquals(List.of(
                new LauncherConfig.InstanceChoice(defaultId, "Первая"),
                new LauncherConfig.InstanceChoice(addedId, "Вторая")
        ), reloaded.instanceChoices());
        assertEquals(addedGame, reloaded.gameDirectory());
        assertEquals("1.20.1", reloaded.activeSettings().selectedMinecraftVersion);
        assertEquals("FABRIC", reloaded.activeSettings().selectedLoaderType);
        assertEquals("/alternate/bin/java", reloaded.effectiveJavaPath());
        assertEquals("512M", reloaded.activeSettings().xms);
        assertEquals("2G", reloaded.activeSettings().xmx);
        assertEquals(List.of("sodium"), reloaded.activeMods().modrinthProjects);

        ConfigStore.updateInstances(tempDirectory, reloaded, current -> current.removeInstance(addedId));
        LauncherConfig afterRemoval = ConfigStore.loadOrCreate(tempDirectory);

        assertEquals(defaultId, afterRemoval.activeInstanceId());
        assertEquals(List.of(new LauncherConfig.InstanceChoice(defaultId, "Первая")), afterRemoval.instanceChoices());
        assertEquals(defaultGame, afterRemoval.gameDirectory());
        assertEquals("1.21.4", afterRemoval.activeSettings().selectedMinecraftVersion);
        assertEquals("FORGE", afterRemoval.activeSettings().selectedLoaderType);
        assertEquals(List.of("lithium"), afterRemoval.activeMods().modrinthProjects);
        assertTrue(Files.isDirectory(world));
        assertTrue(Files.isRegularFile(installedMod));
        assertThrows(IllegalArgumentException.class, () -> afterRemoval.selectInstance(addedId));
        assertThrows(IllegalArgumentException.class, () -> afterRemoval.removeInstance(defaultId));
    }

    @Test
    void invalidStoredInstanceIdsNeverResolveOutsideManagedDirectories() throws IOException {
        Files.writeString(tempDirectory.resolve("config.json"), """
                {
                  "instances": {
                    "activeId": "../another-directory",
                    "additional": {"../another-directory": {"name": "Invalid"}}
                  }
                }
                """);

        LauncherConfig config = ConfigStore.loadOrCreate(tempDirectory);

        assertTrue(config.isDefaultInstance(config.activeInstanceId()));
        assertEquals(1, config.instanceChoices().size());
        assertThrows(IllegalArgumentException.class, () -> config.gameDirectory("../another-directory"));
    }

    @Test
    void rejectsSavesFromAnOlderWindowAndKeepsItsChangesOffDisk() throws IOException {
        LauncherConfig current = ConfigStore.loadOrCreate(tempDirectory);
        LauncherConfig outdated = ConfigStore.loadOrCreate(tempDirectory);
        ConfigStore.updateInstances(tempDirectory, current, config -> {
            config.selectInstance(config.createInstance("Первая"));
        });
        String addedId = current.activeInstanceId();
        outdated.darkTheme = true;

        IOException conflict = assertThrows(IOException.class, () -> ConfigStore.save(tempDirectory, outdated));
        assertTrue(conflict.getMessage().contains("Перезапустите лаунчер"));
        List<LauncherConfig.InstanceChoice> choicesBeforeEdit = outdated.instanceChoices();
        assertThrows(IOException.class, () -> ConfigStore.updateInstances(tempDirectory, outdated, config -> {
            config.selectInstance(config.createInstance("Устаревшая"));
        }));
        assertEquals(choicesBeforeEdit, outdated.instanceChoices());

        LauncherConfig restarted = ConfigStore.loadOrCreate(tempDirectory);
        assertEquals(addedId, restarted.activeInstanceId());
        assertFalse(restarted.darkTheme);
        restarted.darkTheme = true;
        ConfigStore.save(tempDirectory, restarted);

        LauncherConfig saved = ConfigStore.loadOrCreate(tempDirectory);
        assertEquals(addedId, saved.activeInstanceId());
        assertTrue(saved.darkTheme);
    }

    @Test
    void instanceChangesRollBackWhenConfigCannotBeReplaced() throws IOException {
        LauncherConfig config = LauncherConfig.defaults();
        String addedId = config.createInstance("Original");
        config.selectInstance(addedId);
        List<LauncherConfig.InstanceChoice> choicesBeforeEdit = config.instanceChoices();
        Path unavailableConfig = Files.createDirectory(tempDirectory.resolve("config.json"));
        Path marker = Files.createFile(unavailableConfig.resolve("keep"));

        assertThrows(IOException.class, () -> ConfigStore.updateInstances(tempDirectory, config, changed -> {
            changed.removeInstance(addedId);
            changed.renameInstance(changed.activeInstanceId(), "Changed default");
            changed.selectInstance(changed.createInstance("New"));
        }));

        assertEquals(addedId, config.activeInstanceId());
        assertEquals(choicesBeforeEdit, config.instanceChoices());
        assertTrue(Files.isRegularFile(marker));
        try (var files = Files.list(tempDirectory)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".config-")));
        }
    }
}

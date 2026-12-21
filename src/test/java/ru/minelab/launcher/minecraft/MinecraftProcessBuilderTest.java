package ru.minelab.launcher.minecraft;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.auth.AuthSession;
import ru.minelab.launcher.config.LauncherConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinecraftProcessBuilderTest {
    private static final String MODERN_PROFILE = """
            {
              "arguments": {
                "game": [
                  "--username", "${auth_player_name}",
                  "--server", "unused.example.test",
                  "--port=25564",
                  "--quickPlaySingleplayer", "Unused world",
                  {
                    "rules": [{"action": "allow", "features": {"is_quick_play_multiplayer": true}}],
                    "value": ["--quickPlayMultiplayer", "${quickPlayMultiplayer}"]
                  }
                ]
              }
            }
            """;

    @TempDir
    Path root;

    private final MinecraftProcessBuilder builder = new MinecraftProcessBuilder(LauncherConfig.defaults());
    private final AuthSession session = AuthSession.offline("Player");

    @Test
    void playOpensMenuWithoutConnectionArgumentsOrEnvironment() {
        ProcessBuilder process = builder.build(installation(MODERN_PROFILE), session);

        assertEquals(List.of("--username", "Player"), gameArguments(process));
        assertFalse(process.environment().containsKey("MAGICMC_SERVER"));
    }

    @Test
    void explicitModernServerUsesQuickPlayOnlyOnce() {
        LauncherConfig.Server target = server();

        ProcessBuilder process = builder.build(installation(MODERN_PROFILE), session, target);

        assertEquals(List.of("--username", "Player", "--quickPlayMultiplayer", "java.example.test:25577"),
                gameArguments(process));
        assertEquals("java.example.test:25577", process.environment().get("MAGICMC_SERVER"));
    }

    @Test
    void explicitLegacyServerReplacesInheritedArguments() {
        ProcessBuilder process = builder.build(installation("""
                {"minecraftArguments": "--username ${auth_player_name} --server old.example.test --port 25565"}
                """), session, server());

        assertEquals(List.of("--username", "Player", "--server", "java.example.test", "--port", "25577"),
                gameArguments(process));
    }

    @Test
    void legacyPlaceholdersResolveVirtualAssetsAndOfflineSession() throws Exception {
        Path virtualAssets = Files.createDirectories(root.resolve("assets/virtual/legacy"));

        ProcessBuilder process = builder.build(installation("""
                {"minecraftArguments": "--username ${auth_username} --session ${auth_session} --assetsDir ${game_assets} --userProperties ${user_properties}"}
                """), session);

        assertEquals(List.of("--username", "Player", "--session", "-", "--assetsDir", virtualAssets.toString(),
                "--userProperties", "{}"), gameArguments(process));
    }

    @Test
    void checksSelectedJavaReleaseInsteadOfLauncherRuntime() throws Exception {
        var config = LauncherConfig.defaults();
        Path javaHome = Files.createDirectories(root.resolve("runtime"));
        Path bin = Files.createDirectories(javaHome.resolve("bin"));
        config.client.javaPath = Files.createFile(bin.resolve("java")).toString();
        Files.writeString(javaHome.resolve("release"), "JAVA_VERSION=\"1.8.0_441\"");
        var profile = installation("{\"javaVersion\":{\"majorVersion\":21}}");
        var selected = new MinecraftProcessBuilder(config);
        var error = assertThrows(IllegalStateException.class, () -> selected.build(profile, session));
        assertTrue(error.getMessage().contains("Java 8"));
        Files.writeString(javaHome.resolve("release"), "JAVA_VERSION=\"25.0.1\"");
        assertEquals(config.client.javaPath, selected.build(profile, session).command().getFirst());
    }

    @Test
    void launchesWithSelectedInstanceDirectoryAndMemory() throws Exception {
        LauncherConfig config = LauncherConfig.defaults();
        config.client.clientDirectory = root.toString();
        String instance = config.createInstance("Fabric");
        config.selectInstance(instance);
        config.activeSettings().xms = "2G";
        config.activeSettings().xmx = "6G";
        Path java = Files.createFile(root.resolve("instance-java"));
        config.activeSettings().javaPath = java.toString();
        Path gameDir = config.gameDirectory();
        MinecraftInstallation template = installation("""
                {"arguments":{"game":["--gameDir","${game_directory}"]}}
                """);
        MinecraftInstallation active = new MinecraftInstallation(template.minecraftVersion(), LoaderType.FABRIC,
                template.launchProfile(), gameDir, template.assetsDirectory(), template.librariesDirectory(),
                template.nativesDirectory(), template.clientJar(), template.classpath(), template.mainClass(),
                template.assetIndex());

        ProcessBuilder process = new MinecraftProcessBuilder(config).build(active, session);

        assertEquals(gameDir.toFile(), process.directory());
        assertEquals(List.of(java.toString(), "-Xms2G", "-Xmx6G"), process.command().subList(0, 3));
        assertEquals(List.of("--gameDir", gameDir.toString()), gameArguments(process));
    }

    @Test
    void startsWithResolvedJavaWithoutChangingInstancePreference() throws Exception {
        var config = LauncherConfig.defaults();
        String preferred = config.activeSettings().javaPath;
        Path home = root.resolve("managed-runtime");
        Path bin = Files.createDirectories(home.resolve("bin"));
        Path managed = Files.createFile(bin.resolve("java"));
        Files.writeString(home.resolve("release"), "JAVA_VERSION=\"25.0.1\"");
        var profile = installation("{\"javaVersion\":{\"majorVersion\":25}}");

        ProcessBuilder process = new MinecraftProcessBuilder(config).build(profile, session, null, managed.toString());

        assertEquals(managed.toString(), process.command().getFirst());
        assertEquals(preferred, config.activeSettings().javaPath);
    }

    @Test
    void reportsWhenConfiguredLauncherJavaIsTooOld() {
        int requiredJava = Runtime.version().feature() + 1;
        MinecraftInstallation installation = installation("""
                {"javaVersion": {"majorVersion": %d}}
                """.formatted(requiredJava));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> builder.build(installation, session));

        assertTrue(error.getMessage().contains("Java " + requiredJava));
    }

    private MinecraftInstallation installation(String profile) {
        return new MinecraftInstallation("example", LoaderType.VANILLA,
                JsonParser.parseString(profile).getAsJsonObject(), root.resolve("game"), root.resolve("assets"),
                root.resolve("libraries"), root.resolve("natives"), root.resolve("client.jar"),
                List.of(root.resolve("client.jar")), "minecraft.Main", "legacy");
    }

    private static List<String> gameArguments(ProcessBuilder process) {
        List<String> command = process.command();
        return command.subList(command.indexOf("minecraft.Main") + 1, command.size());
    }

    private static LauncherConfig.Server server() {
        LauncherConfig.Server target = new LauncherConfig.Server();
        target.host = "java.example.test";
        target.port = 25577;
        return target;
    }
}

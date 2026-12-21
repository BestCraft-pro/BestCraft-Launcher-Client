package ru.minelab.launcher.minecraft;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.auth.AuthSession;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinecraftInstallerTest {
    @TempDir
    Path root;

    private LauncherConfig config;
    private MinecraftInstaller installer;

    @BeforeEach
    void setUp() {
        config = LauncherConfig.defaults();
        config.client.clientDirectory = root.toString();
        installer = new MinecraftInstaller(config, new DownloadService());
    }

    @Test
    void installsNativeOnlyLibraryAndCopiesLegacyAssetsFromCache() throws Exception {
        String os = OperatingSystem.current().minecraftName();
        Path nativeJar = Files.createDirectories(root.resolve("libraries/example")).resolve("native.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(nativeJar))) {
            zip.putNextEntry(new ZipEntry("lib-native"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
        Path asset = writeCache("asset.txt", "cached resource");
        String hash = Sha1.hex(asset);
        Files.move(asset, Files.createDirectories(root.resolve("assets/objects/" + hash.substring(0, 2))).resolve(hash));
        writeCache("assets/indexes/legacy.json", """
                {"virtual":true,"map_to_resources":true,"objects":{
                  "sound/existing.ogg":{"hash":"%s"},
                  "sound/second.ogg":{"hash":"%s"}
                }}
                """.formatted(hash, hash));
        writeCache("game/resources/sound/existing.ogg", "my resource");
        writeCache("versions/old/old.jar", "cached client");
        Path logging = writeCache("assets/log_configs/client-1.7.xml", "<Configuration/>");
        MinecraftVersion version = cacheProfile("""
                {
                    "mainClass": "minecraft.Main",
                    "downloads": {"client": {"url": "invalid://client"}},
                    "assetIndex": {"id": "legacy", "url": "invalid://index"},
                    "logging": {"client": {"file": {"id": "client-1.7.xml", "url": "invalid://log", "sha1": "%s"}}},
                    "libraries": [{
                        "name": "example:native:1.0",
                        "url": "invalid://library",
                        "natives": {"%s": "natives-example"},
                        "downloads": {"classifiers": {
                            "natives-example": {"path": "example/native.jar", "url": "invalid://native"}
                        }}
                    }]
                }
                """.formatted(Sha1.hex(logging), os));

        MinecraftInstallation installation = installer.install(version, LoaderType.VANILLA, null);

        assertEquals(List.of(installation.clientJar()), installation.classpath());
        assertTrue(Files.isRegularFile(installation.nativesDirectory().resolve("lib-native")));
        assertEquals("cached resource", Files.readString(root.resolve("assets/virtual/legacy/sound/existing.ogg")));
        assertEquals("my resource", Files.readString(root.resolve("game/resources/sound/existing.ogg")));
        assertEquals("cached resource", Files.readString(root.resolve("game/resources/sound/second.ogg")));
        ProcessBuilder process = new MinecraftProcessBuilder(config).build(installation, AuthSession.offline("Player"));
        assertTrue(process.command().contains("-Dlog4j.configurationFile=" + logging));

        config.selectInstance(config.createInstance("Legacy"));
        MinecraftInstallation alternate = installer.install(version, LoaderType.VANILLA, null);

        assertEquals(installation.clientJar(), alternate.clientJar());
        assertEquals(installation.assetsDirectory(), alternate.assetsDirectory());
        assertEquals(config.gameDirectory(), alternate.gameDirectory());
        assertEquals("cached resource", Files.readString(alternate.gameDirectory().resolve("resources/sound/existing.ogg")));
        assertEquals("my resource", Files.readString(installation.gameDirectory().resolve("resources/sound/existing.ogg")));
    }

    @Test
    void resolvesJavaFromVersionProfileBeforeInstallingClient() throws Exception {
        MinecraftVersion version = cacheProfile("""
                {"javaVersion":{"majorVersion":21}}
                """);

        assertEquals(new JavaRequirement(21, true), installer.javaRequirement(version, LoaderType.FORGE));
        assertEquals(new JavaRequirement(21, false), installer.javaRequirement(version, LoaderType.VANILLA));
        assertFalse(Files.exists(config.gameDirectory()));
    }

    @Test
    void downloadsClientWithNoAssetIndex() throws Exception {
        Path client = writeCache("versions/old/old.jar", "cached client");
        MinecraftVersion version = cacheProfile("""
                {"mainClass":"minecraft.Main", "downloads":{"client":{"url":"invalid://client"}}}
                """);

        MinecraftInstallation installation = installer.install(version, LoaderType.VANILLA, null);

        assertEquals(client, installation.clientJar());
        assertEquals("legacy", installation.assetIndex());
    }

    @Test
    void rejectsLegacyAssetPathOutsideItsDirectory() throws Exception {
        Path asset = writeCache("asset.txt", "cached resource");
        String hash = Sha1.hex(asset);
        Files.move(asset, Files.createDirectories(root.resolve("assets/objects/" + hash.substring(0, 2))).resolve(hash));
        writeCache("assets/indexes/legacy.json", """
                {"map_to_resources":true,"objects":{"../unexpected":{"hash":"%s"}}}
                """.formatted(hash));
        writeCache("versions/old/old.jar", "cached client");
        MinecraftVersion version = cacheProfile("""
                {"downloads":{"client":{"url":"invalid://client"}},
                 "assetIndex":{"id":"legacy","url":"invalid://index"}}
                """);

        assertThrows(IOException.class, () -> installer.install(version, LoaderType.VANILLA, null));
        assertFalse(Files.exists(root.resolve("game/unexpected")));
    }

    @Test
    void reportsMissingClientDownload() throws Exception {
        MinecraftVersion version = cacheProfile("{}");

        IOException failure = assertThrows(IOException.class, () -> installer.install(version, LoaderType.VANILLA, null));

        assertTrue(failure.getMessage().contains("нет файла клиента"));
    }

    private MinecraftVersion cacheProfile(String contents) throws IOException {
        writeCache("versions/old/old.json", contents);
        return new MinecraftVersion("old", "old_beta", "invalid://manifest", "", "");
    }

    private Path writeCache(String relativePath, String contents) throws IOException {
        Path path = root.resolve(relativePath);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, contents);
    }
}

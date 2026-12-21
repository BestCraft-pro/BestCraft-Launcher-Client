package ru.minelab.launcher.minecraft;

import com.google.gson.JsonObject;
import ru.minelab.launcher.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ForgeInstaller {
    private static final Pattern RECOMMENDED_PATTERN = Pattern.compile(
            "Download Recommended<br>\\s*<small>%s - ([^<]+)</small>",
            Pattern.DOTALL
    );
    private static final Pattern LATEST_PATTERN = Pattern.compile(
            "Download Latest<br>\\s*<small>%s - ([^<]+)</small>",
            Pattern.DOTALL
    );

    private final DownloadService downloadService;

    public ForgeInstaller(DownloadService downloadService) {
        this.downloadService = downloadService;
    }

    public ForgeProfile install(String minecraftVersion, Path clientRoot, String javaPath, ProgressListener listener) throws Exception {
        ForgeVersion version = resolveRecommendedOrLatest(minecraftVersion, listener);
        return install(minecraftVersion, version.forgeVersion(), clientRoot, javaPath, listener);
    }

    public ForgeProfile install(String minecraftVersion, String forgeVersion, Path clientRoot, String javaPath, ProgressListener listener)
            throws Exception {
        String profileId = profileId(minecraftVersion, forgeVersion);
        Path profileJson = clientRoot.resolve("versions").resolve(profileId).resolve(profileId + ".json");
        Path clientJar = clientRoot.resolve("libraries")
                .resolve("net/minecraftforge/forge/" + minecraftVersion + "-" + forgeVersion + "/"
                        + "forge-" + minecraftVersion + "-" + forgeVersion + "-client.jar");
        if (Files.exists(profileJson) && Files.exists(clientJar)) {
            if (listener != null) {
                listener.info("Forge уже установлен: " + forgeVersion);
            }
            return new ForgeProfile(profileId, forgeVersion, Json.readObject(profileJson));
        }

        Files.createDirectories(clientRoot);
        ensureLauncherProfiles(clientRoot);

        Path installerJar = clientRoot.resolve("cache")
                .resolve("installers")
                .resolve("forge")
                .resolve(profileId)
                .resolve("forge-" + profileId + "-installer.jar");
        String installerUrl = installerUrl(minecraftVersion, forgeVersion);
        if (listener != null) {
            listener.info("Скачиваю Forge installer " + forgeVersion);
        }
        downloadService.download(installerUrl, installerJar, "", 0, null);
        runInstaller(installerJar, clientRoot, javaPath, listener);

        if (Files.notExists(profileJson)) {
            throw new IOException("Forge installer завершился без профиля " + profileId);
        }
        return new ForgeProfile(profileId, forgeVersion, Json.readObject(profileJson));
    }

    public ForgeVersion resolveRecommendedOrLatest(String minecraftVersion, ProgressListener listener) throws Exception {
        if (listener != null) {
            listener.info("Подбираю Forge для " + minecraftVersion);
        }
        String page = downloadService.getText("https://files.minecraftforge.net/net/minecraftforge/forge/index_"
                + minecraftVersion + ".html");
        String escapedVersion = Pattern.quote(minecraftVersion);

        Matcher recommended = Pattern.compile(String.format(RECOMMENDED_PATTERN.pattern(), escapedVersion), Pattern.DOTALL)
                .matcher(page);
        if (recommended.find()) {
            return new ForgeVersion(recommended.group(1).trim(), true);
        }

        Matcher latest = Pattern.compile(String.format(LATEST_PATTERN.pattern(), escapedVersion), Pattern.DOTALL).matcher(page);
        if (latest.find()) {
            return new ForgeVersion(latest.group(1).trim(), false);
        }

        throw new IOException("Не удалось найти Forge для Minecraft " + minecraftVersion);
    }

    private void ensureLauncherProfiles(Path clientRoot) throws IOException {
        Path launcherProfiles = clientRoot.resolve("launcher_profiles.json");
        if (Files.notExists(launcherProfiles)) {
            Files.writeString(launcherProfiles, "{\"profiles\":{}}", StandardCharsets.UTF_8);
        }
    }

    private void runInstaller(Path installerJar, Path clientRoot, String javaPath, ProgressListener listener)
            throws IOException, InterruptedException {
        if (listener != null) {
            listener.info("Запускаю Forge installer");
        }
        ProcessBuilder processBuilder = new ProcessBuilder(
                javaPath,
                "-Djava.net.useSystemProxies=false",
                "-DproxySet=false",
                "-DsocksProxyHost=",
                "-Dhttp.proxyHost=",
                "-Dhttps.proxyHost=",
                "-jar",
                installerJar.toAbsolutePath().normalize().toString(),
                "--installClient",
                clientRoot.toAbsolutePath().normalize().toString()
        );
        processBuilder.environment().remove("BESTCRAFT_CURSEFORGE_API_KEY");
        processBuilder.directory(clientRoot.toFile());
        processBuilder.redirectErrorStream(true);
        clearProxyEnvironment(processBuilder.environment());
        Process process = processBuilder.start();

        Deque<String> lastLines = new ArrayDeque<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                remember(lastLines, line);
            }
        }

        int exitCode = process.waitFor();
        if (exitCode != 0) {
            StringBuilder message = new StringBuilder("Forge installer завершился с кодом ")
                    .append(exitCode);
            if (!lastLines.isEmpty()) {
                message.append(System.lineSeparator()).append(String.join(System.lineSeparator(), lastLines));
            }
            throw new IOException(message.toString());
        }

        if (listener != null) {
            listener.info("Forge installer завершен");
        }
    }

    private void remember(Deque<String> lines, String line) {
        if (lines.size() >= 24) {
            lines.removeFirst();
        }
        lines.addLast(line);
    }

    private void clearProxyEnvironment(Map<String, String> environment) {
        for (String key : new String[]{
                "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY",
                "http_proxy", "https_proxy", "all_proxy",
                "NO_PROXY", "no_proxy",
                "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"
        }) {
            environment.remove(key);
        }
    }

    public String installerUrl(String minecraftVersion, String forgeVersion) {
        return "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                + minecraftVersion + "-" + forgeVersion + "/forge-"
                + minecraftVersion + "-" + forgeVersion + "-installer.jar";
    }

    public String profileId(String minecraftVersion, String forgeVersion) {
        return minecraftVersion + "-forge-" + forgeVersion;
    }

    public record ForgeVersion(String forgeVersion, boolean recommended) {
    }

    public record ForgeProfile(String profileId, String forgeVersion, JsonObject profile) {
    }
}

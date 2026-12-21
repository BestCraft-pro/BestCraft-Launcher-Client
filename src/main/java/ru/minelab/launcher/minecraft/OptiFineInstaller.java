package ru.minelab.launcher.minecraft;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class OptiFineInstaller {
    private static final String DOWNLOADS_URL = "https://optifine.net/downloads";
    private static final String BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36";
    private static final Map<String, OptiFineVersion> KNOWN_VERSIONS = Map.of(
            "1.21.11", new OptiFineVersion(
                    "OptiFine HD U J9",
                    "OptiFine_1.21.11_HD_U_J9.jar",
                    "https://optifine.net/adloadx?f=OptiFine_1.21.11_HD_U_J9.jar",
                    "61.0.8"
            ),
            "1.21.10", new OptiFineVersion(
                    "OptiFine HD U J7 pre11",
                    "OptiFine_1.21.10_HD_U_J7_pre11.jar",
                    "https://optifine.net/adloadx?f=OptiFine_1.21.10_HD_U_J7_pre11.jar",
                    "60.1.0"
            ),
            "1.21.8", new OptiFineVersion(
                    "OptiFine HD U J6 pre16",
                    "OptiFine_1.21.8_HD_U_J6_pre16.jar",
                    "https://optifine.net/adloadx?f=OptiFine_1.21.8_HD_U_J6_pre16.jar",
                    "58.1.0"
            )
    );
    private static final ProxySelector NO_PROXY = new ProxySelector() {
        @Override
        public java.util.List<Proxy> select(URI uri) {
            return java.util.List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            // No-op.
        }
    };

    private final DownloadService downloadService;

    public OptiFineInstaller(DownloadService downloadService) {
        this.downloadService = downloadService;
    }

    public OptiFineBundle install(String minecraftVersion, Path modsDir, ProgressListener listener) throws Exception {
        if (listener != null) {
            listener.info("Подбираю OptiFine для " + minecraftVersion);
        }
        OptiFineVersion version = resolveVersion(minecraftVersion);
        if (listener != null) {
            listener.info("Найден OptiFine: " + version.displayName() + " (Forge " + version.forgeVersion() + ")");
        }
        Files.createDirectories(modsDir);
        Path target = modsDir.resolve(version.fileName());
        if (Files.exists(target)) {
            if (listener != null) {
                listener.info("OptiFine уже установлен: " + version.displayName());
            }
            return new OptiFineBundle(version, target);
        }

        CookieManager cookies = new CookieManager();
        cookies.setCookiePolicy(CookiePolicy.ACCEPT_ALL);
        HttpClient client = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(NO_PROXY)
                .build();

        if (listener != null) {
            listener.info("Открываю зеркало OptiFine");
        }
        String adloadPage = getText(client, version.adloadUrl());
        Matcher directMatcher = Pattern.compile("href='(downloadx\\?f=[^']+)'").matcher(adloadPage);
        if (!directMatcher.find()) {
            directMatcher = Pattern.compile("href=\"(downloadx\\?f=[^\"]+)\"").matcher(adloadPage);
        }
        if (!directMatcher.find(0)) {
            throw new IOException("Не удалось получить прямую ссылку OptiFine для " + minecraftVersion);
        }

        URI directUri = URI.create(version.adloadUrl()).resolve(directMatcher.group(1));
        if (listener != null) {
            listener.info("Скачиваю OptiFine " + version.fileName());
        }
        downloadWithCookies(client, directUri.toString(), target);
        if (listener != null) {
            listener.info("OptiFine установлен: " + version.displayName());
        }
        return new OptiFineBundle(version, target);
    }

    public OptiFineVersion resolveVersion(String minecraftVersion) throws Exception {
        OptiFineVersion knownVersion = KNOWN_VERSIONS.get(minecraftVersion);
        if (knownVersion != null) {
            return knownVersion;
        }
        String page = downloadService.getText(DOWNLOADS_URL);
        String escapedVersion = Pattern.quote(minecraftVersion);
        Pattern blockPattern = Pattern.compile(
                "<h2>Minecraft " + escapedVersion + "</h2>(.*?)(?:<h2>Minecraft |$)",
                Pattern.DOTALL
        );
        Matcher blockMatcher = blockPattern.matcher(page);
        if (!blockMatcher.find()) {
            throw new IOException("OptiFine не найден для Minecraft " + minecraftVersion);
        }

        Matcher rowMatcher = Pattern.compile(
                "<tr class='downloadLine downloadLineMain'>.*?"
                        + "<td class='colFile'>([^<]+)</td>.*?"
                        + "<td class='colMirror'><a href=\"(https?://optifine\\.net/adloadx\\?f=([^\"]+))\">\\(Mirror\\)</a></td>.*?"
                        + "<td class='colForge'>Forge ([^<]+)</td>",
                Pattern.DOTALL
        ).matcher(blockMatcher.group(1));
        if (!rowMatcher.find()) {
            throw new IOException("Для Minecraft " + minecraftVersion + " не найден основной OptiFine build");
        }

        return new OptiFineVersion(
                rowMatcher.group(1).trim(),
                rowMatcher.group(3).trim(),
                normalizeUrl(rowMatcher.group(2).trim()),
                rowMatcher.group(4).trim()
        );
    }

    private String getText(HttpClient client, String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(normalizeUrl(url)))
                .timeout(Duration.ofSeconds(40))
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .GET()
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        requireSuccess(url, response.statusCode(), response.body());
        return response.body();
    }

    private void downloadWithCookies(HttpClient client, String url, Path target) throws IOException, InterruptedException {
        Path temporary = target.resolveSibling(target.getFileName() + ".download");
        HttpRequest request = HttpRequest.newBuilder(URI.create(normalizeUrl(url)))
                .timeout(Duration.ofMinutes(2))
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "application/java-archive,application/octet-stream,*/*")
                .header("Referer", "https://optifine.net/")
                .GET()
                .build();
        HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(temporary));
        requireSuccess(url, response.statusCode(), "");
        if (Files.size(temporary) < 1024) {
            String body = Files.readString(temporary);
            Files.deleteIfExists(temporary);
            throw new IOException("OptiFine download failed: " + body.strip());
        }
        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void requireSuccess(String url, int statusCode, String body) throws IOException {
        if (statusCode < 200 || statusCode >= 300) {
            throw new IOException("HTTP " + statusCode + " for " + url + " " + body);
        }
    }

    private String normalizeUrl(String url) {
        if (url.startsWith("http://")) {
            return "https://" + url.substring("http://".length());
        }
        return url;
    }

    public record OptiFineVersion(String displayName, String fileName, String adloadUrl, String forgeVersion) {
    }

    public record OptiFineBundle(OptiFineVersion version, Path installedJar) {
    }
}

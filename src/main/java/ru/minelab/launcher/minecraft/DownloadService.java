package ru.minelab.launcher.minecraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Optional;

public final class DownloadService {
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

    private final HttpClient httpClient;

    public DownloadService() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(NO_PROXY)
                .build();
    }

    public JsonElement getJson(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(2))
                .header("User-Agent", "BCLauncher/1.0")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        requireSuccess(url, response.statusCode(), response.body());
        return JsonParser.parseString(response.body());
    }

    public String getText(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(2))
                .header("User-Agent", "BCLauncher/1.0")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        requireSuccess(url, response.statusCode(), response.body());
        return response.body();
    }

    public void download(String url, Path target, String sha1, long expectedSize, ProgressListener listener)
            throws IOException, InterruptedException {
        if (isCached(target, sha1, expectedSize)) {
            return;
        }

        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".download");
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(10))
                .header("User-Agent", "BCLauncher/1.0")
                .GET()
                .build();
        HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        requireSuccess(url, response.statusCode(), "");
        try (InputStream input = response.body()) {
            Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
        }

        if (sha1 != null && !sha1.isBlank() && !Sha1.matches(temporary, sha1)) {
            Files.deleteIfExists(temporary);
            throw new IOException("SHA1 mismatch for " + target.getFileName());
        }
        if (expectedSize > 0 && Files.size(temporary) != expectedSize) {
            Files.deleteIfExists(temporary);
            throw new IOException("Size mismatch for " + target.getFileName());
        }

        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        if (listener != null) {
            listener.info("Загружено: " + target.getFileName());
        }
    }

    public HttpClient httpClient() {
        return httpClient;
    }

    private boolean isCached(Path target, String sha1, long expectedSize) throws IOException {
        if (Files.notExists(target)) {
            return false;
        }
        if (expectedSize > 0 && Files.size(target) != expectedSize) {
            return false;
        }
        return Sha1.matches(target, sha1);
    }

    private static void requireSuccess(String url, int statusCode, String body) throws IOException {
        if (statusCode < 200 || statusCode >= 300) {
            String suffix = Optional.ofNullable(body).orElse("");
            if (suffix.length() > 240) {
                suffix = suffix.substring(0, 240);
            }
            throw new IOException("HTTP " + statusCode + " for " + url + " " + suffix);
        }
    }
}

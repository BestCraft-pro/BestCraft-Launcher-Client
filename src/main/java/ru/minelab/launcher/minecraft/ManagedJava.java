package ru.minelab.launcher.minecraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class ManagedJava {
    private static final String API = "https://api.azul.com/metadata/v1/zulu/packages/";
    private static final long MAX_DOWNLOAD_SIZE = 512L * 1024 * 1024;
    private static final int MAX_METADATA_SIZE = 256 * 1024;
    private static final LinkOption NO_LINKS = LinkOption.NOFOLLOW_LINKS;

    private final Path clientRoot;
    private final Platform platform;
    private final Source source;

    public ManagedJava(Path clientRoot) {
        this(clientRoot, Platform.current(), Https.SOURCE);
    }

    ManagedJava(Path clientRoot, Platform platform, Source source) {
        this.clientRoot = clientRoot.toAbsolutePath().normalize();
        this.platform = platform;
        this.source = source;
    }

    public Optional<Path> installed(int major) throws IOException {
        if (platform == null || platform.musl) {
            return Optional.empty();
        }
        Path cache = platformCache(false);
        return cache == null ? Optional.empty() : findInstalled(cache, major);
    }

    public Distribution lookup(int major) throws IOException, InterruptedException {
        requirePlatform();
        if (major < 1) {
            throw new IOException("Некорректная версия Java");
        }
        try {
            String uri = API + "?java_version=" + major
                    + "&os=" + platform.queryOs() + "&arch=" + platform.arch
                    + "&archive_type=" + platform.archiveType()
                    + "&java_package_type=jre&javafx_bundled=false&crac_supported=false"
                    + "&release_status=ga&availability_types=CA&latest=true&page_size=10";
            for (JsonElement entry : readJson(URI.create(uri)).getAsJsonArray()) {
                String packageId = UUID.fromString(entry.getAsJsonObject().get("package_uuid").getAsString())
                        .toString();
                JsonObject details = readJson(URI.create(API + packageId)).getAsJsonObject();
                if (matchesPlatform(details, major)) {
                    Distribution estimate = new Distribution(major, details.get("name").getAsString(),
                            details.get("size").getAsLong(), URI.create(details.get("download_url").getAsString()),
                            details.get("sha256_hash").getAsString(), false);
                    validateDistribution(estimate);
                    OptionalLong exactSize = source.archiveLength(estimate.url());
                    if (exactSize.isEmpty()) {
                        return estimate;
                    }
                    Distribution distribution = new Distribution(major, estimate.name(), exactSize.getAsLong(),
                            estimate.url(), estimate.sha256(), true);
                    validateDistribution(distribution);
                    return distribution;
                }
            }
        } catch (IllegalStateException | IllegalArgumentException | JsonParseException | NullPointerException
                 | IndexOutOfBoundsException ex) {
            throw new IOException("Azul вернул некорректные данные о Java " + major, ex);
        }
        throw new IOException("Azul не предлагает Java " + major + " для этой системы");
    }

    public Path install(Distribution distribution, ProgressListener listener) throws IOException, InterruptedException {
        requirePlatform();
        validateDistribution(distribution);
        int major = distribution.major();
        Optional<Path> cached = installed(major);
        if (cached.isPresent()) {
            return cached.get();
        }
        Path cache = platformCache(true);
        try (Staging stage = new Staging(Files.createTempDirectory(cache, ".java-"))) {
            Path archive = stage.path.resolve("download");
            if (listener != null) {
                listener.info("Загрузка Java " + major + " из Azul Zulu…");
            }
            download(distribution, archive);
            Path extracted = Files.createDirectory(stage.path.resolve("archive"));
            if (listener != null) {
                listener.info("Установка Java " + major + "…");
            }
            ManagedJavaArchive.extract(archive, extracted, platform.archiveType());
            Path executable = findJava(extracted, major)
                    .orElseThrow(() -> new IOException("В архиве Azul не найдена совместимая Java " + major));
            return publish(cache, major, extracted, executable);
        }
    }

    private Path publish(Path cache, int major, Path extracted, Path executable)
            throws IOException, InterruptedException {
        // The lock file stays in place so competing launchers always lock the same file.
        Path lockFile = cache.resolve(".publish.lock");
        synchronized (ManagedJava.class) {
            try (var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, NO_LINKS);
                 var lock = channel.lock()) {
                verifyNotInterrupted();
                Optional<Path> existing = findInstalled(cache, major);
                if (existing.isPresent()) {
                    return existing.get();
                }
                Path target = cache.resolve(Integer.toString(major));
                if (!Files.notExists(target, NO_LINKS)) {
                    do {
                        target = cache.resolve(major + "-" + UUID.randomUUID());
                    } while (Files.exists(target, NO_LINKS));
                }
                Files.move(extracted, target, StandardCopyOption.ATOMIC_MOVE);
                return target.resolve(extracted.relativize(executable));
            } catch (IOException ex) {
                verifyNotInterrupted();
                throw ex;
            }
        }
    }

    private boolean matchesPlatform(JsonObject details, int major) {
        return details.getAsJsonArray("java_version").get(0).getAsInt() == major
                && platform.os.equals(details.get("os").getAsString())
                && platform.archFamily().equals(details.get("arch").getAsString())
                && details.get("hw_bitness").getAsInt() == 64
                && "jre".equals(details.get("java_package_type").getAsString())
                && "CA".equals(details.get("availability_type").getAsString())
                && "ga".equals(details.get("release_status").getAsString())
                && !details.get("javafx_bundled").getAsBoolean()
                && !details.get("crac_supported").getAsBoolean()
                && platform.archiveType().equals(details.get("archive_type").getAsString())
                && (!platform.isLinux() || "glibc".equals(details.get("lib_c_type").getAsString()));
    }

    private void validateDistribution(Distribution distribution) throws IOException {
        URI url = distribution.url();
        String name = distribution.name();
        if (distribution.major() < 1 || distribution.size() <= 0 || distribution.size() > MAX_DOWNLOAD_SIZE
                || !distribution.sha256().matches("[a-fA-F0-9]{64}")
                || !name.matches("zulu[a-zA-Z0-9._-]+") || !name.endsWith("." + platform.archiveType())
                || !"https".equals(url.getScheme()) || !"cdn.azul.com".equals(url.getHost())
                || (url.getPort() != -1 && url.getPort() != 443)
                || url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null
                || !("/zulu/bin/" + name).equals(url.getRawPath())) {
            throw new IOException("Azul вернул недопустимые метаданные архива Java");
        }
    }

    private JsonElement readJson(URI uri) throws IOException, InterruptedException {
        verifyNotInterrupted();
        try (Response response = source.open(uri)) {
            byte[] data = response.input.readNBytes(MAX_METADATA_SIZE + 1);
            if (data.length > MAX_METADATA_SIZE) {
                throw new IOException("Azul вернул слишком большой ответ о Java");
            }
            verifyNotInterrupted();
            return JsonParser.parseString(new String(data, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            verifyNotInterrupted();
            throw ex;
        }
    }

    private void download(Distribution distribution, Path destination) throws IOException, InterruptedException {
        verifyNotInterrupted();
        MessageDigest sha256 = sha256();
        try (Response response = source.open(distribution.url());
             var output = Files.newOutputStream(destination)) {
            long expected = distribution.sizeExact() ? distribution.size() : response.length.orElse(-1);
            if (expected > MAX_DOWNLOAD_SIZE || expected == 0
                    || (response.length.isPresent() && (response.length.getAsLong() <= 0
                    || response.length.getAsLong() != expected))) {
                throw sizeMismatch();
            }
            long limit = expected < 0 ? MAX_DOWNLOAD_SIZE : expected;
            long actual = 0;
            var input = new DigestInputStream(response.input, sha256);
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) != -1; ) {
                verifyNotInterrupted();
                actual += count;
                if (actual > limit) {
                    throw sizeMismatch();
                }
                output.write(buffer, 0, count);
            }
            if (expected >= 0 && actual != expected) {
                throw sizeMismatch();
            }
        } catch (IOException ex) {
            verifyNotInterrupted();
            throw ex;
        }
        if (!HexFormat.of().formatHex(sha256.digest()).equalsIgnoreCase(distribution.sha256())) {
            throw new IOException("Контрольная сумма SHA-256 архива Java не совпадает с данными Azul");
        }
    }

    private static IOException sizeMismatch() {
        return new IOException("Размер архива Java не совпадает с размером CDN или превышает допустимый");
    }

    private Path platformCache(boolean create) throws IOException {
        if (create) {
            Files.createDirectories(clientRoot);
        }
        Path directory = clientRoot;
        for (String component : new String[]{"runtimes", "zulu", platform.os + "-" + platform.arch}) {
            directory = directory.resolve(component);
            if (create) {
                try {
                    Files.createDirectory(directory);
                } catch (FileAlreadyExistsException ignored) {
                    // Verify it is a directory without following links.
                }
            } else if (Files.notExists(directory, NO_LINKS)) {
                return null;
            }
            if (!Files.isDirectory(directory, NO_LINKS)) {
                throw new IOException("Недоступен каталог управляемых версий Java " + directory);
            }
        }
        return directory;
    }

    private Optional<Path> findInstalled(Path cache, int major) throws IOException {
        Optional<Path> canonical = findJava(cache.resolve(Integer.toString(major)), major);
        if (canonical.isPresent()) {
            return canonical;
        }
        try (var alternatives = Files.newDirectoryStream(cache, major + "-????????-????-????-????-????????????")) {
            for (Path alternative : alternatives) {
                Optional<Path> java = findJava(alternative, major);
                if (java.isPresent()) {
                    return java;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<Path> findJava(Path directory, int major) throws IOException {
        if (!Files.isDirectory(directory, NO_LINKS)) {
            return Optional.empty();
        }
        String binaryName = platform.os.equals("windows") ? "java.exe" : "java";
        Path java = javaIn(directory, binaryName, major);
        if (java != null) {
            return Optional.of(java);
        }
        try (var children = Files.newDirectoryStream(directory, entry -> Files.isDirectory(entry, NO_LINKS))) {
            for (Path child : children) {
                java = javaIn(child, binaryName, major);
                if (java != null) {
                    return Optional.of(java);
                }
            }
        }
        return Optional.empty();
    }

    private Path javaIn(Path directory, String binary, int major) throws IOException {
        for (Path relative : new Path[]{Path.of("bin", binary), Path.of("Contents", "Home", "bin", binary)}) {
            Path candidate = directory.resolve(relative);
            if (Files.isRegularFile(candidate, NO_LINKS)
                    && ("java.exe".equals(binary) || Files.isExecutable(candidate))
                    && candidate.toRealPath().startsWith(directory.toRealPath())
                    && LocalJava.major(candidate, platform.arch, platform.os) == major) {
                return candidate;
            }
        }
        return null;
    }

    private void requirePlatform() throws IOException {
        if (platform == null) {
            throw new IOException("Автоматическая установка Java недоступна на этой системе. Укажите Java вручную.");
        }
        if (platform.musl) {
            throw new IOException("Автоматическая установка Java для Linux с musl недоступна. Укажите Java вручную.");
        }
    }

    private static Response openHttps(URI uri) throws IOException, InterruptedException {
        HttpRequest request = requestTo(uri).build();
        HttpResponse<InputStream> response = Https.CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        InputStream input = response.body();
        if (response.statusCode() != 200) {
            input.close();
            throw new IOException("Сервер Azul вернул HTTP " + response.statusCode());
        }
        Duration bodyTimeout = "api.azul.com".equals(uri.getHost()) ? Duration.ofSeconds(30) : Duration.ofMinutes(10);
        var timeout = Https.TIMEOUTS.schedule(() -> {
            try {
                input.close();
            } catch (IOException ignored) {
                // A read already in progress will observe the closed stream.
            }
        }, bodyTimeout.toSeconds(), TimeUnit.SECONDS);
        InputStream timedInput = new FilterInputStream(input) {
            @Override
            public void close() throws IOException {
                timeout.cancel(false);
                super.close();
            }
        };
        return new Response(timedInput, response.headers().firstValueAsLong("Content-Length"));
    }

    private static HttpRequest.Builder requestTo(URI uri) {
        return HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", "BCLauncher/1.0");
    }

    private static OptionalLong httpsArchiveLength(URI archive) throws IOException, InterruptedException {
        HttpRequest request = requestTo(archive).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
        var response = Https.CLIENT.send(request, HttpResponse.BodyHandlers.discarding());
        return switch (response.statusCode()) {
            case 200 -> response.headers().firstValueAsLong("Content-Length");
            case 405, 501 -> OptionalLong.empty();
            default -> throw new IOException("Сервер Azul вернул HTTP " + response.statusCode());
        };
    }

    private static final class Https {
        private static final HttpClient CLIENT = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        private static final ScheduledThreadPoolExecutor TIMEOUTS = new ScheduledThreadPoolExecutor(
                1, Thread.ofPlatform().daemon().name("azul-timeout").factory());

        private static final Source SOURCE = new Source() {
            @Override
            public Response open(URI uri) throws IOException, InterruptedException {
                return openHttps(uri);
            }

            @Override
            public OptionalLong archiveLength(URI uri) throws IOException, InterruptedException {
                return httpsArchiveLength(uri);
            }
        };

        static {
            TIMEOUTS.setRemoveOnCancelPolicy(true);
        }
    }

    static void verifyNotInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Установка Java прервана");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record Distribution(int major, String name, long size, URI url, String sha256, boolean sizeExact) {
    }

    record Response(InputStream input, OptionalLong length) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            input.close();
        }
    }

    @FunctionalInterface
    interface Source {
        Response open(URI uri) throws IOException, InterruptedException;

        default OptionalLong archiveLength(URI uri) throws IOException, InterruptedException {
            return OptionalLong.empty();
        }
    }

    record Platform(String os, String arch, boolean musl) {
        static Platform current() {
            String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String os;
            if (name.contains("mac") || name.contains("darwin")) {
                os = "macos";
            } else if (name.contains("windows")) {
                os = "windows";
            } else if (name.contains("linux")) {
                os = "linux";
            } else {
                return null;
            }
            boolean musl = os.equals("linux") && usesMusl();
            return switch (System.getProperty("os.arch", "").toLowerCase(Locale.ROOT)) {
                case "aarch64", "arm64" -> new Platform(os, "aarch64", musl);
                case "amd64", "x86_64", "x64" -> new Platform(os, "x64", musl);
                default -> null;
            };
        }

        private static boolean usesMusl() {
            if (Files.isRegularFile(Path.of("/etc/alpine-release"))) {
                return true;
            }
            try (var mappings = Files.lines(Path.of("/proc/self/maps"))) {
                return mappings.anyMatch(line -> line.contains("/ld-musl-") || line.contains("/libc.musl-"));
            } catch (IOException | UncheckedIOException ex) {
                return false;
            }
        }

        boolean isLinux() {
            return os.equals("linux");
        }

        String queryOs() {
            return isLinux() ? "linux-glibc" : os;
        }

        String archFamily() {
            return arch.equals("aarch64") ? "arm" : "x86";
        }

        String archiveType() {
            return isLinux() ? "tar.gz" : "zip";
        }
    }

    private record Staging(Path path) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            Files.walkFileTree(path, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                    if (failure != null) {
                        throw failure;
                    }
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }
}

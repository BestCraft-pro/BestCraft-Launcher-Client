package ru.minelab.launcher.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Json;
import ru.minelab.launcher.util.MavenCoordinate;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class MinecraftInstaller {
    private static final String LIBRARIES_BASE_URL = "https://libraries.minecraft.net/";
    private static final String RESOURCES_BASE_URL = "https://resources.download.minecraft.net/";

    private final LauncherConfig config;
    private final DownloadService downloadService;
    private final FabricInstaller fabricInstaller;
    private final ForgeInstaller forgeInstaller;
    private final OptiFineInstaller optiFineInstaller;
    private final OperatingSystem os;

    public MinecraftInstaller(LauncherConfig config, DownloadService downloadService) {
        this.config = config;
        this.downloadService = downloadService;
        this.fabricInstaller = new FabricInstaller(downloadService);
        this.forgeInstaller = new ForgeInstaller(downloadService);
        this.optiFineInstaller = new OptiFineInstaller(downloadService);
        this.os = OperatingSystem.current();
    }

    public JavaRequirement javaRequirement(MinecraftVersion version, LoaderType loader)
            throws IOException, InterruptedException {
        String versionId = safeFileName(version.id());
        Path directory = config.clientRoot().resolve("versions").resolve(versionId);
        return JavaRequirement.fromProfile(loadProfile(version, directory.resolve(versionId + ".json"), null), loader);
    }

    public MinecraftInstallation install(MinecraftVersion version, LoaderType loaderType, ProgressListener listener)
            throws Exception {
        return install(version, loaderType, config.effectiveJavaPath(), listener);
    }

    public MinecraftInstallation install(MinecraftVersion version, LoaderType loaderType, String javaPath,
                                         ProgressListener listener) throws Exception {
        Path root = config.clientRoot();
        Path versionsDir = root.resolve("versions");
        Path librariesDir = root.resolve("libraries");
        Path assetsDir = root.resolve("assets");
        String versionId = safeFileName(version.id());
        Path nativesDir = root.resolve("natives").resolve(versionId + "-" + loaderType.name().toLowerCase(Locale.ROOT));
        Path gameDir = config.gameDirectory();
        Files.createDirectories(versionsDir);
        Files.createDirectories(librariesDir);
        Files.createDirectories(assetsDir);
        Files.createDirectories(nativesDir);
        Files.createDirectories(gameDir);

        if (listener != null) {
            listener.info("Готовлю Minecraft " + version.id());
        }
        Path versionDir = versionsDir.resolve(versionId);
        Path versionJson = versionDir.resolve(versionId + ".json");
        JsonObject profile = loadProfile(version, versionJson, listener);
        JsonObject downloads = profile.getAsJsonObject("downloads");
        JsonObject clientDownload = downloads == null ? null : downloads.getAsJsonObject("client");
        String clientUrl = clientDownload == null ? "" : Json.string(clientDownload, "url", "");
        if (clientUrl.isBlank()) {
            throw new IOException("В каталоге Mojang для Minecraft " + versionId + " нет файла клиента.");
        }

        Set<Path> classpath = new LinkedHashSet<>();
        installLibraries(profile, librariesDir, nativesDir, classpath, listener);

        JsonObject launchProfile = profile.deepCopy();
        if (loaderType == LoaderType.FABRIC) {
            FabricInstaller.FabricProfile fabricProfile = fabricInstaller.resolve(version.id(), listener);
            installLibraries(fabricProfile.profile(), librariesDir, nativesDir, classpath, listener);
            launchProfile = mergeProfiles(profile, fabricProfile.profile());
        } else if (loaderType == LoaderType.FORGE) {
            ForgeInstaller.ForgeProfile forgeProfile = forgeInstaller.install(
                    version.id(),
                    root,
                    javaPath,
                    listener
            );
            installLibraries(forgeProfile.profile(), librariesDir, nativesDir, classpath, listener);
            launchProfile = mergeProfiles(profile, forgeProfile.profile());
        } else if (loaderType == LoaderType.FORGE_OPTIFINE) {
            OptiFineInstaller.OptiFineBundle optiFine = optiFineInstaller.install(
                    version.id(),
                    gameDir.resolve("mods"),
                    listener
            );
            ForgeInstaller.ForgeProfile forgeProfile = forgeInstaller.install(
                    version.id(),
                    optiFine.version().forgeVersion(),
                    root,
                    javaPath,
                    listener
            );
            installLibraries(forgeProfile.profile(), librariesDir, nativesDir, classpath, listener);
            launchProfile = mergeProfiles(profile, forgeProfile.profile());
        }
        String mainClass = Json.string(launchProfile, "mainClass", "");

        Path clientJar = versionDir.resolve(versionId + ".jar");
        downloadService.download(
                clientUrl,
                clientJar,
                Json.string(clientDownload, "sha1", ""),
                Json.number(clientDownload, "size", 0),
                listener
        );
        classpath.add(clientJar);

        String assetIndex = installAssets(launchProfile, assetsDir, gameDir, listener);
        JsonObject loggingFile = loggingFile(launchProfile);
        if (loggingFile != null) {
            downloadService.download(Json.string(loggingFile, "url", ""), loggingPath(assetsDir, loggingFile),
                    Json.string(loggingFile, "sha1", ""), Json.number(loggingFile, "size", 0), listener);
        }

        return new MinecraftInstallation(
                version.id(),
                loaderType,
                launchProfile,
                gameDir,
                assetsDir,
                librariesDir,
                nativesDir,
                clientJar,
                List.copyOf(classpath),
                mainClass,
                assetIndex
        );
    }

    private JsonObject loadProfile(MinecraftVersion version, Path target, ProgressListener listener)
            throws IOException, InterruptedException {
        downloadService.download(version.url(), target, version.sha1(), 0, listener);
        return Json.readObject(target);
    }

    static JsonObject loggingFile(JsonObject profile) {
        JsonObject logging = profile.getAsJsonObject("logging");
        JsonObject client = logging == null ? null : logging.getAsJsonObject("client");
        return client == null ? null : client.getAsJsonObject("file");
    }

    static Path loggingPath(Path assetsDir, JsonObject loggingFile) throws IOException {
        return assetsDir.resolve("log_configs").resolve(safeFileName(Json.string(loggingFile, "id", "")));
    }

    private JsonObject mergeProfiles(JsonObject baseProfile, JsonObject overlayProfile) {
        JsonObject merged = baseProfile.deepCopy();
        for (String key : overlayProfile.keySet()) {
            switch (key) {
                case "libraries" -> merged.add("libraries", mergeArrays(
                        merged.has("libraries") ? merged.getAsJsonArray("libraries") : new JsonArray(),
                        overlayProfile.getAsJsonArray("libraries")
                ));
                case "arguments" -> merged.add("arguments", mergeArguments(
                        merged.has("arguments") ? merged.getAsJsonObject("arguments") : new JsonObject(),
                        overlayProfile.getAsJsonObject("arguments")
                ));
                case "logging" -> {
                    JsonObject logging = merged.has("logging") ? merged.getAsJsonObject("logging") : new JsonObject();
                    JsonObject overlayLogging = overlayProfile.getAsJsonObject("logging");
                    JsonObject mergedLogging = logging.deepCopy();
                    for (String loggingKey : overlayLogging.keySet()) {
                        mergedLogging.add(loggingKey, overlayLogging.get(loggingKey).deepCopy());
                    }
                    merged.add("logging", mergedLogging);
                }
                case "inheritsFrom" -> {
                    // Launch profile is already merged with the inherited vanilla profile.
                }
                default -> merged.add(key, overlayProfile.get(key).deepCopy());
            }
        }
        return merged;
    }

    private JsonArray mergeArrays(JsonArray baseArray, JsonArray overlayArray) {
        JsonArray merged = new JsonArray();
        for (JsonElement element : baseArray) {
            merged.add(element.deepCopy());
        }
        for (JsonElement element : overlayArray) {
            merged.add(element.deepCopy());
        }
        return merged;
    }

    private JsonObject mergeArguments(JsonObject baseArguments, JsonObject overlayArguments) {
        JsonObject merged = baseArguments.deepCopy();
        for (String key : overlayArguments.keySet()) {
            JsonElement overlayValue = overlayArguments.get(key);
            if (overlayValue.isJsonArray() && merged.has(key) && merged.get(key).isJsonArray()) {
                merged.add(key, mergeArrays(merged.getAsJsonArray(key), overlayValue.getAsJsonArray()));
            } else {
                merged.add(key, overlayValue.deepCopy());
            }
        }
        return merged;
    }

    private void installLibraries(
            JsonObject profile,
            Path librariesDir,
            Path nativesDir,
            Set<Path> classpath,
            ProgressListener listener
    ) throws Exception {
        if (!profile.has("libraries")) {
            return;
        }

        for (JsonElement element : profile.getAsJsonArray("libraries")) {
            JsonObject library = element.getAsJsonObject();
            if (!RuleEvaluator.allows(library, os)) {
                continue;
            }

            LibraryFile artifact = artifact(library);
            if (artifact != null) {
                Path target = librariesDir.resolve(artifact.path());
                downloadService.download(artifact.url(), target, artifact.sha1(), artifact.size(), listener);
                classpath.add(target);
            }

            LibraryFile nativeArtifact = nativeArtifact(library);
            if (nativeArtifact != null) {
                Path target = librariesDir.resolve(nativeArtifact.path());
                downloadService.download(nativeArtifact.url(), target, nativeArtifact.sha1(), nativeArtifact.size(), listener);
                extractNativeJar(target, nativesDir);
            }
        }
    }

    private LibraryFile artifact(JsonObject library) {
        if (library.has("downloads")) {
            JsonObject downloads = library.getAsJsonObject("downloads");
            if (!downloads.has("artifact") || downloads.get("artifact").isJsonNull()) {
                return null;
            }
            return fromDownloadObject(downloads.getAsJsonObject("artifact"));
        }
        return fromMavenLibrary(library, "");
    }

    private LibraryFile nativeArtifact(JsonObject library) {
        if (!library.has("natives")) {
            return null;
        }
        JsonObject natives = library.getAsJsonObject("natives");
        if (!natives.has(os.minecraftName())) {
            return null;
        }
        String classifier = natives.get(os.minecraftName()).getAsString().replace("${arch}", os.archBits());
        if (library.has("downloads")
                && library.getAsJsonObject("downloads").has("classifiers")
                && library.getAsJsonObject("downloads").getAsJsonObject("classifiers").has(classifier)) {
            return fromDownloadObject(library.getAsJsonObject("downloads")
                    .getAsJsonObject("classifiers")
                    .getAsJsonObject(classifier));
        }
        return fromMavenLibrary(library, classifier);
    }

    private LibraryFile fromDownloadObject(JsonObject object) {
        return new LibraryFile(
                object.get("path").getAsString(),
                object.get("url").getAsString(),
                Json.string(object, "sha1", ""),
                Json.number(object, "size", 0)
        );
    }

    private LibraryFile fromMavenLibrary(JsonObject library, String classifier) {
        if (!library.has("name")) {
            return null;
        }
        MavenCoordinate coordinate = MavenCoordinate.parse(library.get("name").getAsString());
        if (classifier != null && !classifier.isBlank()) {
            coordinate = new MavenCoordinate(
                    coordinate.group(),
                    coordinate.artifact(),
                    coordinate.version(),
                    classifier,
                    coordinate.extension()
            );
        }
        String baseUrl = library.has("url") ? library.get("url").getAsString() : LIBRARIES_BASE_URL;
        if (!baseUrl.endsWith("/")) {
            baseUrl += "/";
        }
        String path = coordinate.path();
        return new LibraryFile(path, baseUrl + path, "", 0);
    }

    private String installAssets(JsonObject profile, Path assetsDir, Path gameDir, ProgressListener listener)
            throws Exception {
        JsonObject assetIndex = profile.getAsJsonObject("assetIndex");
        String fallbackId = Json.string(profile, "assets", "legacy");
        if (assetIndex == null) {
            return safeFileName(fallbackId);
        }
        String id = safeFileName(Json.string(assetIndex, "id", fallbackId));
        Path indexFile = assetsDir.resolve("indexes").resolve(id + ".json");
        downloadService.download(
                assetIndex.get("url").getAsString(),
                indexFile,
                Json.string(assetIndex, "sha1", ""),
                Json.number(assetIndex, "size", 0),
                listener
        );

        JsonObject index = Json.readObject(indexFile);
        if (!index.has("objects")) {
            return id;
        }

        JsonObject objects = index.getAsJsonObject("objects");
        AtomicInteger finished = new AtomicInteger();
        Map<String, Long> downloads = new LinkedHashMap<>();
        for (String assetName : objects.keySet()) {
            JsonObject asset = objects.getAsJsonObject(assetName);
            downloads.putIfAbsent(assetHash(asset), Json.number(asset, "size", 0));
        }
        ExecutorService executor = Executors.newFixedThreadPool(config.client.parallelDownloads);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (var entry : downloads.entrySet()) {
                String hash = entry.getKey();
                String prefix = hash.substring(0, 2);
                Path target = assetPath(assetsDir, hash);
                String url = RESOURCES_BASE_URL + prefix + "/" + hash;
                long size = entry.getValue();
                futures.add(executor.submit(() -> {
                    try {
                        downloadService.download(url, target, hash, size, null);
                        int done = finished.incrementAndGet();
                        if (listener != null && (done == downloads.size() || done % 100 == 0)) {
                            listener.info("Ресурсы: " + done + "/" + downloads.size());
                        }
                    } catch (Exception exception) {
                        throw new IOException("Не удалось загрузить ресурс " + hash, exception);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception checked) {
                throw checked;
            }
            throw exception;
        } finally {
            executor.shutdownNow();
        }
        if (index.has("virtual") && index.get("virtual").getAsBoolean()) {
            copyLegacyAssets(objects, assetsDir, assetsDir.resolve("virtual"), id + "/", true);
        }
        if (index.has("map_to_resources") && index.get("map_to_resources").getAsBoolean()) {
            copyLegacyAssets(objects, assetsDir, gameDir, "resources/", false);
        }
        return id;
    }

    private static String assetHash(JsonObject asset) throws IOException {
        String hash = Json.string(asset, "hash", "");
        if (!hash.matches("[a-f0-9]{40}")) {
            throw new IOException("Некорректная контрольная сумма ресурса Minecraft.");
        }
        return hash;
    }

    private static Path assetPath(Path assetsDir, String hash) {
        return assetsDir.resolve("objects").resolve(hash.substring(0, 2)).resolve(hash);
    }

    private static void copyLegacyAssets(JsonObject objects, Path assetsDir, Path root, String prefix, boolean replace)
            throws IOException {
        for (String assetName : objects.keySet()) {
            Path target = legacyAssetPath(root, prefix + assetName);
            String hash = Json.string(objects.getAsJsonObject(assetName), "hash", "");
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && (!replace || Sha1.matches(target, hash))) {
                continue;
            }
            Files.createDirectories(target.getParent());
            if (replace) {
                Files.copy(assetPath(assetsDir, hash), target, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.copy(assetPath(assetsDir, hash), target);
            }
        }
    }

    private static Path legacyAssetPath(Path root, String relativeName) throws IOException {
        Path target = root;
        if (Files.isSymbolicLink(root)) {
            throw new IOException("Папка ресурсов Minecraft не может быть ссылкой: " + root);
        }
        for (String segment : relativeName.split("/", -1)) {
            target = target.resolve(safeFileName(segment));
            if (Files.isSymbolicLink(target)) {
                throw new IOException("Ресурс Minecraft указывает на символическую ссылку: " + target);
            }
        }
        return target;
    }

    private static String safeFileName(String value) throws IOException {
        if (value.isBlank() || ".".equals(value) || "..".equals(value)
                || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0
                || value.chars().anyMatch(Character::isISOControl)) {
            throw new IOException("Некорректное имя файла Minecraft: " + value);
        }
        return value;
    }

    private void extractNativeJar(Path jar, Path nativesDir) throws IOException {
        try (InputStream fileInput = Files.newInputStream(jar);
             ZipInputStream zipInput = new ZipInputStream(fileInput)) {
            ZipEntry entry;
            while ((entry = zipInput.getNextEntry()) != null) {
                if (entry.isDirectory() || entry.getName().startsWith("META-INF/")) {
                    continue;
                }
                Path target = nativesDir.resolve(entry.getName()).normalize();
                if (!target.startsWith(nativesDir)) {
                    throw new IOException("Unsafe native entry: " + entry.getName());
                }
                Files.createDirectories(target.getParent());
                Files.copy(zipInput, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private record LibraryFile(String path, String url, String sha1, long size) {
    }
}

package ru.minelab.launcher.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.ModCatalog.Source;
import ru.minelab.launcher.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class ModInstaller {
    static final String API = "https://api.modrinth.com/v2";
    private static final String VOICE_CHAT = "simple-voice-chat";
    static final int MAX_PROJECTS = 32;
    private static final Set<String> CLIENT_SIDES = Set.of("required", "optional");
    private static final Set<String> CDN_HOSTS = Set.of("cdn.modrinth.com", "cdn-raw.modrinth.com");

    private final LauncherConfig config;
    private final JsonSource jsonSource;
    private final FileSource fileSource;

    public ModInstaller(LauncherConfig config, DownloadService downloadService) {
        this(config, downloadService::getJson, ModInstaller::downloadFile);
    }

    ModInstaller(LauncherConfig config, JsonSource jsonSource, FileSource fileSource) {
        this.config = config;
        this.jsonSource = jsonSource;
        this.fileSource = fileSource;
    }

    public ModPlan resolve(String project, String minecraftVersion, LoaderType loaderType)
            throws IOException, InterruptedException {
        return resolve(project, minecraftVersion, loaderType, true);
    }

    private ModPlan resolve(String project, String minecraftVersion, LoaderType loaderType, boolean manual)
            throws IOException, InterruptedException {
        if (!loaderType.supportsMods()) {
            throw new IllegalArgumentException("Для установки модов выберите Fabric или Forge.");
        }
        String idOrSlug = projectToken(project == null ? "" : project.strip());
        Resolution resolution = new Resolution(minecraftVersion, loaderSlug(loaderType), manual);
        Project root = resolution.project(idOrSlug);
        resolution.add(root, null);
        return new ModPlan(root.name(), List.copyOf(resolution.files.values()), resolution.changelog);
    }

    /** Check known conflicts before asking for confirmation. Installation repeats the checks under lock. */
    public ModPlan preview(ModPlan plan) throws IOException {
        ModStore.preview(config.gameDirectory(), plan.files);
        return plan;
    }

    public synchronized void install(ModPlan plan, ProgressListener listener) throws IOException, InterruptedException {
        ModStore.apply(config.gameDirectory(), plan.files, Map.of(), fileSource, listener);
    }

    void update(Path gameDir, List<ModFile> files, Map<String, ModFile> previous, ProgressListener log)
            throws IOException, InterruptedException {
        ModStore.apply(gameDir, files, previous, fileSource, log);
    }

    public void installRequiredMods(String minecraftVersion, LoaderType loaderType, ProgressListener listener)
            throws IOException, InterruptedException {
        if (!loaderType.supportsMods()) {
            return;
        }
        for (String project : config.activeMods().modrinthProjects) {
            if (VOICE_CHAT.equalsIgnoreCase(project)) {
                continue;
            }
            ModPlan plan = resolve(project, minecraftVersion, loaderType, false);
            if (!plan.files.isEmpty()) {
                // A launch must not silently update a mod that the user chose to keep at an older version.
                var installed = ModStore.read(config.gameDirectory()).get(plan.files.getLast().key());
                if (installed != null && ModStore.matches(config.gameDirectory().resolve("mods").resolve(installed.name()), installed))
                    continue;
                install(plan, listener);
            }
        }
    }

    private static void downloadFile(URI uri, Path path, long size) throws IOException, InterruptedException {
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(30_000);
        connection.setRequestProperty("User-Agent", "BCLauncher/1.0");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("CDN вернул HTTP " + connection.getResponseCode());
            }
            try (InputStream input = connection.getInputStream(); var output = Files.newOutputStream(path)) {
                byte[] buffer = new byte[64 * 1024];
                long remaining = size;
                while (remaining > 0) {
                    if (Thread.interrupted()) {
                        throw new InterruptedException("Загрузка мода прервана.");
                    }
                    int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (read == -1) {
                        throw new IOException("Файл мода короче указанного размера.");
                    }
                    output.write(buffer, 0, read);
                    remaining -= read;
                }
                if (input.read() != -1) {
                    throw new IOException("Файл мода превышает указанный размер.");
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    static String loaderSlug(LoaderType loaderType) {
        return switch (loaderType) {
            case FABRIC -> "fabric";
            case FORGE, FORGE_OPTIFINE -> "forge";
            case VANILLA -> throw new IllegalArgumentException("Vanilla не поддерживает клиентские моды.");
        };
    }

    static String projectToken(String value) {
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Укажите slug или ID проекта Modrinth, например sodium.");
        }
        return value;
    }

    static JsonArray array(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static String filter(String item) {
        return URLEncoder.encode("[\"" + item + "\"]", StandardCharsets.UTF_8);
    }

    static boolean contains(JsonArray entries, String value) {
        for (JsonElement entry : entries) {
            if (entry.isJsonPrimitive() && value.equals(entry.getAsString())) {
                return true;
            }
        }
        return false;
    }

    private static JsonObject primaryFile(JsonObject version, String projectName) throws IOException {
        JsonArray files = array(version, "files");
        if (files.isEmpty()) {
            throw new IOException("Modrinth не вернул файлы мода «" + projectName + "».");
        }
        JsonObject selected = files.get(0).getAsJsonObject();
        for (JsonElement element : files) {
            JsonObject candidate = element.getAsJsonObject();
            String primary = Json.string(candidate, "primary", "false");
            if (Boolean.parseBoolean(primary)) {
                selected = candidate;
                break;
            }
        }

        return selected;
    }

    static void validateName(String filename) throws IOException {
        String lowerName = filename.toLowerCase(Locale.ROOT);
        String basename = lowerName.split("\\.", 2)[0];
        if (!lowerName.endsWith(".jar") || filename.startsWith(".") || filename.length() > 200
                || !filename.equals(filename.strip()) || filename.matches("(?s).*[\\p{Cntrl}/\\\\:<>|\"?*].*")
                || basename.stripTrailing().matches("con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³]")) {
            throw new IOException("Недопустимое имя файла мода.");
        }
    }

    static ModFile checkedFile(Source source, String projectId, String versionId, String version, String title,
                               String published, boolean stable, String filename, String url, String sha1, long size,
                               Map<String, String> required, Set<String> incompatible) throws IOException {
        validateName(filename);
        Set<String> hosts = source == Source.MODRINTH ? CDN_HOSTS : ModCatalog.CURSE_CDN;
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Источник вернул некорректную ссылку для " + filename, exception);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))
                || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.getFragment() != null) {
            throw new IOException("Файл " + filename + " не размещён на разрешённом CDN.");
        }

        if (!sha1.matches("[0-9a-fA-F]{40}") || size <= 0 || size > 1_073_741_824L) {
            throw new IOException("Некорректный SHA-1 или размер для " + filename + ".");
        }
        return new ModFile(source + ":" + projectToken(projectId), title, projectToken(versionId), version, published,
                stable, filename, uri, sha1.toLowerCase(Locale.ROOT), size, Map.copyOf(required), Set.copyOf(incompatible));
    }

    public static final class ModPlan {
        private final String projectName;
        final List<ModFile> files;
        final String changelog;

        ModPlan(String projectName, List<ModFile> files, String changelog) {
            this.projectName = projectName;
            this.files = List.copyOf(files);
            this.changelog = changelog;
        }

        public String projectName() { return projectName; }
        public List<String> descriptions() {
            return files.stream().map(f -> f.title() + " · " + f.version()
                    + (f.source() == Source.MODRINTH ? " · Modrinth" : " · CurseForge")).toList();
        }
        public List<String> filenames() { return files.stream().map(ModFile::name).toList(); }
        public long size() { return files.stream().mapToLong(ModFile::size).sum(); }
        public String version() { return files.getLast().version(); }
        public Source source() { return files.getLast().source(); }
    }

    static ModFile modrinthFile(JsonObject selected, String projectName) throws IOException {
        var file = primaryFile(selected, projectName);
        var hashes = file.getAsJsonObject("hashes");
        Map<String, String> required = new LinkedHashMap<>();
        Set<String> incompatible = new HashSet<>();
        for (var item : array(selected, "dependencies")) {
            var dependency = item.getAsJsonObject();
            String id = Json.string(dependency, "project_id", "");
            if (id.isBlank()) continue;
            String key = Source.MODRINTH + ":" + projectToken(id);
            switch (Json.string(dependency, "dependency_type", "")) {
                case "required" -> required.put(key, Json.string(dependency, "version_id", ""));
                case "incompatible" -> incompatible.add(key);
            }
        }
        String id = Json.string(selected, "id", "");
        return checkedFile(Source.MODRINTH, Json.string(selected, "project_id", ""), id,
                Json.string(selected, "version_number", id), projectName, Json.string(selected, "date_published", ""),
                "release".equals(Json.string(selected, "version_type", "")), Json.string(file, "filename", ""),
                Json.string(file, "url", ""), hashes == null ? "" : Json.string(hashes, "sha1", ""),
                Json.number(file, "size", 0), required, incompatible);
    }

    private final class Resolution {
        private final String minecraftVersion;
        private final String loader;
        private final boolean manual;
        private String changelog = "";
        private final Map<String, String> versions = new LinkedHashMap<>();
        private final Map<String, ModFile> files = new LinkedHashMap<>();

        private Resolution(String minecraftVersion, String loader, boolean manual) {
            this.minecraftVersion = minecraftVersion;
            this.loader = loader;
            this.manual = manual;
        }

        private Project project(String idOrSlug) throws IOException, InterruptedException {
            JsonObject result = jsonSource.get(API + "/project/" + projectToken(idOrSlug)).getAsJsonObject();
            String title = Json.string(result, "title", idOrSlug);
            if (!"mod".equals(Json.string(result, "project_type", ""))
                    || !CLIENT_SIDES.contains(Json.string(result, "client_side", ""))) {
                throw new IOException("«" + title + "» не является клиентским модом Modrinth.");
            }
            return new Project(projectToken(Json.string(result, "id", "")), title, Json.string(result, "slug", ""));
        }

        private void add(Project project, JsonObject pinned) throws IOException, InterruptedException {
            String pinnedId = pinned == null ? "" : Json.string(pinned, "id", "");
            String currentId = versions.get(project.id());
            if (currentId != null) {
                if (pinned != null && !currentId.equals(pinnedId)) {
                    throw new IOException("Для «" + project.name() + "» требуются разные версии. "
                            + "Проверьте зависимости на Modrinth.");
                }
                return;
            }
            if (!manual && VOICE_CHAT.equalsIgnoreCase(project.slug())) {
                if (versions.isEmpty()) {
                    return;
                }
                throw new IOException("«" + project.name() + "» — обязательная зависимость. Установите мод вручную.");
            }
            if (versions.size() >= MAX_PROJECTS) {
                throw new IOException("Слишком много обязательных зависимостей мода.");
            }

            JsonObject selected = pinned == null ? latestVersion(project) : pinned;
            if (!compatible(project, selected)) {
                throw new IOException("Обязательная версия мода «" + project.name()
                        + "» несовместима с Minecraft " + minecraftVersion + " / " + loader + ".");
            }
            if (versions.isEmpty()) changelog = Json.string(selected, "changelog", "");
            versions.put(project.id(), projectToken(Json.string(selected, "id", "")));
            for (JsonElement element : array(selected, "dependencies")) {
                JsonObject dependency = element.getAsJsonObject();
                if ("required".equals(Json.string(dependency, "dependency_type", ""))) {
                    addDependency(dependency, project);
                }
            }

            ModFile file = modrinthFile(selected, project.name());
            String key = file.name().toLowerCase(Locale.ROOT);
            ModFile previous = files.putIfAbsent(key, file);
            if (previous != null && !previous.equals(file)) {
                throw new IOException("Моды содержат разные файлы с одинаковым именем: " + file.name());
            }
        }

        private void addDependency(JsonObject dependency, Project parent) throws IOException, InterruptedException {
            String projectId = Json.string(dependency, "project_id", "");
            String versionId = Json.string(dependency, "version_id", "");
            JsonObject version = null;
            if (!versionId.isBlank()) {
                version = jsonSource.get(API + "/version/" + projectToken(versionId)).getAsJsonObject();
                String ownerId = Json.string(version, "project_id", "");
                if (!versionId.equals(Json.string(version, "id", ""))
                        || (!projectId.isBlank() && !projectId.equals(ownerId))) {
                    throw new IOException("Modrinth вернул другую обязательную версию для «" + parent.name() + "».");
                }
                projectId = ownerId;
                dependency.addProperty("project_id", ownerId);
            }
            if (projectId.isBlank()) {
                throw new IOException("У «" + parent.name() + "» есть обязательная зависимость вне Modrinth.");
            }
            if (version == null && versions.containsKey(projectId)) {
                return;
            }
            add(project(projectId), version);
        }

        private JsonObject latestVersion(Project project) throws IOException, InterruptedException {
            String url = API + "/project/" + project.id() + "/version?loaders=" + filter(loader)
                    + "&game_versions=" + filter(minecraftVersion);
            return jsonSource.get(url).getAsJsonArray().asList().stream()
                    .map(JsonElement::getAsJsonObject)
                    .filter(version -> compatible(project, version))
                    .max(Comparator.<JsonObject, Boolean>comparing(
                                    version -> "release".equals(Json.string(version, "version_type", "")))
                            .thenComparing(version -> Json.string(version, "date_published", "")))
                    .orElseThrow(() -> new IOException("Мод «" + project.name()
                            + "» недоступен для Minecraft " + minecraftVersion + " / " + loader + "."));
        }

        private boolean compatible(Project project, JsonObject version) {
            return project.id().equals(Json.string(version, "project_id", ""))
                    && contains(array(version, "loaders"), loader)
                    && contains(array(version, "game_versions"), minecraftVersion);
        }
    }

    @FunctionalInterface
    interface JsonSource {
        JsonElement get(String url) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface FileSource {
        void get(URI uri, Path path, long size) throws IOException, InterruptedException;
    }

    private record Project(String id, String name, String slug) {
    }

    record ModFile(String key, String title, String versionId, String version, String published, boolean stable,
                   String name, URI uri, String sha1, long size, Map<String, String> required, Set<String> incompatible) {
        Source source() { return Source.valueOf(key.substring(0, key.indexOf(':'))); }
        String projectId() { return key.substring(key.indexOf(':') + 1); }
        ModFile local(String filename) {
            return new ModFile(key, title, versionId, version, published, stable, filename, null, sha1, size, required, incompatible);
        }
    }
}

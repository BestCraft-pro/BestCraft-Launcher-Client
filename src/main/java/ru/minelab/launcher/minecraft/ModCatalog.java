package ru.minelab.launcher.minecraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.minelab.launcher.util.Json;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static ru.minelab.launcher.minecraft.ModInstaller.*;
import static ru.minelab.launcher.util.Json.number;
import static ru.minelab.launcher.util.Json.string;

/** Network operations are synchronous. The UI schedules them off the event thread. */
public final class ModCatalog {
    private static final String CURSE = "https://api.curseforge.com/v1";
    static final Set<String> CURSE_CDN = Set.of("mediafilez.forgecdn.net", "edge.forgecdn.net",
            "media.forgecdn.net", "mediafiles.forgecdn.net");
    private static final int LIMIT = 12;
    private static final Map<String, String> CURSE_CATEGORIES = Map.of("optimization", "performance",
            "technology", "technology", "magic", "magic", "adventure", "adventure-rpg",
            "worldgen", "world-gen", "utility", "utility-qol");
    private final ModInstaller installer;
    private final String apiKey;
    private final JsonSource http;
    private final Map<String, Page> cache = new LinkedHashMap<>();
    private volatile Map<String, Long> categories;

    public enum Source { ALL, MODRINTH, CURSEFORGE }

    public record Project(Source source, String id, String title, String author, String description, String icon,
                          String url, List<String> gallery) {
        public String key() { return source + ":" + id; }
    }

    public record Page(List<Project> projects, List<String> warnings, boolean more) {}

    public ModCatalog(ModInstaller installer) {
        this(installer, System.getenv("BESTCRAFT_CURSEFORGE_API_KEY"), null);
    }

    ModCatalog(ModInstaller installer, String apiKey, JsonSource source) {
        this.installer = installer;
        this.apiKey = apiKey;
        this.http = source != null ? source : url -> JsonParser.parseString(new String(fetch(url,
                url.startsWith(CURSE + "/") ? apiKey : null, null, 8_388_608), StandardCharsets.UTF_8));
    }

    public Page search(Source source, String query, String category, String minecraft, LoaderType loader, int pageIndex)
            throws IOException, InterruptedException {
        if (pageIndex < 0 || pageIndex > 800 || query.length() > 200) throw new IOException("Слишком длинный запрос.");
        List<Project> results = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        boolean more = false;
        for (var platform : List.of(Source.MODRINTH, Source.CURSEFORGE)) {
            if (source != Source.ALL && platform != source) continue;
            String name = platform == Source.MODRINTH ? "Modrinth" : "CurseForge";
            if (platform == Source.CURSEFORGE && !hasCurseKey()) {
                warnings.add("CurseForge требует ключ API. Задайте BESTCRAFT_CURSEFORGE_API_KEY или откройте сайт.");
                continue;
            }
            String key = Json.GSON.toJson(List.of(platform, query, category, minecraft, loader, pageIndex));
            Page page;
            try {
                page = platform == Source.MODRINTH
                        ? modrinth(query, category, minecraft, loader, pageIndex)
                        : curse(query, category, minecraft, loader, pageIndex);
                synchronized (cache) {
                    if (cache.size() >= 32) cache.remove(cache.keySet().iterator().next());
                    cache.put(key, page);
                }
            } catch (IOException | RuntimeException e) {
                synchronized (cache) { page = cache.get(key); }
                warnings.add(name + (page == null ? " недоступен. Повторите запрос позже." : " недоступен. Данные из кэша."));
                if (page == null) continue;
            }
            results.addAll(page.projects);
            more |= page.more;
        }
        return new Page(List.copyOf(results), List.copyOf(warnings), more);
    }

    private Page modrinth(String query, String category, String minecraft, LoaderType loader, int page)
            throws IOException, InterruptedException {
        List<List<String>> facets = new ArrayList<>();
        facets.add(List.of("project_type:mod"));
        facets.add(List.of("client_side:required", "client_side:optional"));
        if (!minecraft.isBlank()) facets.add(List.of("versions:" + minecraft));
        if (loader.supportsMods()) facets.add(List.of("categories:" + loaderSlug(loader)));
        if (!category.isBlank()) facets.add(List.of("categories:" + category));
        var json = http.get(API + "/search?index=" + (query.isBlank() ? "downloads" : "relevance")
                + "&limit=" + LIMIT + "&offset=" + (page * LIMIT) + "&query=" + encode(query)
                + "&facets=" + encode(Json.GSON.toJson(facets))).getAsJsonObject();
        List<Project> projects = new ArrayList<>();
        for (var row : array(json, "hits")) {
            var hit = row.getAsJsonObject();
            String id = projectToken(string(hit, "project_id", ""));
            String slug = projectToken(string(hit, "slug", id));
            List<String> gallery = array(hit, "gallery").asList().stream()
                    .filter(JsonElement::isJsonPrimitive).limit(10).map(JsonElement::getAsString).toList();
            projects.add(new Project(Source.MODRINTH, id, string(hit, "title", slug), string(hit, "author", ""),
                    string(hit, "description", ""), string(hit, "icon_url", ""), "https://modrinth.com/mod/" + slug, gallery));
        }
        return new Page(List.copyOf(projects), List.of(), (page + 1L) * LIMIT < number(json, "total_hits", 0));
    }

    private Page curse(String query, String category, String minecraft, LoaderType loader, int page)
            throws IOException, InterruptedException {
        if (page * LIMIT >= 10_000) return new Page(List.of(), List.of(), false);
        String url = CURSE + "/mods/search?gameId=432&classId=6&pageSize=" + LIMIT + "&index=" + page * LIMIT
                + "&sortField=" + (query.isBlank() ? 6 : 1) + "&sortOrder=desc&searchFilter=" + encode(query);
        if (!minecraft.isBlank()) url += "&gameVersion=" + encode(minecraft);
        if (loader.supportsMods()) url += "&modLoaderType=" + curseLoader(loader);
        if (!category.isBlank()) {
            if (categories == null) {
                var ids = new LinkedHashMap<String, Long>();
                var response = http.get(CURSE + "/categories?gameId=432&classId=6").getAsJsonObject();
                for (var element : array(response, "data")) {
                    var item = element.getAsJsonObject();
                    ids.put(string(item, "slug", ""), number(item, "id", 0));
                }
                categories = Map.copyOf(ids);
            }
            Long id = categories.get(CURSE_CATEGORIES.getOrDefault(category, category));
            if (id == null) return new Page(List.of(), List.of(), false);
            url += "&categoryId=" + id;
        }
        var json = http.get(url).getAsJsonObject();
        List<Project> projects = new ArrayList<>();
        for (var element : array(json, "data")) projects.add(curseProject(element.getAsJsonObject()));
        var pagination = json.getAsJsonObject("pagination");
        return new Page(List.copyOf(projects), List.of(), pagination != null
                && (page + 1L) * LIMIT < number(pagination, "totalCount", 0));
    }

    private Project curseProject(JsonObject json) throws IOException {
        String id = numeric(string(json, "id", ""));
        String slug = projectToken(string(json, "slug", id));
        String logo = json.has("logo") && json.get("logo").isJsonObject()
                ? string(json.getAsJsonObject("logo"), "thumbnailUrl", "") : "";
        List<String> photos = array(json, "screenshots").asList().stream().limit(10)
                .map(item -> string(item.getAsJsonObject(), "url", "")).toList();
        var authors = array(json, "authors");
        String author = authors.isEmpty() ? "" : string(authors.get(0).getAsJsonObject(), "name", "");
        return new Project(Source.CURSEFORGE, id, string(json, "name", slug), author, string(json, "summary", ""),
                logo, "https://www.curseforge.com/minecraft/mc-mods/" + slug, photos);
    }

    public Project details(Project project) throws IOException, InterruptedException {
        if (project.source == Source.CURSEFORGE) return curseProject(curseInfo(project.id));
        JsonObject info = http.get(API + "/project/" + projectToken(project.id)).getAsJsonObject();
        List<String> photos = array(info, "gallery").asList().stream().limit(10)
                .map(item -> string(item.getAsJsonObject(), "url", "")).toList();
        return new Project(project.source, project.id, project.title, project.author, project.description, project.icon,
                project.url, photos.isEmpty() ? project.gallery : photos);
    }

    public ModPlan resolve(Project project, String minecraft, LoaderType loader) throws IOException, InterruptedException {
        return resolve(project.source, project.id, minecraft, loader);
    }

    ModPlan resolve(Source source, String id, String minecraft, LoaderType loader) throws IOException, InterruptedException {
        if (source == Source.MODRINTH) return installer.resolve(id, minecraft, loader);
        if (source != Source.CURSEFORGE || !loader.supportsMods()) throw new IOException("Выберите Fabric или Forge.");
        Map<String, ModFile> files = new LinkedHashMap<>();
        resolveCurse(id, minecraft, loader, files, new HashSet<>());
        return new ModPlan(files.get(id).title(), List.copyOf(files.values()), "");
    }

    private JsonObject curseInfo(String id) throws IOException, InterruptedException {
        if (!hasCurseKey()) throw new IOException("Для CurseForge требуется ключ API.");
        var json = http.get(CURSE + "/mods/" + numeric(id)).getAsJsonObject().getAsJsonObject("data");
        if (!id.equals(string(json, "id", "")) || number(json, "gameId", 0) != 432 || number(json, "classId", 0) != 6)
            throw new IOException("Проект CurseForge не является модом Minecraft.");
        return json;
    }

    private void resolveCurse(String id, String minecraft, LoaderType loader, Map<String, ModFile> files, Set<String> seen)
            throws IOException, InterruptedException {
        if (!seen.add(id)) return;
        if (seen.size() > MAX_PROJECTS) throw new IOException("Слишком много обязательных зависимостей мода.");
        var project = curseInfo(id);
        var title = string(project, "name", id);
        if ("false".equals(string(project, "allowModDistribution", ""))) throw restricted(title);
        var json = http.get(CURSE + "/mods/" + id + "/files?gameVersion=" + encode(minecraft)
                + "&modLoaderType=" + curseLoader(loader) + "&pageSize=50").getAsJsonObject();
        var selected = array(json, "data").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(f -> id.equals(string(f, "modId", "")) && "true".equals(string(f, "isAvailable", "")))
                .filter(f -> contains(array(f, "gameVersions"), minecraft)
                        && contains(array(f, "gameVersions"), loader == LoaderType.FABRIC ? "Fabric" : "Forge"))
                .max(Comparator.<JsonObject, Boolean>comparing(f -> number(f, "releaseType", 0) == 1)
                        .thenComparing(f -> string(f, "fileDate", "")))
                .orElseThrow(() -> new IOException("Нет совместимой версии «" + title + "» на CurseForge."));
        ModFile file = curseFile(id, title, selected);
        for (String required : file.required().keySet()) {
            resolveCurse(required.substring(required.indexOf(':') + 1), minecraft, loader, files, seen);
        }
        files.put(id, file);
    }

    private ModFile curseFile(String id, String title, JsonObject selected) throws IOException {
        String url = string(selected, "downloadUrl", "");
        if (url.isBlank()) throw restricted(title);
        String sha1 = array(selected, "hashes").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(h -> number(h, "algo", 0) == 1).map(h -> string(h, "value", "")).findFirst().orElse("");
        var required = new LinkedHashMap<String, String>();
        var conflicts = new HashSet<String>();
        for (var relation : array(selected, "dependencies")) {
            var dep = relation.getAsJsonObject();
            int type = (int) number(dep, "relationType", 0);
            if (type != 3 && type != 5) continue;
            String other = numeric(string(dep, "modId", ""));
            String key = Source.CURSEFORGE + ":" + other;
            if (type == 5) conflicts.add(key);
            else {
                required.put(key, "");
            }
        }
        String name = string(selected, "fileName", "");
        return checkedFile(Source.CURSEFORGE, id, numeric(string(selected, "id", "")),
                string(selected, "displayName", name), title, string(selected, "fileDate", ""),
                number(selected, "releaseType", 0) == 1, name, url, sha1, number(selected, "fileLength", 0),
                required, conflicts);
    }

    boolean clientOnly(String id) throws IOException, InterruptedException {
        var info = http.get(API + "/project/" + projectToken(id)).getAsJsonObject();
        return "unsupported".equals(string(info, "server_side", ""));
    }

    /** Invitations contain IDs only. Always re-resolve the exact release from its official provider. */
    ModFile exact(WorldPack.Required mod, String minecraft, LoaderType loader) throws IOException, InterruptedException {
        String id = mod.projectId();
        String version = mod.versionId();
        var missing = new IOException("Версия " + version + " мода " + id + " недоступна для этой сборки.");
        ModFile file;
        if (mod.source() == Source.MODRINTH) {
            var project = http.get(API + "/project/" + projectToken(id)).getAsJsonObject();
            if (!id.equals(string(project, "id", "")) || !"mod".equals(string(project, "project_type", ""))
                    || "unsupported".equals(string(project, "client_side", ""))) throw missing;
            var release = http.get(API + "/version/" + projectToken(version)).getAsJsonObject();
            if (!contains(array(release, "game_versions"), minecraft)
                    || !contains(array(release, "loaders"), loaderSlug(loader))) throw missing;
            file = modrinthFile(release, string(project, "title", id));
        } else if (mod.source() == Source.CURSEFORGE) {
            var project = curseInfo(id);
            String title = string(project, "name", id);
            if ("false".equals(string(project, "allowModDistribution", ""))) throw restricted(title);
            var f = http.get(CURSE + "/mods/" + numeric(id) + "/files/" + numeric(version))
                    .getAsJsonObject().getAsJsonObject("data");
            if (!id.equals(string(f, "modId", "")) || !"true".equals(string(f, "isAvailable", ""))
                    || !contains(array(f, "gameVersions"), minecraft)
                    || !contains(array(f, "gameVersions"), loader == LoaderType.FABRIC ? "Fabric" : "Forge"))
                throw missing;
            file = curseFile(id, title, f);
        } else throw missing;
        if (!id.equals(file.projectId()) || !version.equals(file.versionId()) || !mod.sha1().equals(file.sha1()))
            throw missing;
        return file;
    }

    public boolean hasCurseKey() { return apiKey != null && !apiKey.isBlank(); }

    private static int curseLoader(LoaderType loader) { return loader == LoaderType.FABRIC ? 4 : 1; }

    private static IOException restricted(String title) {
        return new IOException("Сторонняя загрузка «" + title + "» недоступна. Откройте страницу проекта на CurseForge.");
    }

    private static String numeric(String id) throws IOException {
        if (!id.matches("[1-9][0-9]{0,10}")) throw new IOException("Некорректный ID CurseForge.");
        return id;
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    public BufferedImage image(String url) throws IOException, InterruptedException {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) throw new IOException("Недопустимый адрес изображения.");
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!host.equals("cdn.modrinth.com") && !host.equals("cdn-raw.modrinth.com")
                && !CURSE_CDN.contains(host)) throw new IOException("Неизвестный CDN изображений.");
        byte[] bytes = fetch(url, null, null, 5_242_880);
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IOException("Неподдерживаемый формат изображения.");
            var reader = readers.next();
            try {
                reader.setInput(in);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || (long) w * h > 9_000_000)
                    throw new IOException("Слишком крупное изображение.");
                return reader.read(0);
            } finally { reader.dispose(); }
        }
    }

    static byte[] fetch(String url, String key, byte[] body, int maxSize) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        connection.setRequestProperty("User-Agent", "BestCraft-pro/BestCraft-Launcher/1.0");
        if (key != null) connection.setRequestProperty("x-api-key", key);
        try {
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                try (var out = connection.getOutputStream()) { out.write(body); }
            }
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("HTTP " + status + " при обращении к " + connection.getURL().getHost());
            try (var input = connection.getInputStream()) {
                byte[] data = input.readNBytes(maxSize + 1);
                if (data.length > maxSize) throw new IOException("Ответ слишком большой.");
                return data;
            }
        } finally { connection.disconnect(); }
    }
}

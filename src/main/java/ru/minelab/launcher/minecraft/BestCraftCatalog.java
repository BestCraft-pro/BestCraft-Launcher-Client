package ru.minelab.launcher.minecraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.minelab.launcher.auth.BestCraftClient.Favorite;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Json;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class BestCraftCatalog {
    private static final String RANKING = "https://bestcraft.pro/api/rankings/servers"
            + "?page=0&size=12&edition=JAVA&status=ONLINE";
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();

    public record Entry(String name, String host, int port, int players, String versions, String icon,
                        long serverId, int capacity, int latencyMs, List<String> modes, int position) {
        public Entry(String name, String host, int port, int players, String versions, String icon,
                     long serverId, int capacity, int latencyMs, List<String> modes) {
            this(name, host, port, players, versions, icon, serverId, capacity, latencyMs, modes, 0);
        }

        public Entry(String name, String host, int port, int players, String versions, String icon) {
            this(name, host, port, players, versions, icon, 0, -1, -1, List.of());
        }

        public LauncherConfig.Bookmark bookmark() {
            return new LauncherConfig.Bookmark(name, host, port, versions, serverId);
        }

        public static Entry favorite(Favorite item) {
            var java = item.publicJava();
            String host = java == null || java.host() == null ? "" : java.host().strip();
            if (host.startsWith("[") && host.endsWith("]") && host.contains(":"))
                host = host.substring(1, host.length() - 1);
            boolean usable = validHost(host) && java != null && java.port() >= 1 && java.port() <= 65535;
            String versions = java == null || java.supportedVersions() == null
                    ? "" : String.join(", ", java.supportedVersions());
            return new Entry(item.name().replaceAll("\\p{Cntrl}", " ").strip(), usable ? host : "",
                    usable ? java.port() : 0, item.onlinePlayers() == null ? -1 : item.onlinePlayers(), versions,
                    item.faviconUrl() == null ? "" : item.faviconUrl(), item.serverId(),
                    java == null || java.maxPlayers() == null ? -1 : java.maxPlayers(),
                    java == null || java.latencyMs() == null ? -1 : java.latencyMs().intValue(),
                    item.modes() == null ? List.of() : List.copyOf(item.modes()));
        }

        public static Entry saved(LauncherConfig.Bookmark bookmark) {
            return new Entry(bookmark.name(), bookmark.host(), bookmark.port(), -1, bookmark.versions(), "",
                    bookmark.serverId(), -1, -1, List.of());
        }

        public String address() {
            return host.isBlank() ? "" : LauncherConfig.Server.formatAddress(host, port);
        }

        public LauncherConfig.Server target() {
            if (host.isBlank()) throw new IllegalStateException("Нет публичного адреса Java");
            LauncherConfig.Server server = new LauncherConfig.Server();
            server.host = host;
            server.port = port;
            server.name = name;
            server.acceptServerResourcePack = false;
            return server;
        }
    }

    public enum Ranking {
        DEFAULT("/"), VOTES("/rankings/votes"), ONLINE("/rankings/online");

        private final String path;
        Ranking(String path) { this.path = path; }
        public String url() { return "https://bestcraft.pro" + path; }
    }

    public List<Entry> search(String query) throws IOException, InterruptedException {
        return search(query, Ranking.DEFAULT);
    }

    static String rankingUrl(String query, Ranking ranking) {
        String sort = ranking == Ranking.DEFAULT ? "" : "&sort=" + ranking.name();
        return RANKING + sort + (query.isBlank() ? "" : "&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8));
    }

    public List<Entry> search(String query, Ranking ranking) throws IOException, InterruptedException {
        return parse(get(rankingUrl(query, ranking)));
    }

    public List<Entry> featured(List<MapPlaces.Reservation> placements, List<Entry> ranking) throws InterruptedException {
        if (placements.isEmpty()) return List.of();
        var tasks = placements.stream().<Callable<List<Entry>>>map(place -> () -> {
            var known = ranking.stream().filter(e -> e.serverId() == place.serverId()).findFirst();
            if (known.isPresent()) return List.of(known.get());
            var detail = get("https://bestcraft.pro/api/servers/" + place.serverId());
            return parseFeatured(detail, place.serverId());
        }).toList();
        List<Entry> entries = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(Math.min(4, tasks.size()))) {
            for (var result : pool.invokeAll(tasks, 4, TimeUnit.SECONDS)) {
                if (result.isCancelled()) continue;
                try {
                    entries.addAll(result.get());
                } catch (ExecutionException unavailable) {
                    // A hidden or unavailable project must not block other placements.
                }
            }
        }
        return List.copyOf(entries);
    }

    private JsonObject get(String url) throws IOException, InterruptedException {
        var response = client.send(request(url), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IOException("BestCraft HTTP " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    static List<Entry> parse(JsonObject page) {
        return parseRows(page.getAsJsonArray("content"), false);
    }

    static List<Entry> parseFeatured(JsonObject detail, long id) {
        if (id <= 0 || Json.number(detail, "id", 0) != id) return List.of();
        return parseRows(List.of(detail), true).stream().filter(e -> e.serverId() == id).toList();
    }

    private static List<Entry> parseRows(Iterable<? extends JsonElement> rows, boolean featured) {
        List<Entry> results = new ArrayList<>();
        for (JsonElement element : rows) {
            JsonObject row = element.getAsJsonObject();
            if (!row.has("endpoints") || !row.get("endpoints").isJsonArray()) {
                continue;
            }
            for (JsonElement value : row.getAsJsonArray("endpoints")) {
                JsonObject endpoint = value.getAsJsonObject();
                if (endpoint.has("addressHidden") && !endpoint.get("addressHidden").isJsonNull()
                        && endpoint.get("addressHidden").getAsBoolean()) continue;
                boolean online = "ONLINE".equals(Json.string(endpoint, "status", ""));
                if (!"JAVA".equals(Json.string(endpoint, "platform", "")) || (!online && !featured)) {
                    continue;
                }
                String host = Json.string(endpoint, "host", "").trim();
                long port = Json.number(endpoint, "port", 25565);
                if (host.startsWith("[") && host.endsWith("]") && host.contains(":")) {
                    host = host.substring(1, host.length() - 1);
                }
                if (!validHost(host) || port < 1 || port > 65535) {
                    continue;
                }
                String name = Json.string(row, "name", host).replaceAll("\\p{Cntrl}", " ").trim();
                String versions = "";
                if (endpoint.has("supportedVersions") && endpoint.get("supportedVersions").isJsonArray()) {
                    List<String> ids = new ArrayList<>();
                    for (var id : endpoint.getAsJsonArray("supportedVersions")) {
                        if (id.isJsonPrimitive()) ids.add(id.getAsString());
                    }
                    versions = String.join(", ", ids);
                }
                int players = online ? (int) Json.number(endpoint, "onlinePlayers", -1) : -1;
                results.add(new Entry(name.isEmpty() ? host : name, host, (int) port, players,
                        versions, Json.string(endpoint, "favicon", ""), Json.number(row, "serverId", Json.number(row, "id", 0)),
                        (int) Json.number(endpoint, "maxPlayers", -1), online ? (int) Json.number(endpoint, "latencyMs", -1) : -1,
                        modes(row), (int) Json.number(row, "position", 0)));
                break;
            }
        }
        return List.copyOf(results);
    }

    private static List<String> modes(JsonObject row) {
        List<String> modes = new ArrayList<>();
        if (row.has("tags") && row.get("tags").isJsonArray()) {
            for (var element : row.getAsJsonArray("tags")) {
                if (!element.isJsonObject()) continue;
                JsonObject tag = element.getAsJsonObject();
                String group = Json.string(tag, "groupName", "");
                String name = Json.string(tag, "name", "").strip();
                if (("Режимы игры".equals(group) || "Мини-игры".equals(group)) && !name.isEmpty()
                        && "APPROVED".equals(Json.string(tag, "status", ""))
                        && !modes.contains(name)) modes.add(name);
            }
        }
        return List.copyOf(modes);
    }

    private static boolean validHost(String host) {
        if (host.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")) return true;
        if (!host.contains(":") || !host.matches("[a-fA-F0-9:.]{2,45}")) return false;
        try {
            return URI.create("https://[" + host + "]").getHost() != null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public BufferedImage icon(Entry entry) throws IOException, InterruptedException {
        // Only load the small public icons stored by BestCraft, never arbitrary server URLs.
        String url = entry.icon();
        if (!url.matches("https://storage\\.yandexcloud\\.net/best-craft/media/server_icon/[a-zA-Z0-9_-]+\\.(webp|png)")) {
            return null;
        }
        var response = client.send(request(url), HttpResponse.BodyHandlers.ofInputStream());
        try (var body = response.body()) {
            if (response.statusCode() != 200) return null;
            byte[] data = body.readNBytes(262145);
            if (data.length > 262144) return null;
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) return null;
                var reader = readers.next();
                try {
                    reader.setInput(input);
                    if (reader.getWidth(0) > 512 || reader.getHeight(0) > 512) return null;
                    return reader.read(0);
                } finally {
                    reader.dispose();
                }
            }
        }
    }

    private HttpRequest request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("User-Agent", "BCLauncher/1.0").GET().build();
    }
}

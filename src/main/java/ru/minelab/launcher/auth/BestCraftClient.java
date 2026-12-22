package ru.minelab.launcher.auth;

import com.google.gson.JsonParseException;
import ru.minelab.launcher.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Device credentials never enter the browser, the Minecraft session or the launcher log. */
public final class BestCraftClient {
    public static final URI CONNECT = URI.create("https://bestcraft.pro/launcher/connect");
    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public BestCraftClient() { this(CONNECT.resolve("/api/launcher/")); }

    BestCraftClient(URI endpoint) {
        this.endpoint = endpoint;
    }

    public record Ticket(String deviceCode, String userCode, int expiresIn, int interval) {
        @Override public String toString() { return "Ticket[redacted]"; }
    }
    public enum Status { PENDING, APPROVED, DENIED, EXPIRED }
    public record Poll(Status status, String token) {
        @Override public String toString() { return "Poll[" + status + "]"; }
    }
    public record Profile(long id, String username, String displayName, boolean favorites, boolean friends) {
        public String name() { return displayName == null || displayName.isBlank() ? username : displayName; }
    }

    public static final class RequestFailure extends IOException {
        public final int status;
        RequestFailure(int status) {
            super(switch (status) {
                case 401 -> "Срок входа истёк. Войдите снова.";
                case 429 -> "Слишком много попыток. Повторите через минуту.";
                case 404, 405 -> "Вход через сайт пока недоступен.";
                default -> "Не удалось связаться с BestCraft. Попробуйте позже.";
            });
            this.status = status;
        }
    }

    public Ticket start() throws IOException, InterruptedException {
        var ticket = request("device/start", "POST", null, null, Ticket.class);
        if (!validSecret(ticket.deviceCode()) || ticket.userCode() == null
                || !ticket.userCode().matches("[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}")
                || ticket.expiresIn() < 1 || ticket.expiresIn() > 600
                || ticket.interval() < 1 || ticket.interval() > 60) throw new RequestFailure(0);
        return ticket;
    }

    public Poll poll(Ticket ticket) throws IOException, InterruptedException {
        var result = request("device/poll", "POST", Map.of("deviceCode", ticket.deviceCode()), null, Poll.class);
        if (result.status() == null || result.status() == Status.APPROVED && !validSecret(result.token()))
            throw new RequestFailure(0);
        return result;
    }

    public void cancel(Ticket ticket) throws IOException, InterruptedException {
        request("device/cancel", "POST", Map.of("deviceCode", ticket.deviceCode()), null, Void.class);
    }

    public Profile me(String token) throws IOException, InterruptedException {
        var profile = request("me", "GET", null, token, Profile.class);
        if (profile.id() <= 0 || profile.username() == null || profile.username().isBlank()) throw new RequestFailure(0);
        return profile;
    }

    public record JavaConnection(String host, int port, List<String> supportedVersions, Integer maxPlayers, Long latencyMs) {}
    public record Favorite(long serverId, long entryId, String name, Integer onlinePlayers, String faviconUrl,
                           JavaConnection publicJava, List<String> modes) {
        Favorite localCopy() { return new Favorite(serverId, entryId, name, null, null, null, null); }
    }
    public record FavoritesPage(List<Favorite> content, Boolean last, long observedAt, Long totalElements) {}

    public FavoritesPage favorites(String token, int page) throws IOException, InterruptedException {
        if (page < 0) throw new IllegalArgumentException();
        var result = request("favorites?page=" + page + "&size=100", "GET", null, token, FavoritesPage.class);
        if (result.content() == null || result.last() == null || result.observedAt() <= 0
                || result.totalElements() == null || result.totalElements() < result.content().size()
                || result.content().size() > 100
                || !result.last() && result.content().isEmpty()) throw new RequestFailure(0);
        for (var item : result.content()) {
            if (item == null || item.serverId() <= 0 || item.entryId() <= 0 || item.name() == null
                    || item.name().isBlank()) throw new RequestFailure(0);
        }
        return result;
    }

    public void changeFavorite(String token, long serverId, boolean favorite, UUID operationId, Long entryId, Long observedAt)
            throws IOException, InterruptedException {
        if (serverId <= 0 || operationId == null || favorite && (observedAt == null || observedAt <= 0)
                || !favorite && (entryId == null || entryId <= 0))
            throw new IllegalArgumentException();
        record Change(boolean favorite, UUID operationId, Long entryId, Long observedAt) {}
        request("favorites/" + serverId, "POST", new Change(favorite, operationId, entryId, observedAt), token, Void.class);
    }

    public enum Relationship { FRIEND, INCOMING, OUTGOING, BLOCKED }
    public enum Action { REQUEST, ACCEPT, DECLINE, CANCEL, REMOVE, BLOCK, UNBLOCK, ALLOW_REQUESTS, DENY_REQUESTS }
    public record Friend(String username, String displayName, Relationship state) {}
    public record Friends(List<Friend> entries, boolean allowRequests) {}
    public record Offer(String username, String code) {
        @Override public String toString() { return "Offer[redacted]"; }
    }
    private record Offers(List<Offer> offers) {}
    private record Pass(String pass) {
        @Override public String toString() { return "Pass[redacted]"; }
    }

    /** Bound once to the account that opened the dialog. No credentials in the view model. */
    public final class Social {
        private final String token;
        private final String username;

        public Social(String token, String username) {
            this.token = token;
            this.username = username;
        }

        public String username() { return username; }

        public Friends list() throws IOException, InterruptedException {
            var friends = request("friends", "GET", null, token, Friends.class);
            if (friends.entries() == null || friends.entries().stream().anyMatch(f -> f == null
                    || f.username() == null || f.state() == null || f.displayName() == null)) throw new RequestFailure(0);
            return friends;
        }

        public void change(Action action, String target) throws IOException, InterruptedException {
            record Change(Action action, String username, String expectedUsername) {}
            request("friends", "POST", new Change(action, target, username), token, Void.class);
        }

        public List<Offer> invitations() throws IOException, InterruptedException {
            var offers = request("worlds", "GET", null, token, Offers.class);
            if (offers.offers() == null || offers.offers().stream().anyMatch(o -> o == null
                    || o.username() == null || o.code() == null)) throw new RequestFailure(0);
            return offers.offers();
        }

        public ru.minelab.launcher.minecraft.WorldChannel open(String target, String code, String nickname)
                throws IOException, InterruptedException {
            record Play(String username, String code, String nickname) {
                @Override public String toString() { return "Play[redacted]"; }
            }
            var pass = request("worlds", "POST", new Play(target, code, nickname), token, Pass.class);
            if (!validSecret(pass.pass())) throw new RequestFailure(0);
            var ws = URI.create(endpoint.resolve("worlds/play").toString().replaceFirst("^http", "ws"));
            return ru.minelab.launcher.minecraft.FriendLink.open(http, ws, pass.pass());
        }
    }

    public void revoke(String token) throws IOException, InterruptedException {
        try {
            request("session", "DELETE", null, token, Void.class);
        } catch (RequestFailure failure) {
            if (failure.status != 401) throw failure;
        }
    }

    static boolean validSecret(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{43}");
    }

    private <T> T request(String path, String method, Object payload, String token, Class<T> type)
            throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(endpoint.resolve(path)).timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json").header("Cache-Control", "no-store");
        if (token != null) {
            if (!validSecret(token)) throw new RequestFailure(401);
            builder.header("Authorization", "Bearer " + token);
        }
        var body = HttpRequest.BodyPublishers.noBody();
        if (payload != null) {
            builder.header("Content-Type", "application/json");
            body = HttpRequest.BodyPublishers.ofString(Json.GSON.toJson(payload));
        }
        var response = http.send(builder.method(method, body).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != (type == Void.class ? 204 : 200)) throw new RequestFailure(response.statusCode());
        if (type == Void.class) return null;
        try {
            var value = Json.GSON.fromJson(response.body(), type);
            if (value != null) return value;
        } catch (JsonParseException ignored) {
            // Parser messages can contain response data.
        }
        throw new RequestFailure(0);
    }
}

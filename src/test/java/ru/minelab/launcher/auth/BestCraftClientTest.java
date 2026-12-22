package ru.minelab.launcher.auth;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BestCraftClientTest {
    private static final String DEVICE = "d".repeat(43);
    private static final String TOKEN = "t".repeat(43);
    private HttpServer server;
    private BestCraftClient client;
    private final List<String> requests = new ArrayList<>();
    private final AtomicReference<Reply> reply = new AtomicReference<>();

    @BeforeEach void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/api/launcher/", exchange -> {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!body.isEmpty()) body = JsonParser.parseString(body).toString();
            synchronized (requests) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI()
                        + " " + exchange.getRequestHeaders().getFirst("Authorization") + " " + body);
            }
            var current = reply.get();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (current.status() == 302) exchange.getResponseHeaders().set("Location", "/api/launcher/me");
            if (current.status() == 204) exchange.sendResponseHeaders(204, -1);
            else {
                byte[] bytes = current.body().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(current.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
        client = LoopbackClient.at(server.getAddress().getPort());
    }

    @AfterEach void stopServer() { server.stop(0); }

    @Test void completesDeviceLoginProfileAndRevokeAndSendsExpectedRequests() throws Exception {
        reply.set(new Reply(200, "{\"deviceCode\":\"" + DEVICE + "\",\"userCode\":\"ABCD-EFGH\",\"expiresIn\":600,\"interval\":60}"));
        var ticket = client.start();
        assertEquals(DEVICE, ticket.deviceCode());
        assertEquals("ABCD-EFGH", ticket.userCode());
        reply.set(new Reply(200, "{\"status\":\"APPROVED\",\"token\":\"" + TOKEN + "\"}"));
        var poll = client.poll(ticket);
        assertEquals(BestCraftClient.Status.APPROVED, poll.status());
        assertEquals(TOKEN, poll.token());
        reply.set(new Reply(200, "{\"id\":42,\"username\":\"Player\",\"displayName\":\"Builder\"}"));
        assertEquals("Builder", client.me(TOKEN).name());
        reply.set(new Reply(204, ""));
        client.revoke(TOKEN);
        assertEquals(List.of(
                "POST /api/launcher/device/start null ",
                "POST /api/launcher/device/poll null {\"deviceCode\":\"" + DEVICE + "\"}",
                "GET /api/launcher/me Bearer " + TOKEN + " ",
                "DELETE /api/launcher/session Bearer " + TOKEN + " "
        ), snapshot());
    }

    @Test void cancellationPostsOnlyDeviceCode() throws Exception {
        reply.set(new Reply(204, ""));
        client.cancel(new BestCraftClient.Ticket(DEVICE, "ABCD-EFGH", 10, 1));
        assertEquals(List.of("POST /api/launcher/device/cancel null {\"deviceCode\":\"" + DEVICE + "\"}"), snapshot());
    }

    @Test void validatesTicketPollAndProfileBoundaries() throws Exception {
        reply.set(new Reply(200, ticketJson(1, 60)));
        assertEquals(1, client.start().expiresIn());
        reply.set(new Reply(200, ticketJson(600, 1)));
        assertEquals(1, client.start().interval());
        for (String invalid : List.of(ticketJson(0, 1), ticketJson(601, 1), ticketJson(30, 0), ticketJson(30, 61),
                ticketJson(30, 1).replace("ABCD-EFGH", "ABCD-I0O1"), ticketJson(30, 1).replace(DEVICE, "short"))) {
            reply.set(new Reply(200, invalid));
            assertThrows(BestCraftClient.RequestFailure.class, client::start);
        }
        var ticket = new BestCraftClient.Ticket(DEVICE, "ABCD-EFGH", 30, 1);
        reply.set(new Reply(200, "{\"status\":\"APPROVED\",\"token\":\"short\"}"));
        assertThrows(BestCraftClient.RequestFailure.class, () -> client.poll(ticket));
        reply.set(new Reply(200, "{\"status\":\"PENDING\"}"));
        assertEquals(BestCraftClient.Status.PENDING, client.poll(ticket).status());
        reply.set(new Reply(200, "{\"id\":0,\"username\":\"Player\"}"));
        assertThrows(BestCraftClient.RequestFailure.class, () -> client.me(TOKEN));
        reply.set(new Reply(200, "{\"id\":1,\"username\":\" \"}"));
        assertThrows(BestCraftClient.RequestFailure.class, () -> client.me(TOKEN));
    }

    @Test void errorsDoNotExposeSecretsAndInvalidTokenNeverGoesOnWire() throws Exception {
        String secret = "s".repeat(43);
        reply.set(new Reply(500, "sensitive response " + secret));
        var error = assertThrows(BestCraftClient.RequestFailure.class, () -> client.me(secret));
        assertFalse(error.getMessage().contains(secret));
        assertFalse(new BestCraftClient.Ticket(secret, "ABCD-EFGH", 1, 1).toString().contains(secret));
        assertFalse(new BestCraftClient.Poll(BestCraftClient.Status.APPROVED, secret).toString().contains(secret));
        assertEquals(1, snapshot().size());
        synchronized (requests) { requests.clear(); }
        assertThrows(BestCraftClient.RequestFailure.class, () -> client.me("bad-token"));
        assertTrue(snapshot().isEmpty());
    }

    @Test void rejectsRedirectAndMalformedOrIncompleteResponses() throws Exception {
        reply.set(new Reply(302, ""));
        var error = assertThrows(BestCraftClient.RequestFailure.class, client::start);
        assertEquals(302, error.status);
        assertEquals(1, snapshot().size());
        reply.set(new Reply(200, "not-json"));
        assertThrows(BestCraftClient.RequestFailure.class, client::start);
        reply.set(new Reply(200, "{\"id\":1}"));
        assertThrows(BestCraftClient.RequestFailure.class, () -> client.me(TOKEN));
        reply.set(new Reply(200, "{}"));
        assertThrows(BestCraftClient.RequestFailure.class,
                () -> client.poll(new BestCraftClient.Ticket(DEVICE, "ABCD-EFGH", 10, 1)));
    }

    @Test void revokeTreatsUnauthorizedAsAlreadyRevokedButPropagatesOtherFailures() throws Exception {
        reply.set(new Reply(401, "secret=" + TOKEN));
        assertDoesNotThrow(() -> client.revoke(TOKEN));
        reply.set(new Reply(503, "secret=" + TOKEN));
        var error = assertThrows(BestCraftClient.RequestFailure.class, () -> client.revoke(TOKEN));
        assertFalse(error.getMessage().contains(TOKEN));
    }

    @Test void favoritesUsesAuthenticatedGetAndChangeFavoritePostsOperationAndEntryIds() throws Exception {
        reply.set(new Reply(200, "{\"content\":[{\"serverId\":7,\"entryId\":19,\"name\":\"Survival\",\"onlinePlayers\":3}],\"last\":true,\"totalElements\":201,\"observedAt\":1234}"));
        var page = client.favorites(TOKEN, 2);
        assertEquals(19, page.content().getFirst().entryId());

        UUID operationId = UUID.fromString("a9f615b6-775f-4e8d-a5ef-e72fe1851c23");
        reply.set(new Reply(204, ""));
        client.changeFavorite(TOKEN, 7, false, operationId, 19L, null);

        assertEquals(List.of(
                "GET /api/launcher/favorites?page=2&size=100 Bearer " + TOKEN + " ",
                "POST /api/launcher/favorites/7 Bearer " + TOKEN
                        + " {\"favorite\":false,\"operationId\":\"" + operationId + "\",\"entryId\":19}"
        ), snapshot());
    }

    @Test void favoriteProfileFlagIsTrueWhenPresentAndFalseWhenMissing() throws Exception {
        reply.set(new Reply(200, "{\"id\":1,\"username\":\"Player\",\"favorites\":true}"));
        assertTrue(client.me(TOKEN).favorites());
        reply.set(new Reply(200, "{\"id\":1,\"username\":\"Player\"}"));
        assertFalse(client.me(TOKEN).favorites());
        assertEquals(List.of(
                "GET /api/launcher/me Bearer " + TOKEN + " ",
                "GET /api/launcher/me Bearer " + TOKEN + " "
        ), snapshot());
    }

    @Test void favoritesRejectsInvalidPageAndMalformedOrFailedResponsesWithoutLeakingToken() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> client.favorites(TOKEN, -1));
        assertTrue(snapshot().isEmpty());

        for (String invalid : List.of("not-json", "{}", "{\"content\":[],\"last\":false}",
                "{\"content\":[{\"serverId\":7,\"entryId\":0,\"name\":\"Survival\"}],\"last\":true}")) {
            reply.set(new Reply(200, invalid));
            var failure = assertThrows(BestCraftClient.RequestFailure.class, () -> client.favorites(TOKEN, 0));
            assertFalse(failure.getMessage().contains(TOKEN));
        }
        reply.set(new Reply(503, "response contains " + TOKEN));
        var failure = assertThrows(BestCraftClient.RequestFailure.class, () -> client.favorites(TOKEN, 0));
        assertFalse(failure.getMessage().contains(TOKEN));
        assertEquals(5, snapshot().size());
        assertTrue(snapshot().stream().allMatch(request -> request.contains("Bearer " + TOKEN)));
    }

    @Test void changeFavoriteRejectsInvalidIdentifiersAndNeverSendsRequest() throws Exception {
        UUID operationId = UUID.fromString("a9f615b6-775f-4e8d-a5ef-e72fe1851c23");
        assertThrows(IllegalArgumentException.class, () -> client.changeFavorite(TOKEN, 0, true, operationId, null, 1234L));
        assertThrows(IllegalArgumentException.class, () -> client.changeFavorite(TOKEN, 7, true, null, null, 1234L));
        assertThrows(IllegalArgumentException.class, () -> client.changeFavorite(TOKEN, 7, false, operationId, null, null));
        assertThrows(IllegalArgumentException.class, () -> client.changeFavorite(TOKEN, 7, false, operationId, 0L, null));
        assertTrue(snapshot().isEmpty());
    }

    @Test void friendsRequireSeparateConsentAndUseTheAccountThatOpenedTheDialog() throws Exception {
        reply.set(new Reply(200, """
                {"id":42,"username":"Owner","favorites":true}
                """));
        assertFalse(client.me(TOKEN).friends());
        reply.set(new Reply(200, """
                {"id":42,"username":"Owner","friends":true}
                """));
        var profile = client.me(TOKEN);
        assertTrue(profile.friends());
        assertFalse(profile.favorites());
        var social = client.new Social(TOKEN, profile.username());
        reply.set(new Reply(200, """
                {"entries":[{"username":"player","displayName":"Alex","state":"INCOMING"}],"allowRequests":true}
                """));
        var list = social.list();
        assertTrue(list.allowRequests());
        assertEquals(BestCraftClient.Relationship.INCOMING, list.entries().getFirst().state());
        reply.set(new Reply(204, ""));
        social.change(BestCraftClient.Action.ACCEPT, "player");
        var request = snapshot().getLast();
        assertTrue(request.startsWith("POST /api/launcher/friends Bearer " + TOKEN + " "));
        var change = JsonParser.parseString(request.substring(request.indexOf('{'))).getAsJsonObject();
        assertEquals("Owner", change.get("expectedUsername").getAsString());
        assertEquals("player", change.get("username").getAsString());
        assertEquals("ACCEPT", change.get("action").getAsString());
        assertFalse(change.toString().contains(TOKEN));
    }

    @Test void invitationsArePrivateAndInvalidPassesNeverReachTheUpgrade() throws Exception {
        var social = client.new Social(TOKEN, "Owner");
        reply.set(new Reply(200, """
                {"offers":[{"username":"player","code":"BC-ABCDEFGH22"}]}
                """));
        var offer = social.invitations().getFirst();
        assertEquals("BC-ABCDEFGH22", offer.code());
        assertFalse(offer.toString().contains(offer.code()));
        reply.set(new Reply(200, """
                {"pass":"too-short"}
                """));
        assertThrows(BestCraftClient.RequestFailure.class, () -> social.open(null, offer.code(), "Explorer"));
        assertEquals(2, snapshot().size());
        assertTrue(snapshot().getFirst().startsWith("GET /api/launcher/worlds Bearer " + TOKEN));
        assertTrue(snapshot().getLast().startsWith("POST /api/launcher/worlds Bearer " + TOKEN));
        assertFalse(snapshot().getLast().split(" ")[1].contains(offer.code()));
        reply.set(new Reply(403, TOKEN + offer.code()));
        var denied = assertThrows(BestCraftClient.RequestFailure.class, social::list);
        assertEquals(403, denied.status);
        assertFalse(denied.getMessage().contains(TOKEN));
        assertFalse(denied.getMessage().contains(offer.code()));
        reply.set(new Reply(200, """
                {"entries":[{"username":"other","displayName":"Alex","state":"UNKNOWN"}]}
                """));
        assertThrows(BestCraftClient.RequestFailure.class, social::list);
    }

    private static String ticketJson(int expires, int interval) {
        return "{\"deviceCode\":\"" + DEVICE + "\",\"userCode\":\"ABCD-EFGH\",\"expiresIn\":" + expires + ",\"interval\":" + interval + "}";
    }

    private List<String> snapshot() { synchronized (requests) { return List.copyOf(requests); } }
    private record Reply(int status, String body) { }
}

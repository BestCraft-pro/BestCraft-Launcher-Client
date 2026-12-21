package ru.minelab.launcher.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.LauncherConfig.Bookmark;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class FavoriteLibraryTest {
    private static final String TOKEN = "a".repeat(43);
    @TempDir Path home;
    private HttpServer server;
    private BestCraftClient api;
    private FavoriteLibrary library;
    private final List<JsonObject> writes = new CopyOnWriteArrayList<>();
    private final AtomicInteger pageReads = new AtomicInteger();
    private volatile int postStatus = 204;
    private volatile int secondStatus = 200;
    private volatile int entryId = 50;
    private volatile boolean includeAdded;

    @BeforeEach void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/launcher/favorites", exchange -> {
            try (exchange) {
                if (exchange.getRequestMethod().equals("POST")) {
                    writes.add(JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8)).getAsJsonObject());
                    exchange.sendResponseHeaders(postStatus, -1);
                    return;
                }
                pageReads.incrementAndGet();
                boolean second = exchange.getRequestURI().getQuery().startsWith("page=1&");
                if (second && secondStatus != 200) {
                    exchange.sendResponseHeaders(secondStatus, -1);
                    return;
                }
                String items = second ? item(2, 51) : item(1, entryId);
                if (second && includeAdded) items += "," + item(3, 52);
                String response = """
                        {"content":[%s],"last":%s,"totalElements":%d,"observedAt":%d}
                        """.formatted(items, second, includeAdded ? 3 : 2, second ? 8888 : 1234);
                byte[] body = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        api = LoopbackClient.at(server.getAddress().getPort());
        library = new FavoriteLibrary(home, 17, List.of(new Bookmark("Guest", "private.test", 25565, "", 3)));
    }

    private static String item(long id, long entry) {
        return "{\"serverId\":" + id + ",\"name\":\"Server " + id + "\",\"entryId\":" + entry
                + ",\"publicJava\":{\"host\":\"public.example.test\",\"port\":25565}}";
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void mergingIsExplicitDeduplicatedAndDoesNotUploadPrivateAddresses() throws Exception {
        library.synchronize(api, TOKEN);
        assertEquals(2, pageReads.get());
        assertTrue(writes.isEmpty());
        var local = List.of(new Bookmark("Guest", "private.test", 25565, "", 3),
                new Bookmark("Other", "other.test", 25565, "", 3),
                new Bookmark("Unlisted", "private.test", 25565, "", 0),
                new Bookmark("Existing", "private.test", 25565, "", 2));
        library.merge(local);
        library.merge(local);
        assertEquals(3, library.view().favorites().size());
        postStatus = 503;
        assertThrows(IOException.class, () -> library.synchronize(api, TOKEN));
        assertEquals(1, writes.size());
        var body = writes.getFirst();
        assertEquals(1234, body.get("observedAt").getAsLong());
        assertFalse(body.has("entryId"));
        assertTrue(body.get("favorite").getAsBoolean());
        assertFalse(body.toString().contains("private.test"));
        var file = Files.readString(home.resolve("account-favorites/17.json"));
        assertFalse(file.contains("private.test"));
        assertFalse(file.contains("public.example.test"));
        assertFalse(file.contains(TOKEN));

        var other = new FavoriteLibrary(home, 18, List.of());
        assertTrue(other.view().favorites().isEmpty());
        assertTrue(other.view().pending().isEmpty());
        assertTrue(other.view().mergeCandidates().isEmpty());

        // The original write may have succeeded but its reply was lost.
        // Another client then removed that entry. A receipt returns 204 without adding it back.
        var restored = new FavoriteLibrary(home, 17, List.of());
        postStatus = 204;
        restored.synchronize(api, TOKEN);
        assertEquals(body, writes.getLast());
        assertEquals(2, writes.size());
        assertTrue(restored.view().pending().isEmpty());
        assertEquals(2, restored.view().favorites().size());
        restored.merge(local);
        restored.synchronize(api, TOKEN);
        assertEquals(2, writes.size());
    }

    @Test void aServerSeenOnTheWebsiteIsNeverOfferedForImportAgain() throws Exception {
        var local = List.of(new Bookmark("On site", "one.test", 25565, "", 1),
                new Bookmark("Guest", "three.test", 25565, "", 3));
        library = new FavoriteLibrary(home, 17, local);
        includeAdded = true;
        library.synchronize(api, TOKEN);
        assertTrue(library.view().mergeCandidates().isEmpty());
        includeAdded = false;
        var restored = new FavoriteLibrary(home, 17, local);
        restored.synchronize(api, TOKEN);
        assertTrue(restored.view().mergeCandidates().isEmpty());
        restored.merge(local);
        assertTrue(restored.view().pending().isEmpty());
    }

    @Test void incompletePageCannotReplaceSnapshotAndStaleDeleteCannotAffectNewEntry() throws Exception {
        library.synchronize(api, TOKEN);
        library.toggle(1, "Server 1");
        assertEquals(1, library.view().favorites().size());
        secondStatus = 503;
        assertThrows(IOException.class, () -> library.synchronize(api, TOKEN));
        assertTrue(writes.isEmpty());
        var restored = new FavoriteLibrary(home, 17, List.of());
        assertEquals(2, restored.view().favorites().getFirst().serverId());
        secondStatus = 200;
        entryId = 88;
        assertTrue(restored.synchronize(api, TOKEN));
        assertTrue(writes.isEmpty());
        assertTrue(restored.view().pending().isEmpty());
        assertEquals(88, restored.view().favorites().getFirst().entryId());
    }

    @Test void concurrentLocalEditSurvivesWhileEarlierChangeIsBeingAcknowledged() throws Exception {
        library.synchronize(api, TOKEN);
        library.toggle(3, "Server 3");
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        server.createContext("/api/launcher/favorites/3", exchange -> {
            try (exchange) {
                reached.countDown();
                try { proceed.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                includeAdded = true;
                exchange.sendResponseHeaders(204, -1);
            }
        });
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var sync = pool.submit(() -> library.synchronize(api, TOKEN));
            assertTrue(reached.await(5, TimeUnit.SECONDS));
            library.toggle(1, "Server 1");
            proceed.countDown();
            assertFalse(sync.get(5, TimeUnit.SECONDS));
        }
        var view = new FavoriteLibrary(home, 17, List.of()).view();
        assertEquals(java.util.Set.of(1L), view.pending());
        assertEquals(List.of(2L, 3L), view.favorites().stream().map(BestCraftClient.Favorite::serverId).toList());
        library.close();
        assertThrows(InterruptedException.class, () -> library.synchronize(api, TOKEN));
    }
}

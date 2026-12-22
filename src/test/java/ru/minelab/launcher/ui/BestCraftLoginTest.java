package ru.minelab.launcher.ui;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.auth.LauncherTokenStore;
import ru.minelab.launcher.auth.LoopbackClient;
import ru.minelab.launcher.config.LauncherConfig;

import javax.swing.*;
import java.awt.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class BestCraftLoginTest {
    private LauncherPanel ui;

    @Test
    void closingDuringProfileFetchRevokesLateSessionAndKeepsGameNickname(@TempDir Path home) throws Exception {
        closeDuringExchange(home, false);
    }

    @Test
    void closingLauncherDuringPollRevokesLateApproval(@TempDir Path home) throws Exception {
        closeDuringExchange(home, true);
    }

    private void closeDuringExchange(Path home, boolean duringPoll) throws Exception {
        var fetching = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var revoked = new CountDownLatch(1);
        var saved = new AtomicBoolean();
        var store = new LauncherTokenStore(home) {
            @Override public boolean supported() { return true; }
            @Override public void save(String value) { saved.set(true); }
        };
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/launcher/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.equals(duringPoll ? "/api/launcher/device/poll" : "/api/launcher/me")) {
                    fetching.countDown();
                    try { release.await(8, TimeUnit.SECONDS); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                }
                String json = switch (path) {
                    case "/api/launcher/device/start" -> """
                            {"deviceCode":"%s","userCode":"ABCD-2345","expiresIn":300,"interval":1}
                            """.formatted("d".repeat(43));
                    case "/api/launcher/device/poll" -> """
                            {"status":"APPROVED","token":"%s"}
                            """.formatted("t".repeat(43));
                    case "/api/launcher/me" -> {
                        yield "{\"id\":1,\"username\":\"TestProfile\"}";
                    }
                    case "/api/launcher/session" -> {
                        if ("DELETE".equals(exchange.getRequestMethod())) revoked.countDown();
                        yield null;
                    }
                    default -> null;
                };
                if (json == null) exchange.sendResponseHeaders(204, -1);
                else {
                    byte[] data = json.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, data.length);
                    exchange.getResponseBody().write(data);
                }
            }
        });
        server.start();
        try {
            SwingUtilities.invokeAndWait(() -> {
                ui = new LauncherPanel(LauncherConfig.defaults(), null);
                ui.nickname.setText("Explorer");
                ui.login = new BestCraftLogin(ui, LoopbackClient.at(server.getAddress().getPort()), store, home, () -> {});
                ui.sheets.profile();
                button(ui.sheets, "Запомнить вход на этом устройстве").doClick(0);
                button(ui.sheets, "Войти через BestCraft.pro").doClick(0);
            });
            assertTrue(fetching.await(8, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(button(ui.sheets, "Сохранить ник").isEnabled());
                if (duringPoll) ui.login.close();
                else ui.sheets.close();
            });
            release.countDown();
            assertTrue(revoked.await(8, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertNull(ui.login.accountName());
                assertEquals("Explorer", ui.camp.profile.getText());
                assertFalse(saved.get());
            });
        } finally {
            release.countDown();
            server.stop(0);
            SwingUtilities.invokeAndWait(() -> {
                if (ui.login != null) ui.login.close();
                ui.servers.close();
            });
        }
    }

    @Test
    void profileOpensSiteFavoritesAndKeepsLocalBookmarksSeparate(@TempDir Path home) throws Exception {
        var response = new AtomicInteger(200);
        var cleared = new AtomicBoolean();
        var store = new LauncherTokenStore(home) {
            @Override public String load() { return "t".repeat(43); }
            @Override public void clear() { cleared.set(true); }
        };
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/launcher/", exchange -> {
            try (exchange) {
                boolean profile = exchange.getRequestURI().getPath().endsWith("/me");
                int status = profile ? 200 : response.get();
                String json = profile ? """
                        {"id":7,"username":"SiteUser","favorites":true}
                        """ : """
                        {"content":[{"serverId":12,"entryId":2,"name":"SiteOnly"}],
                         "observedAt":1000,"totalElements":1,"last":true}
                        """;
                byte[] data = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try {
            SwingUtilities.invokeAndWait(() -> {
                var config = LauncherConfig.defaults();
                config.favorites = java.util.List.of(new LauncherConfig.Bookmark("Local", "local.example", 25565, "", 42));
                ui = new LauncherPanel(config, null);
                ui.nickname.setText("Explorer");
                ui.login = new BestCraftLogin(ui, LoopbackClient.at(server.getAddress().getPort()), store, home, () -> {});
                ui.login.restore();
            });
            awaitUi(() -> "SiteUser".equals(ui.login.accountName()));
            SwingUtilities.invokeAndWait(() -> {
                ui.servers.filters.minimum.setValue(100);
                ui.servers.setGameActions(true, true);
                ui.sheets.profile();
                ui.nickname.setText("Unsaved");
                button(ui.sheets, "Избранное").doClick(0);
                assertFalse(ui.sheets.isVisible());
                assertTrue(ui.servers.isVisible());
                assertTrue(ui.servers.filters.favorites());
                assertEquals("Explorer", ui.nickname.getText());
            });
            awaitUi(() -> ui.servers.list.getSelectedValue() != null
                    && ui.servers.list.getSelectedValue().serverId() == 12);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(1, ui.servers.list.getModel().getSize());
                assertFalse(ui.servers.card.join.isEnabled());
                assertFalse(ui.servers.card.save.isEnabled());
                response.set(403);
                ui.servers.refreshFavorites();
            });
            awaitUi(() -> ui.servers.list.getSelectedValue() != null
                    && ui.servers.list.getSelectedValue().serverId() == 42);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("SiteUser", ui.login.accountName());
                assertFalse(cleared.get());
                response.set(401);
                ui.login.restore();
            });
            awaitUi(() -> cleared.get() && ui.login.accountName() == null);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals("Explorer", ui.camp.profile.getText());
                assertEquals("Local", ui.servers.list.getSelectedValue().name());
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                ui.login.close();
                ui.servers.close();
            });
            server.stop(0);
        }
    }

    private static void awaitUi(BooleanSupplier condition) throws Exception {
        var done = new AtomicBoolean();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> done.set(condition.getAsBoolean()));
            if (done.get()) return;
            Thread.sleep(20);
        }
        fail("Timed out waiting for account state");
    }

    private static AbstractButton button(Container parent, String label) {
        for (var child : parent.getComponents()) {
            if (child instanceof AbstractButton button && label.equals(button.getText())) return button;
            if (child instanceof Container container) {
                var match = button(container, label);
                if (match != null) return match;
            }
        }
        return null;
    }
}

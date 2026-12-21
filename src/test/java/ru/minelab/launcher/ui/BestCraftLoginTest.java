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

import static org.junit.jupiter.api.Assertions.*;

class BestCraftLoginTest {
    private LauncherPanel ui;

    @Test
    void closingDuringProfileFetchRevokesLateSessionAndKeepsGameNickname(@TempDir Path home) throws Exception {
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
                String json = switch (exchange.getRequestURI().getPath()) {
                    case "/api/launcher/device/start" -> """
                            {"deviceCode":"%s","userCode":"ABCD-2345","expiresIn":300,"interval":1}
                            """.formatted("d".repeat(43));
                    case "/api/launcher/device/poll" -> """
                            {"status":"APPROVED","token":"%s"}
                            """.formatted("t".repeat(43));
                    case "/api/launcher/me" -> {
                        fetching.countDown();
                        try { release.await(8, TimeUnit.SECONDS); }
                        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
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
                ui.sheets.close();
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

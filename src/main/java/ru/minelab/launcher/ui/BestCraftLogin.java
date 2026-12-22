package ru.minelab.launcher.ui;

import ru.minelab.launcher.auth.BestCraftClient;
import ru.minelab.launcher.auth.LauncherTokenStore;
import ru.minelab.launcher.ui.ServerPanel.LocalFavorites;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static ru.minelab.launcher.ui.GameStyle.*;
import static ru.minelab.launcher.ui.LauncherPanel.transparent;
import static ru.minelab.launcher.ui.LauncherTheme.*;

/** Separate from the Minecraft identity. Only the worker accesses the credential store. */
final class BestCraftLogin implements AutoCloseable {
    private final LauncherPanel ui;
    private final BestCraftClient api;
    private final LauncherTokenStore store;
    private final Runnable browser;
    private final Path directory;
    private final JCheckBox remember = new JCheckBox("Запомнить вход на этом устройстве");
    private final java.util.concurrent.ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "BestCraft account");
                thread.setDaemon(true);
                return thread;
            });
    final JPanel panel = transparent(new BorderLayout(0, px(8)));
    private final JPanel actions = transparent(new GridLayout(1, 0, px(8), 0));
    private BestCraftClient.Profile profile;
    private String session;
    private boolean closed;
    private JButton saveNickname;
    private JLabel waitingHint;
    private Object starting;
    private java.util.concurrent.ScheduledFuture<?> timer;
    private BestCraftClient.Ticket pending;
    private String exchanging;

    void bindSaveButton(JButton button) {
        saveNickname = button;
        if (button != null) button.setEnabled(starting == null && pending == null);
    }

    BestCraftLogin(LauncherPanel ui, BestCraftClient api, LauncherTokenStore store, Path directory, Runnable browser) {
        this.directory = directory;
        this.ui = ui;
        this.api = api;
        this.store = store;
        this.browser = browser;
        remember.setForeground(MUTED);
        remember.setFont(body(13, false));
        remember.setOpaque(false);
        panel.setPreferredSize(scaledSize(0, 142));
        guest(null);
    }

    BestCraftClient.Social social() {
        return profile != null && profile.friends() ? api.new Social(session, profile.username()) : null;
    }

    String accountName() { return profile == null ? null : profile.name(); }

    private JLabel text(String value, int size, boolean title) {
        var label = new JLabel();
        label.putClientProperty("html.disable", true);
        label.setText(value);
        label.setForeground(title ? TEXT : MUTED);
        label.setFont(title ? heading(size) : body(size, false));
        return label;
    }

    private void show(String title, String detail, JButton... buttons) {
        panel.removeAll();
        actions.removeAll();
        var rows = transparent(new GridLayout(2, 1));
        rows.add(text(title, 17, true));
        rows.add(text(detail, 13, false));
        panel.add(rows, BorderLayout.NORTH);
        if (buttons.length > 0) {
            for (var button : buttons) actions.add(button);
            panel.add(actions, BorderLayout.SOUTH);
        }
        boolean waiting = starting != null || pending != null;
        if (saveNickname != null) saveNickname.setEnabled(!waiting);
        if (waiting) {
            waitingHint = text("Если закрыть окно, вход отменится.", 13, false);
            panel.add(waitingHint, BorderLayout.CENTER);
        }
        panel.revalidate();
        panel.repaint();
        ui.updateNickname();
    }

    private JButton action(String label, Runnable task) {
        return ui.sheets.action(label, false, task);
    }

    private void guest(String message) {
        guest(message, LocalFavorites.GUEST);
    }

    private void guest(String message, LocalFavorites reason) {
        ui.servers.localFavorites(reason);
        profile = null;
        session = null;
        show("Аккаунт BestCraft", message != null ? message : store.supported()
                ? "Вход через браузер. Играть по нику можно без аккаунта."
                : "Вход до закрытия лаунчера. Можно играть без аккаунта.",
                action("Войти через BestCraft.pro", this::start));
        if (store.supported()) panel.add(remember, BorderLayout.CENTER);
    }

    void restore() {
        show("Аккаунт BestCraft", "Проверяем сохранённый вход…");
        worker.execute(() -> {
            String saved;
            try {
                saved = store.load();
            } catch (IOException | RuntimeException | LinkageError error) {
                later(() -> unavailable(null, "Не удалось открыть хранилище устройства."));
                return;
            }
            if (saved == null) later(() -> guest(null));
            else identify(saved, null);
        });
    }

    private void unavailable(String token, String message) {
        ui.servers.localFavorites(LocalFavorites.OFFLINE);
        session = token;
        show("Аккаунт BestCraft", message, action("Повторить", this::restore),
                action("Забыть вход", this::logout));
    }

    private void start() {
        Object attempt = new Object();
        starting = attempt;
        show("Аккаунт BestCraft", "Получаем одноразовый код…", action("Отменить", this::cancel));
        worker.execute(() -> {
            try {
                var ticket = api.start();
                // This worker serializes all requests. A cancelled start must never open the browser.
                SwingUtilities.invokeLater(() -> {
                    if (closed || starting != attempt) {
                        discard(ticket);
                        return;
                    }
                    starting = null;
                    pending = ticket;
                    String ttl = ticket.expiresIn() % 60 == 0 ? ticket.expiresIn() / 60 + " мин." : ticket.expiresIn() + " сек.";
                    show(ticket.userCode(), "Введите код на bestcraft.pro/launcher/connect за " + ttl,
                            action("Копировать", () -> copyCode(ticket)), action("Открыть сайт", browser),
                            action("Отменить", this::cancel));
                    schedule(ticket, System.nanoTime() + TimeUnit.SECONDS.toNanos(ticket.expiresIn()));
                    browser.run();
                });
            } catch (IOException | InterruptedException | RuntimeException error) {
                later(() -> {
                    if (starting != attempt) return;
                    starting = null;
                    guest(message(error));
                });
            }
        });
    }

    private void copyCode(BestCraftClient.Ticket ticket) {
        if (pending != ticket) return;
        String feedback;
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(ticket.userCode()), null);
            feedback = "Код скопирован. Оставьте это окно открытым.";
        } catch (IllegalStateException | SecurityException | HeadlessException unavailable) {
            feedback = "Введите код вручную на сайте BestCraft.";
        }
        waitingHint.setText(feedback);
    }

    private void schedule(BestCraftClient.Ticket ticket, long deadline) {
        timer = worker.schedule(() -> {
            if (System.nanoTime() >= deadline) {
                later(() -> finish(ticket, "Срок кода истёк. Запросите новый."));
                return;
            }
            try {
                var poll = api.poll(ticket);
                SwingUtilities.invokeLater(() -> {
                    if (closed || pending != ticket) {
                        if (poll.status() == BestCraftClient.Status.APPROVED) revoke(poll.token());
                        return;
                    }
                    switch (poll.status()) {
                        case PENDING -> schedule(ticket, deadline);
                        case DENIED -> finish(ticket, "Вход отклонён на сайте.");
                        case EXPIRED -> finish(ticket, "Срок кода истёк. Запросите новый.");
                        case APPROVED -> {
                            exchanging = poll.token();
                            show("Аккаунт BestCraft", "Получаем профиль…", action("Отменить", this::cancel));
                            worker.execute(() -> identify(poll.token(), ticket));
                        }
                    }
                });
            } catch (IOException | InterruptedException | RuntimeException error) {
                later(() -> {
                    if (pending != ticket) return;
                    if (error instanceof BestCraftClient.RequestFailure failure && failure.status < 500 && failure.status > 0)
                        finish(ticket, message(error));
                    else schedule(ticket, deadline);
                });
            }
        }, ticket.interval(), TimeUnit.SECONDS);
    }

    private void finish(BestCraftClient.Ticket ticket, String detail) {
        if (pending != ticket) return;
        pending = null;
        guest(detail);
    }

    private void identify(String token, BestCraftClient.Ticket ticket) {
        boolean fresh = ticket != null;
        try {
            var account = api.me(token);
            later(() -> {
                if (fresh && pending != ticket) return;
                pending = null;
                exchanging = null;
                ui.servers.localFavorites(account.favorites() ? LocalFavorites.GUEST : LocalFavorites.NO_ACCESS);
                profile = account;
                session = token;
                if (account.favorites()) {
                    ui.servers.bindFavorites(directory, api, token, account.id(), this::accessLost);
                }
                boolean save = fresh && remember.isSelected();
                signedIn(!fresh ? "Вход сохранён на этом устройстве."
                        : save ? "Сохраняем вход…" : "Вход до закрытия лаунчера.");
                if (save) worker.execute(() -> {
                    try {
                        store.save(token);
                        later(() -> {
                            if (session == token) signedIn("Вход сохранён на этом устройстве.");
                        });
                    } catch (IOException | RuntimeException | LinkageError error) {
                        later(() -> {
                            if (session == token) signedIn("Не удалось сохранить вход. Он действует до закрытия.");
                        });
                    }
                });
            });
        } catch (IOException | InterruptedException | RuntimeException error) {
            if (fresh) {
                later(() -> {
                    if (pending != ticket) return;
                    exchanging = null;
                    revoke(token);
                    finish(ticket, message(error));
                });
            } else if (error instanceof BestCraftClient.RequestFailure failure && failure.status == 401) {
                boolean cleared = clear();
                later(() -> {
                    if (cleared) guest(message(error), LocalFavorites.EXPIRED);
                    else unavailable(token, "Не удалось удалить истёкшую сессию.");
                });
            } else later(() -> unavailable(token, message(error)));
        }
    }

    private void signedIn(String detail) {
        show(profile.name() + "  ·  BestCraft", detail,
                action("Избранное", ui::showFavorites), action("Выйти из BestCraft", this::logout));
        panel.add(text(profile.favorites() ? "Избранное синхронизируется с сайтом."
                : "Для синхронизации войдите заново и разрешите доступ.", 13, false), BorderLayout.CENTER);
    }

    private void accessLost(int status) {
        if (status == 401) {
            logout(true);
            return;
        }
        ui.servers.unbindFavorites();
        ui.servers.localFavorites(LocalFavorites.NO_ACCESS);
        profile = new BestCraftClient.Profile(profile.id(), profile.username(), profile.displayName(), false, profile.friends());
        signedIn("Сайт не дал доступ к избранному.");
    }

    private void logout() {
        logout(false);
    }

    private void logout(boolean expired) {
        ui.servers.unbindFavorites();
        var token = session;
        session = null;
        profile = null;
        show("Аккаунт BestCraft", "Завершаем сессию…");
        worker.execute(() -> {
            boolean cleared = clear();
            boolean revoked = expired || token == null;
            if (!revoked) {
                try {
                    api.revoke(token);
                    revoked = true;
                } catch (IOException | InterruptedException | RuntimeException ignored) {
                    // Local sign-out must also work offline.
                }
            }
            boolean success = revoked;
            later(() -> {
                if (!cleared) unavailable(token, "Не удалось удалить данные входа с устройства.");
                else if (expired) guest("Срок входа истёк. Войдите снова.", LocalFavorites.EXPIRED);
                else guest(success ? "Вы вышли из аккаунта." : "Вход удалён с устройства. Сервер не подтвердил выход.");
            });
        });
    }

    private boolean clear() {
        try { store.clear(); return true; }
        catch (IOException | RuntimeException | LinkageError ignored) { return false; }
    }

    void cancel() {
        if (starting == null && pending == null) return;
        starting = null;
        if (timer != null) timer.cancel(false);
        if (exchanging != null) revoke(exchanging);
        else if (pending != null) discard(pending);
        exchanging = null;
        pending = null;
        guest("Вход отменён.");
    }

    private void discard(BestCraftClient.Ticket ticket) {
        if (!worker.isShutdown()) worker.execute(() -> {
            try { api.cancel(ticket); }
            catch (IOException | InterruptedException | RuntimeException ignored) { /* ticket expires */ }
        });
    }

    private void revoke(String token) {
        if (!worker.isShutdown()) worker.execute(() -> {
            try { api.revoke(token); }
            catch (IOException | InterruptedException | RuntimeException ignored) { /* secret is discarded */ }
        });
    }

    private static String message(Exception error) {
        return error instanceof BestCraftClient.RequestFailure ? error.getMessage()
                : "Нет связи с BestCraft. Попробуйте ещё раз.";
    }

    private void later(Runnable task) {
        SwingUtilities.invokeLater(() -> { if (!closed) task.run(); });
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        ui.servers.unbindFavorites();
        cancel();
        // Let in-flight start/poll callbacks enqueue cancellation or revocation before shutdown.
        worker.execute(() -> SwingUtilities.invokeLater(worker::shutdown));
    }
}

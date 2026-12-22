package ru.minelab.launcher.ui;

import ru.minelab.launcher.auth.BestCraftClient;
import ru.minelab.launcher.auth.FavoriteLibrary;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;

import javax.swing.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

/** One instance per verified, consenting account. UI callbacks from a closed session are ignored. */
final class AccountFavorites implements AutoCloseable {
    private final BestCraftClient api;
    private final String token;
    private final Runnable changed;
    private final IntConsumer accessLost;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "BestCraft favorites");
        thread.setDaemon(true);
        return thread;
    });
    private final Timer retry = new Timer(0, event -> refresh());
    private FavoriteLibrary library;
    private boolean syncing;
    private boolean again;
    private boolean closed;
    private boolean loaded;
    private Set<Long> candidates = Set.of();
    private Set<Long> stars = Set.of();
    private Set<Long> pending = Set.of();
    private List<Entry> entries = List.of();
    private String status = "Загружаем избранное…";

    AccountFavorites(Path directory, BestCraftClient api, String token, long owner,
                     List<LauncherConfig.Bookmark> guest, Runnable changed, IntConsumer accessLost) {
        this.api = api;
        this.token = token;
        this.changed = changed;
        this.accessLost = accessLost;
        retry.setRepeats(false);
        worker.execute(() -> {
            try {
                var store = new FavoriteLibrary(directory, owner, guest);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    library = store;
                    publish();
                    refresh();
                });
            } catch (IOException | RuntimeException error) {
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    status = "Не удалось открыть избранное на устройстве";
                    changed.run();
                });
            }
        });
    }

    List<Entry> entries() { return entries; }
    boolean contains(Entry entry) { return stars.contains(entry.serverId()); }
    boolean pending(Entry entry) { return pending.contains(entry.serverId()); }
    boolean canEdit(Entry entry) { return library != null && library.hasSnapshot() && entry.serverId() > 0 && !pending(entry); }
    String status() { return status; }

    int candidates(List<LauncherConfig.Bookmark> guest) {
        if (!loaded || candidates.isEmpty()) return 0;
        return (int) guest.stream().map(LauncherConfig.Bookmark::serverId).distinct()
                .filter(id -> candidates.contains(id) && !pending.contains(id)).count();
    }

    void merge(List<LauncherConfig.Bookmark> bookmarks) {
        if (closed || !loaded || candidates.isEmpty()) return;
        try {
            library.merge(bookmarks);
            publish();
            refresh();
        } catch (IOException error) { saveFailed(); }
    }

    void toggle(Entry entry) {
        if (closed || !canEdit(entry)) return;
        try {
            library.toggle(entry.serverId(), entry.name());
            publish();
            refresh();
        } catch (IOException error) { saveFailed(); }
    }

    private void saveFailed() {
        status = "Изменение не сохранено. Проверьте доступ к папке";
        changed.run();
    }

    private void publish() {
        var view = library.view();
        pending = view.pending();
        candidates = view.mergeCandidates();
        entries = view.favorites().stream().map(Entry::favorite).toList();
        stars = entries.stream().map(Entry::serverId).collect(Collectors.toUnmodifiableSet());
        changed.run();
    }

    void refresh() {
        if (closed || library == null) return;
        if (syncing) {
            again = true;
            return;
        }
        syncing = true;
        retry.stop();
        status = "Обновляем избранное…";
        changed.run();
        worker.execute(() -> {
            try {
                boolean conflict = library.synchronize(api, token);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    loaded = true;
                    syncing = false;
                    status = conflict ? "Список изменился. Показаны данные сайта" : "";
                    publish();
                    if (again || !pending.isEmpty()) {
                        again = false;
                        refresh();
                    }
                });
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    syncing = again = false;
                    int code = failure instanceof BestCraftClient.RequestFailure error ? error.status : 0;
                    if (code == 401 || code == 403) {
                        accessLost.accept(code);
                        return;
                    }
                    status = code == 429 ? "Лимит запросов. Повторим через минуту"
                            : pending.isEmpty() ? "Нет связи с сайтом. Повторим позже"
                            : "Нет связи. Изменения сохранены на устройстве";
                    changed.run();
                    retry.setInitialDelay(code == 429 ? 60_000 : 30_000);
                    retry.restart();
                });
            }
        });
    }

    @Override public void close() {
        closed = true;
        retry.stop();
        if (library != null) library.close();
        worker.shutdownNow();
    }
}

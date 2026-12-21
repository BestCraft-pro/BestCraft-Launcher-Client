package ru.minelab.launcher.auth;

import ru.minelab.launcher.auth.BestCraftClient.Favorite;
import ru.minelab.launcher.config.LauncherConfig.Bookmark;
import ru.minelab.launcher.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Only IDs, names, observation times and edits are persisted. Public connections live in memory. */
public final class FavoriteLibrary {
    private final Path file;
    private State state;
    private boolean closed;

    private record Edit(UUID operationId, long serverId, String name, Long entryId, long observedAt) {
        boolean add() { return entryId == null; }
    }

    private record Snapshot(long observedAt, List<Favorite> items) {}
    private record State(long owner, Set<Long> mergeCandidates, Snapshot snapshot, List<Edit> pending) {
        State localCopy() {
            var local = snapshot.items.stream().map(Favorite::localCopy).toList();
            return new State(owner, Set.copyOf(mergeCandidates), new Snapshot(snapshot.observedAt, local), pending);
        }
    }
    public record View(List<Favorite> favorites, Set<Long> pending, Set<Long> mergeCandidates) {}

    public FavoriteLibrary(Path directory, long owner, List<Bookmark> guest) throws IOException {
        if (owner <= 0) throw new IllegalArgumentException();
        file = directory.resolve("account-favorites").resolve(owner + ".json");
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            var ids = new HashSet<Long>();
            for (var item : guest) if (item.serverId() > 0) ids.add(item.serverId());
            state = new State(owner, Set.copyOf(ids), new Snapshot(0, List.of()), List.of());
            return;
        }
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
            state = Json.GSON.fromJson(Files.readString(file), State.class).localCopy();
            if (state.owner != owner || state.snapshot.observedAt <= 0) throw new IOException();
            var ids = new HashSet<Long>();
            for (var item : state.snapshot.items) {
                if (item.serverId() <= 0 || item.entryId() <= 0 || item.name() == null || !ids.add(item.serverId()))
                    throw new IOException();
            }
            ids.clear();
            for (var edit : state.pending) {
                if (edit.serverId <= 0 || edit.name == null || edit.operationId == null || !ids.add(edit.serverId)
                        || !edit.add() && edit.entryId <= 0) throw new IOException();
            }
        } catch (RuntimeException malformed) {
            throw new IOException("Не удалось прочитать избранное аккаунта.");
        }
    }

    public synchronized boolean hasSnapshot() { return state.snapshot.observedAt > 0; }

    public synchronized View view() {
        var entries = new LinkedHashMap<Long, Favorite>();
        for (var item : state.snapshot.items) entries.put(item.serverId(), item);
        var pending = new HashSet<Long>();
        for (var edit : state.pending) {
            pending.add(edit.serverId);
            if (edit.add()) entries.putFirst(edit.serverId, new Favorite(edit.serverId, 0, edit.name, null, null, null, null));
            else entries.remove(edit.serverId);
        }
        return new View(List.copyOf(entries.values()), Set.copyOf(pending), state.mergeCandidates);
    }

    public synchronized void toggle(long serverId, String name) throws IOException {
        if (serverId <= 0 || closed || !hasSnapshot() || state.pending.stream().anyMatch(edit -> edit.serverId == serverId)) return;
        var existing = state.snapshot.items.stream().filter(item -> item.serverId() == serverId).findFirst();
        var edits = new ArrayList<>(state.pending);
        edits.add(new Edit(UUID.randomUUID(), serverId, name, existing.map(Favorite::entryId).orElse(null), state.snapshot.observedAt));
        commit(new State(state.owner, state.mergeCandidates, state.snapshot, edits));
    }

    /** Passing an empty list records an explicit choice to keep the guest list separate. */
    public synchronized void merge(List<Bookmark> guest) throws IOException {
        if (closed || !hasSnapshot() || state.mergeCandidates.isEmpty()) return;
        var known = new HashSet<Long>();
        state.snapshot.items.forEach(item -> known.add(item.serverId()));
        state.pending.forEach(edit -> known.add(edit.serverId));
        var edits = new ArrayList<>(state.pending);
        for (var item : guest) {
            if (state.mergeCandidates.contains(item.serverId()) && known.add(item.serverId())) {
                edits.add(new Edit(UUID.randomUUID(), item.serverId(), item.name(), null, state.snapshot.observedAt));
            }
        }
        commit(new State(state.owner, Set.of(), state.snapshot, edits));
    }

    private void commit(State next) throws IOException {
        Files.createDirectories(file.getParent());
        var temp = Files.createTempFile(file.getParent(), "favorites-", ".tmp");
        try {
            Files.writeString(temp, Json.GSON.toJson(next.localCopy()));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            state = next;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public synchronized void close() { closed = true; }

    private synchronized void checkOpen() throws InterruptedException {
        if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private Snapshot fetch(BestCraftClient client, String token) throws IOException, InterruptedException {
        var collected = new LinkedHashMap<Long, Favorite>();
        long observedAt = 0;
        long total = 0;
        for (int page = 0; ; page++) {
            checkOpen();
            var part = client.favorites(token, page);
            if (page == 0) {
                observedAt = part.observedAt();
                total = part.totalElements();
            } else if (part.totalElements() != total) throw new IOException();
            for (var item : part.content()) {
                // A concurrent page shift must not publish a partial snapshot.
                if (collected.putIfAbsent(item.serverId(), item) != null) throw new IOException();
            }
            if (part.last()) {
                if (collected.size() != total) throw new IOException();
                return new Snapshot(observedAt, List.copyOf(collected.values()));
            }
            if (collected.size() >= total) throw new IOException();
        }
    }

    /** Only explicit edits travel to the server. A refresh never uploads a cached snapshot. */
    public boolean synchronize(BestCraftClient client, String token) throws IOException, InterruptedException {
        var fresh = fetch(client, token);
        List<Edit> edits;
        synchronized (this) {
            checkOpen();
            edits = state.pending.stream().limit(30).toList();
        }
        boolean conflict = false;
        var done = new HashSet<UUID>();
        var remote = new LinkedHashMap<Long, Favorite>();
        fresh.items.forEach(item -> remote.put(item.serverId(), item));
        boolean changed = false;
        for (var edit : edits) {
            checkOpen();
            var item = remote.get(edit.serverId);
            if (edit.add() == (item != null)) {
                done.add(edit.operationId);
                continue;
            }
            // The replacement favorite belongs to a newer action on another device.
            if (!edit.add() && edit.entryId != item.entryId()) {
                conflict = true;
                done.add(edit.operationId);
                continue;
            }
            try {
                client.changeFavorite(token, edit.serverId, edit.add(), edit.operationId, edit.entryId,
                        edit.add() ? edit.observedAt : null);
                changed = true;
            } catch (BestCraftClient.RequestFailure failure) {
                if (failure.status != 404 && failure.status != 409) throw failure;
                conflict = true;
            }
            done.add(edit.operationId);
        }
        if (changed || conflict) fresh = fetch(client, token);
        synchronized (this) {
            checkOpen();
            var remaining = state.pending.stream().filter(edit -> !done.contains(edit.operationId)).toList();
            // A guest favorite already seen on the site must never be offered after a later removal.
            var candidates = new HashSet<>(state.mergeCandidates);
            fresh.items.forEach(item -> candidates.remove(item.serverId()));
            state.pending.forEach(edit -> candidates.remove(edit.serverId));
            var next = new State(state.owner, Set.copyOf(candidates), fresh, remaining);
            if (!next.equals(state)) commit(next);
        }
        return conflict;
    }
}

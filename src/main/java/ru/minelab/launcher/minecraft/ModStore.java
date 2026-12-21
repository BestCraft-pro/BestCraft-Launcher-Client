package ru.minelab.launcher.minecraft;

import ru.minelab.launcher.minecraft.ModInstaller.FileSource;
import ru.minelab.launcher.minecraft.ModInstaller.ModFile;
import ru.minelab.launcher.util.Json;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** A per-instance manifest. Download URLs are never persisted or taken from this manifest. */
final class ModStore {
    private static final String DIRECTORY = ".bestcraft-mods";
    private static final String INDEX = "index.json";
    private static final Pattern FORGE_ID = Pattern.compile("(?m)^\\s*modId\\s*=\\s*[\\\"']([a-z0-9_-]+)[\\\"']");

    private record Index(List<ModFile> files, String backup) {}
    private record Change(List<ModFile> removed, List<ModFile> added, Index previous) {}

    private ModStore() {}

    static Map<String, ModFile> read(Path game) throws IOException {
        return indexByKey(readIndex(game.resolve(DIRECTORY)).files);
    }

    private static Index readIndex(Path state) throws IOException {
        if (Files.isSymbolicLink(state)) throw new IOException("Недопустимая папка данных модов.");
        Path file = state.resolve(INDEX);
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new Index(List.of(), "");
        Index index = read(file, Index.class);
        validate(index);
        return index;
    }

    private static <T> T read(Path file, Class<T> type) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 4_194_304)
            throw new IOException("Не удалось прочитать данные модов.");
        try {
            T data = Json.GSON.fromJson(Files.readString(file), type);
            if (data == null) throw new IOException("Пустые данные модов.");
            return data;
        } catch (RuntimeException e) {
            throw new IOException("Повреждены данные модов.", e);
        }
    }

    private static void validate(Index index) throws IOException {
        if (index == null || index.backup == null || !index.backup.matches("(|change-[0-9]+)"))
            throw new IOException("Недопустимое имя резервной копии.");
        indexByKey(index.files);
    }

    private static Map<String, ModFile> indexByKey(List<ModFile> files) throws IOException {
        if (files == null || files.size() > 4096) throw new IOException("Некорректный список модов.");
        Map<String, ModFile> result = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (ModFile file : files) {
            if (file == null || file.key() == null || !file.key().matches("(MODRINTH|CURSEFORGE):[a-zA-Z0-9_-]{1,64}")
                    || file.name() == null || !seen.add(file.name().toLowerCase(Locale.ROOT)) || file.size() <= 0
                    || file.sha1() == null || !file.sha1().matches("[a-f0-9]{40}") || file.required() == null
                    || file.incompatible() == null || file.versionId() == null || file.version() == null
                    || file.title() == null || file.published() == null || result.put(file.key(), file) != null)
                throw new IOException("Недопустимая или повторная запись в списке модов.");
            ModInstaller.validateName(file.name());
        }
        return result;
    }

    static boolean matches(Path path, ModFile expected) throws IOException {
        return Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) == expected.size()
                && Sha1.matches(path, expected.sha1());
    }

    static void validateDependencies(Map<String, ModFile> proposed) throws IOException {
        for (var file : proposed.values()) {
            for (String id : file.incompatible()) {
                if (proposed.containsKey(id))
                    throw new IOException("Конфликт модов «" + file.title() + "» и «" + proposed.get(id).title() + "».");
            }
            for (var requirement : file.required().entrySet()) {
                var version = proposed.get(requirement.getKey());
                if (version == null || !requirement.getValue().isBlank() && !requirement.getValue().equals(version.versionId()))
                    throw new IOException("Проверьте зависимость " + requirement.getKey() + " мода «" + file.title() + "».");
            }
        }
    }

    private static void ensureDirectory(Path path) throws IOException {
        Files.createDirectories(path);
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw new IOException("Указана небезопасная папка модов.");
    }

    static void preview(Path game, List<ModFile> files) throws IOException {
        Path mods = game.resolve("mods");
        if (Files.isSymbolicLink(mods)) throw new IOException("Недопустимая папка модов.");
        var proposed = read(game);
        proposed.values().removeIf(f -> Files.notExists(mods.resolve(f.name()), NOFOLLOW_LINKS));
        for (ModFile file : files) {
            var known = proposed.put(file.key(), file);
            if (known != null && !known.sha1().equals(file.sha1()))
                throw new IOException("Уже установлена другая версия «" + file.title() + "». Проверьте обновления.");
            Path target = mods.resolve(file.name());
            if (Files.exists(target, NOFOLLOW_LINKS) && !matches(target, file)) throw changed(file.name());
        }
        indexByKey(List.copyOf(proposed.values()));
        validateDependencies(proposed);
    }

    static void apply(Path game, List<ModFile> files, Map<String, ModFile> previous, FileSource downloader,
                      ProgressListener log) throws IOException, InterruptedException {
        Path state = game.resolve(DIRECTORY);
        Path mods = game.resolve("mods");
        ensureDirectory(mods);
        ensureDirectory(state);
        try (FileChannel channel = FileChannel.open(state.resolve("lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw locked();
            Index original = readIndex(state);
            var proposed = indexByKey(original.files);
            for (var it = proposed.values().iterator(); it.hasNext();) {
                var file = it.next();
                if (Files.notExists(mods.resolve(file.name()), NOFOLLOW_LINKS)) it.remove();
            }
            List<ModFile> added = new ArrayList<>(), removed = new ArrayList<>();
            for (var file : indexByKey(files).values()) {
                ModFile old = previous.get(file.key());
                var known = proposed.get(file.key());
                if (old != null) {
                    if (known != null && !known.sha1().equals(old.sha1()) || !matches(mods.resolve(old.name()), old))
                        throw changed(old.name());
                    removed.add(old);
                } else if (known != null && !known.sha1().equals(file.sha1())) {
                    throw new IOException("Другая версия «" + file.title() + "» уже установлена. Проверьте обновления.");
                }
                var target = mods.resolve(file.name());
                boolean replacing = old != null && old.name().equals(file.name());
                if (!replacing && Files.exists(target, NOFOLLOW_LINKS)) {
                    if (old != null || !matches(target, file)) throw changed(file.name());
                    if (known == null) {
                        for (var entry : proposed.values()) {
                            if (!entry.key().equals(file.key()) && file.sha1().equals(entry.sha1()))
                                throw new IOException("Этот файл уже установлен как " + entry.name() + ".");
                        }
                    }
                } else {
                    added.add(file);
                }
                proposed.put(file.key(), file.local(file.name()));
            }
            if (previous.size() != removed.size()) throw new IOException("Состав обновления изменился.");
            validateDependencies(proposed);
            var next = List.copyOf(proposed.values());
            indexByKey(next);
            if (added.isEmpty() && removed.isEmpty() && original.files.equals(next)) return;
            checkDuplicates(mods, added, removed);
            Path stage = Files.createTempDirectory(state, "change-");
            boolean keep = false;
            try {
                for (ModFile file : added) {
                    checkInterrupted();
                    if (log != null) log.info("Мод " + file.title() + " · " + file.name());
                    Path part = stage.resolve(file.name() + ".part");
                    downloader.get(file.uri(), part, file.size());
                    if (!matches(part, file)) throw new IOException("Не прошла проверка файла " + file.name());
                }
                checkLoaderIds(mods, stage, added, removed);
                var local = added.stream().map(f -> f.local(f.name())).toList();
                var change = new Change(removed, local, original);
                boolean update = !removed.isEmpty();
                if (update) writeJson(stage.resolve("change.json"), change);
                var index = new Index(next, update ? stage.getFileName().toString() : original.backup);
                writeJson(stage.resolve(INDEX), index);
                checkInterrupted();
                keep = true;
                publish(state, mods, stage, change, stage);
                keep = update;
            } finally {
                if (!keep) clean(stage);
            }
        } catch (OverlappingFileLockException busy) { throw locked(); }
    }

    private static void checkDuplicates(Path mods, List<ModFile> added, List<ModFile> removed) throws IOException {
        Set<String> replacing = new HashSet<>();
        for (var old : removed) replacing.add(old.name());
        try (var entries = Files.list(mods)) {
            for (var path : entries.toList()) {
                String name = path.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".jar") || replacing.contains(name)) continue;
                for (var file : added) {
                    if (matches(path, file)) throw new IOException("Этот файл уже установлен как " + name + ".");
                }
            }
        }
    }

    // Two storefronts can ship different versions of the same mod. Compare the loader's identifier
    // without loading any classes, and only inspect the small metadata entries needed for this check.
    private static void checkLoaderIds(Path mods, Path stage, List<ModFile> added, List<ModFile> removed)
            throws IOException, InterruptedException {
        var ids = new HashSet<String>();
        for (ModFile file : added) {
            String id = loaderId(stage.resolve(file.name() + ".part"));
            if (id != null && !ids.add(id)) throw new IOException("Повтор мода «" + id + "» в выбранных файлах.");
        }
        if (ids.isEmpty()) return;
        try (var entries = Files.list(mods)) {
            for (var path : entries.toList()) {
                checkInterrupted();
                String name = path.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".jar") || !Files.isRegularFile(path, NOFOLLOW_LINKS)
                        || removed.stream().anyMatch(old -> old.name().equals(name))) continue;
                String id = loaderId(path);
                if (id != null && ids.contains(id)) throw new IOException("Мод «" + id + "» уже установлен в " + name + ".");
            }
        }
    }

    private static String loaderId(Path jar) throws IOException {
        try (var zip = new ZipFile(jar.toFile())) {
            for (String name : List.of("fabric.mod.json", "META-INF/mods.toml")) {
                var entry = zip.getEntry(name);
                if (entry == null || entry.getSize() > 131072) continue;
                try (var stream = zip.getInputStream(entry)) {
                    byte[] data = stream.readNBytes(131073);
                    if (data.length > 131072) continue;
                    String text = new String(data, StandardCharsets.UTF_8);
                    if (name.endsWith(".json")) {
                        var json = com.google.gson.JsonParser.parseString(text);
                        if (json.isJsonObject()) {
                            var id = json.getAsJsonObject().get("id");
                            if (id != null && id.isJsonPrimitive()) return id.getAsString();
                        }
                    } else {
                        var match = FORGE_ID.matcher(text);
                        if (match.find()) return match.group(1);
                    }
                }
            }
        } catch (ZipException | com.google.gson.JsonParseException ignored) {
            // Unknown file layout. Continue to rely on the file hashes and exact project identity.
        }
        return null;
    }

    private static void writeJson(Path file, Object data) throws IOException {
        Json.write(file, Json.GSON.toJsonTree(data));
        if (Files.size(file) > 4_194_304) throw new IOException("Слишком большой манифест сборки.");
    }

    // Only the short publish phase changes the active mods directory. Moves never replace an existing JAR.
    private static void publish(Path state, Path mods, Path stage, Change change, Path source) throws IOException {
        List<ModFile> removed = new ArrayList<>(), installed = new ArrayList<>();
        try {
            for (var old : change.removed) {
                Path target = mods.resolve(old.name());
                if (!matches(target, old)) throw changed(old.name());
                Files.move(target, stage.resolve(old.name()));
                removed.add(old);
            }
            for (var file : change.added) {
                Path item = source.resolve(file.name() + (stage.equals(source) ? ".part" : ""));
                if (!matches(item, file)) throw changed(file.name());
                Files.move(item, mods.resolve(file.name()));
                installed.add(file);
            }
            Files.move(stage.resolve(INDEX), state.resolve(INDEX), ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            for (var file : installed) {
                try {
                    Path target = mods.resolve(file.name());
                    if (!matches(target, file)) throw changed(file.name());
                    Files.move(target, source.resolve(file.name() + (stage.equals(source) ? ".part" : "")));
                } catch (IOException e) { failure.addSuppressed(e); }
            }
            for (var old : removed) {
                try { Files.move(stage.resolve(old.name()), mods.resolve(old.name())); }
                catch (IOException e) { failure.addSuppressed(e); }
            }
            if (failure.getSuppressed().length == 0) clean(stage);
            throw failure;
        }
    }

    static boolean canRollback(Path game) {
        try {
            Path state = game.resolve(DIRECTORY);
            String directory = readIndex(state).backup;
            return !directory.isBlank() && Files.isDirectory(state.resolve(directory), NOFOLLOW_LINKS)
                    && Files.isRegularFile(state.resolve(directory).resolve("change.json"), NOFOLLOW_LINKS);
        } catch (IOException e) { return false; }
    }

    static void rollback(Path game) throws IOException {
        Path mods = game.resolve("mods"), state = game.resolve(DIRECTORY);
        if (!Files.isDirectory(mods, NOFOLLOW_LINKS) || !canRollback(game)) throw new IOException("Нет резервной копии.");
        try (var channel = FileChannel.open(state.resolve("lock"), WRITE, NOFOLLOW_LINKS); var lock = channel.tryLock()) {
            if (lock == null) throw locked();
            var index = readIndex(state);
            Path backup = state.resolve(index.backup);
            if (index.backup.isBlank() || !Files.isDirectory(backup, NOFOLLOW_LINKS)) throw new IOException("Нет копии.");
            Change change = read(backup.resolve("change.json"), Change.class);
            validate(change.previous);
            var proposed = indexByKey(index.files);
            var before = indexByKey(change.previous.files);
            for (var file : indexByKey(change.added).values()) {
                if (!file.equals(proposed.remove(file.key()))) throw changed(file.name());
            }
            for (var old : indexByKey(change.removed).values()) {
                if (!matches(backup.resolve(old.name()), old)) throw changed(old.name());
                if (before.containsKey(old.key())) proposed.put(old.key(), before.get(old.key()));
            }
            validateDependencies(proposed);
            Index next = new Index(List.copyOf(proposed.values()), change.previous.backup);
            validate(next);
            Path stage = Files.createTempDirectory(state, "undo-");
            writeJson(stage.resolve(INDEX), next);
            publish(state, mods, stage, new Change(change.added, change.removed, index), backup);
            clean(stage);
            try {
                Files.deleteIfExists(backup.resolve("change.json"));
                Files.deleteIfExists(backup);
            } catch (IOException ignored) {
                // Leave any user-created files in the former backup directory untouched.
            }
        } catch (OverlappingFileLockException busy) { throw locked(); }
    }

    private static void clean(Path stage) {
        try (var paths = Files.list(stage)) {
            for (var path : paths.toList()) Files.deleteIfExists(path);
            Files.deleteIfExists(stage);
        } catch (IOException ignored) {
            // A locked temporary file must not cause a successfully published installation to be retried.
        }
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Установка отменена.");
    }

    private static IOException locked() { return new IOException("Другая операция уже меняет моды сборки."); }
    private static IOException changed(String name) { return new IOException("Файл изменился или занят: " + name); }
}

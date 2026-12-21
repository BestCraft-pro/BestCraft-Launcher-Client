package ru.minelab.launcher.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.minelab.launcher.minecraft.ModInstaller.ModFile;
import ru.minelab.launcher.minecraft.ModInstaller.ModPlan;
import ru.minelab.launcher.util.Json;
import ru.minelab.launcher.util.Sha1;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

public final class ModUpdates {
    public record Report(List<Update> updates, List<String> warnings) {}

    /** Keep the exact old file from the scan so a later confirmation cannot overwrite a changed installation. */
    public static final class Update {
        private final Path game;
        private final ModFile previous;
        private final ModPlan plan;

        private Update(Path game, ModFile previous, ModPlan plan) {
            this.game = game;
            this.previous = previous;
            this.plan = plan;
        }

        public String key() { return previous.key(); }
        public String title() { return plan.projectName(); }
        public String current() { return previous.version(); }
        public String target() { return plan.version(); }
        public String changelog() { return plan.changelog; }
        public ModPlan plan() { return plan; }
    }

    private final ModInstaller installer;
    private final ModCatalog catalog;
    private final Lookup lookup;

    @FunctionalInterface
    interface Lookup {
        JsonObject byHash(Set<String> hashes) throws IOException, InterruptedException;
    }

    public ModUpdates(ModInstaller installer) {
        this(installer, new ModCatalog(installer), ModUpdates::byHash);
    }

    ModUpdates(ModInstaller installer, ModCatalog catalog, Lookup lookup) {
        this.installer = installer;
        this.catalog = catalog;
        this.lookup = lookup;
    }

    public static Set<String> installed(Path gameDir) throws IOException {
        var mods = gameDir.resolve("mods");
        if (!Files.isDirectory(mods, NOFOLLOW_LINKS)) return Set.of();
        Set<String> keys = new HashSet<>();
        for (ModFile file : ModStore.read(gameDir).values()) {
            if (ModStore.matches(mods.resolve(file.name()), file)) keys.add(file.key());
        }
        return Set.copyOf(keys);
    }

    public Report check(Path gameDir, String minecraft, LoaderType loader) throws IOException, InterruptedException {
        return check(gameDir, minecraft, loader, true);
    }

    public Report check(Path gameDir, String minecraft, LoaderType loader, boolean identifyManual)
            throws IOException, InterruptedException {
        Path mods = gameDir.resolve("mods");
        if (!loader.supportsMods() || !Files.isDirectory(mods, NOFOLLOW_LINKS)) return new Report(List.of(), List.of());
        var warnings = new ArrayList<String>();
        var candidates = new ArrayList<Update>();
        var files = ModStore.read(gameDir);
        Set<String> tracked = new HashSet<>();
        for (var it = files.values().iterator(); it.hasNext();) {
            var file = it.next();
            tracked.add(file.name().toLowerCase(Locale.ROOT));
            if (!ModStore.matches(mods.resolve(file.name()), file)) {
                it.remove();
                warnings.add("Файл изменён или отсутствует, пропущен " + file.name());
            }
        }
        if (identifyManual) {
            try { identify(mods, files, tracked, warnings); }
            catch (IOException | RuntimeException e) { warnings.add("Не удалось распознать часть локальных модов."); }
        }
        for (ModFile current : files.values()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                ModPlan plan = catalog.resolve(current.source(), current.projectId(), minecraft, loader);
                var target = plan.files.getLast();
                if (!target.key().equals(current.key()) || target.sha1().equals(current.sha1())
                        || target.versionId().equals(current.versionId()) || !target.stable()
                        || !isNewer(target, current)) continue;
                var proposed = new LinkedHashMap<>(files);
                for (ModFile file : plan.files) {
                    if (!file.stable() && !files.containsKey(file.key()))
                        throw new IOException("Проверьте канал выпуска зависимости «" + file.title() + "».");
                    var existing = proposed.put(file.key(), file);
                    if (existing != null && !file.key().equals(current.key()) && !existing.sha1().equals(file.sha1()))
                        throw new IOException("Сначала обновите зависимость «" + file.title() + "».");
                }
                ModStore.validateDependencies(proposed);
                candidates.add(new Update(gameDir.toAbsolutePath().normalize(), current, plan));
            } catch (IOException | RuntimeException e) {
                warnings.add("Пропущен мод «" + current.title() + "»" + (e instanceof IOException
                        && e.getMessage() != null && e.getMessage().startsWith("Сначала обновите") ? ". " + e.getMessage()
                        : ". Проверьте доступность источника и совместимость."));
            }
        }
        return new Report(List.copyOf(candidates), List.copyOf(warnings));
    }

    private static boolean isNewer(ModFile proposed, ModFile previous) {
        try { return Instant.parse(proposed.published()).isAfter(Instant.parse(previous.published())); }
        catch (DateTimeParseException e) { return false; }
    }

    // Only the hashes leave this computer. Ambiguous files and non-primary assets remain unmanaged.
    private void identify(Path mods, Map<String, ModFile> files, Set<String> tracked, List<String> warnings)
            throws IOException, InterruptedException {
        var names = new LinkedHashMap<String, String>();
        Set<String> ignored = new HashSet<>();
        try (var listing = Files.list(mods)) {
            for (var path : listing.toList()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                String name = path.getFileName().toString();
                if (tracked.contains(name.toLowerCase(Locale.ROOT)) || !Files.isRegularFile(path, NOFOLLOW_LINKS)
                        || !name.toLowerCase(Locale.ROOT).endsWith(".jar") || Files.size(path) > 1_073_741_824L) continue;
                String hash = Sha1.hex(path);
                if (names.putIfAbsent(hash, name) != null) ignored.add(hash);
            }
        }
        var unique = new LinkedHashMap<String, ModFile>();
        Set<String> ambiguous = new HashSet<>();
        List<String> hashes = new ArrayList<>(names.keySet());
        for (int i = 0; i < hashes.size(); i += 100) {
            var batch = Set.copyOf(hashes.subList(i, Math.min(i + 100, hashes.size())));
            var versions = lookup.byHash(batch);
            for (var hash : batch) {
                if (!versions.has(hash)) continue;
                var name = names.get(hash);
                try {
                    ModInstaller.validateName(name);
                    var file = ModInstaller.modrinthFile(versions.getAsJsonObject(hash), name);
                    if (!file.sha1().equals(hash) || !ModStore.matches(mods.resolve(name), file)) continue;
                    if (ignored.contains(hash) || files.containsKey(file.key())
                            || unique.putIfAbsent(file.key(), file.local(name)) != null) ambiguous.add(file.key());
                } catch (IOException | RuntimeException unsupported) {
                    warnings.add("Неподдерживаемый мод " + name);
                }
            }
        }
        files.putAll(unique);
        for (var key : ambiguous) files.remove(key);
        if (!ambiguous.isEmpty()) warnings.add("Моды с несколькими копиями пропущены.");
    }

    private static JsonObject byHash(Set<String> hashes) throws IOException, InterruptedException {
        byte[] body = Json.GSON.toJson(Map.of("hashes", hashes, "algorithm", "sha1")).getBytes(StandardCharsets.UTF_8);
        var data = ModCatalog.fetch(ModInstaller.API + "/version_files", null, body, 8_388_608);
        return JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    public void apply(Path gameDir, List<Update> selected, ProgressListener log) throws IOException, InterruptedException {
        if (selected.isEmpty()) return;
        Map<String, ModFile> files = new LinkedHashMap<>(), previous = new LinkedHashMap<>();
        for (var update : selected) {
            if (!gameDir.toAbsolutePath().normalize().equals(update.game))
                throw new IOException("Сборка изменилась. Проверьте обновления заново.");
            previous.put(update.key(), update.previous);
            for (ModFile file : update.plan.files) {
                ModFile existing = files.putIfAbsent(file.key(), file);
                if (existing != null && !existing.versionId().equals(file.versionId()))
                    throw new IOException("Для «" + file.title() + "» требуются разные версии.");
            }
        }
        installer.update(gameDir, List.copyOf(files.values()), previous, log);
    }

    public static boolean canRollback(Path gameDir) { return ModStore.canRollback(gameDir); }
    public static void rollback(Path gameDir) throws IOException { ModStore.rollback(gameDir); }
}

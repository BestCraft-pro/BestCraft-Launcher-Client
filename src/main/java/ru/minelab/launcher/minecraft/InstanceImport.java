package ru.minelab.launcher.minecraft;

import com.google.gson.JsonParser;
import net.kyori.adventure.nbt.BinaryTagIO;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Json;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.FileVisitResult.*;

/** Imports data only. Private launcher metadata, scripts and game binaries are never cloned. */
public final class InstanceImport {
    private static final Set<String> PROFILE_DIRS = Set.of("mods", "resourcepacks", "shaderpacks", "config");
    private static final Set<String> WORLD_DIRS = Set.of("region", "entities", "poi", "data", "playerdata",
            "advancements", "stats", "dimensions", "datapacks", "DIM-1", "DIM1", "generated", "serverconfig");
    private static final String UNKNOWN = "Не определена";
    private static final Pattern RELEASE = Pattern.compile("(?<![.0-9])(?:1|26)\\.\\d+(?:\\.\\d+)?(?![.0-9])");
    private static final Pattern PRIVATE = Pattern.compile("(?i)token|password|secret|api[-_ ]?key|session|auth|credential|cookie|bearer|private.key|access.key");
    private InstanceImport() {}

    public record World(String name, Path relativePath, String version, long modified, long bytes) {}
    public record Profile(Path sourceRoot, Path gameDirectory, String version, String loader,
                          List<World> worlds, long bytes, List<String> warnings) {}
    public enum Duplicate { FAIL, SKIP, COPY }
    public record Request(Profile profile, List<Path> worlds, boolean full, String targetId,
                          String name, Duplicate duplicate) {
        public Request { worlds = List.copyOf(worlds); }
    }
    public record Result(String id, int copied, List<String> skipped) {}
    private record Version(String name, String loader) {}

    public static Path defaultFolder() {
        var home = Path.of(System.getProperty("user.home"));
        var os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (os.startsWith("mac")) return home.resolve("Library/Application Support/minecraft");
        if (os.startsWith("windows")) return Path.of(System.getenv().getOrDefault("APPDATA",
                home.resolve("AppData/Roaming").toString())).resolve(".minecraft");
        return home.resolve(".minecraft");
    }

    public static Profile inspect(Path selected) throws IOException {
        if (!Files.isDirectory(selected, NOFOLLOW_LINKS)) throw new IOException("Выберите папку игры или профиля.");
        Path root = selected.toRealPath();
        Path game = root;
        for (String folder : List.of(".minecraft", "minecraft")) {
            if (Files.isDirectory(root.resolve(folder), NOFOLLOW_LINKS)) { game = root.resolve(folder); break; }
        }
        Path saves = game.resolve("saves");
        Path source = game;
        if (!Files.isDirectory(saves, NOFOLLOW_LINKS) && !Files.isDirectory(game.resolve("versions"), NOFOLLOW_LINKS)
                && PROFILE_DIRS.stream().noneMatch(n -> Files.isDirectory(source.resolve(n), NOFOLLOW_LINKS)))
            throw new IOException("Выберите .minecraft или папку одной сборки Prism или MultiMC.");
        Version version = version(root, game);
        var warnings = new ArrayList<String>();
        var worlds = new ArrayList<World>();
        if (Files.isDirectory(saves, NOFOLLOW_LINKS)) {
            try (var entries = Files.list(saves)) {
                for (Path dir : entries.sorted().toList()) {
                    if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) continue;
                    Path level = dir.resolve("level.dat");
                    if (!Files.isRegularFile(level, NOFOLLOW_LINKS)) continue;
                    String name = dir.getFileName().toString();
                    String mc = version.name();
                    try (var input = new DataInputStream(new GZIPInputStream(Files.newInputStream(level, NOFOLLOW_LINKS)))) {
                        var data = BinaryTagIO.reader(8_388_608).read((DataInput) input).getCompound("Data");
                        name = data.getString("LevelName", name);
                        mc = data.getCompound("Version").getString("Name", mc);
                    } catch (IOException | RuntimeException unreadable) {
                        warnings.add("Не удалось проверить level.dat в " + dir.getFileName());
                    }
                    worlds.add(new World(name, game.relativize(dir), mc, Files.getLastModifiedTime(level, NOFOLLOW_LINKS).toMillis(),
                            measure(dir, true, warnings)));
                }
            }
        }
        long bytes = measure(game, false, warnings);
        for (var world : worlds) bytes = Math.addExact(bytes, world.bytes());
        return new Profile(root, game, version.name, version.loader, List.copyOf(worlds), bytes, List.copyOf(warnings));
    }

    private static Version version(Path root, Path game) {
        Path pack = root.resolve("mmc-pack.json");
        try {
            if (Files.isRegularFile(pack, NOFOLLOW_LINKS) && Files.size(pack) < 1_048_576) {
                var components = JsonParser.parseString(Files.readString(pack)).getAsJsonObject().getAsJsonArray("components");
                String version = UNKNOWN, loader = "Vanilla";
                for (var element : components) {
                    var item = element.getAsJsonObject();
                    switch (Json.string(item, "uid", "")) {
                        case "net.minecraft" -> version = Json.string(item, "version", UNKNOWN);
                        case "net.fabricmc.fabric-loader" -> loader = "fabric";
                        case "net.minecraftforge" -> loader = "forge";
                        case "org.quiltmc.quilt-loader" -> loader = "quilt";
                        case "net.neoforged" -> loader = "neoforge";
                    }
                }
                return new Version(version, loader);
            }
            if (Files.isDirectory(game.resolve("versions"), NOFOLLOW_LINKS)) {
                try (var dirs = Files.list(game.resolve("versions"))) {
                    var names = dirs.filter(p -> Files.isDirectory(p, NOFOLLOW_LINKS)).limit(2).toList();
                    if (names.size() == 1) {
                        String id = names.getFirst().getFileName().toString();
                        for (var loader : List.of("neoforge", "forge", "fabric", "quilt"))
                            if (id.toLowerCase(Locale.ROOT).contains(loader)) return new Version(id, loader);
                        return new Version(id, "Vanilla");
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) { /* Do not guess from a broken manifest. */ }
        return new Version(UNKNOWN, Files.isDirectory(game.resolve("mods"), NOFOLLOW_LINKS) ? "Не определён" : "Vanilla");
    }

    public static long available(Path target) throws IOException {
        Path existing = target.toAbsolutePath();
        while (existing != null && Files.notExists(existing, NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new IOException("Папка назначения недоступна.");
        return Files.getFileStore(existing).getUsableSpace();
    }

    public static long required(Request request) {
        var p = request.profile;
        long bytes = request.full ? p.bytes : 0;
        for (World world : p.worlds) {
            if (request.full && !request.worlds.contains(world.relativePath)) bytes -= world.bytes;
            if (!request.full && request.worlds.contains(world.relativePath)) bytes += world.bytes;
        }
        return bytes;
    }

    public static String importWorlds(Path dir, LauncherConfig config, String id, String name,
                                      Profile profile, List<Path> worlds) throws Exception {
        return execute(dir, config, new Request(profile, worlds, false, id, name, Duplicate.FAIL), s -> {}).id;
    }

    public static String importProfile(Path dir, LauncherConfig config, String name, Profile profile) throws Exception {
        var paths = profile.worlds.stream().map(World::relativePath).toList();
        return execute(dir, config, new Request(profile, paths, true, null, name, Duplicate.FAIL), s -> {}).id;
    }

    public static Result execute(Path configDir, LauncherConfig config, Request request, Consumer<String> progress)
            throws Exception {
        if (!request.full && request.worlds.isEmpty()) throw new IOException("Выберите хотя бы один мир.");
        if (request.full && request.targetId != null) throw new IOException("Для сборки нужна отдельная папка.");
        var game = request.profile.gameDirectory;
        if (!game.toRealPath().equals(game) || !game.startsWith(request.profile.sourceRoot))
            throw new IOException("Исходная папка изменилась.");
        if (request.targetId != null) {
            var target = config.gameDirectory(request.targetId);
            checkDestination(game, target);
            return GameSession.exclusive(target, () -> transfer(request, target, request.targetId, progress));
        }
        Path[] owned = new Path[1];
        Result[] result = new Result[1];
        try {
            ConfigStore.updateInstances(configDir, config, c -> {
                try {
                    String id = c.createInstance(request.name);
                    Path target = c.gameDirectory(id);
                    checkDestination(game, target);
                    Path instances = target.getParent().getParent();
                    Files.createDirectories(instances);
                    if (!Files.isDirectory(instances, NOFOLLOW_LINKS)) throw new IOException("Проверьте папку сборок.");
                    owned[0] = Files.createDirectory(target.getParent());
                    Files.createDirectory(target);
                    result[0] = transfer(request, target, id, progress);
                    c.selectInstance(id);
                    var profile = request.profile;
                    String version = profile.version;
                    if (!request.full && request.worlds.size() == 1)
                        version = profile.worlds.stream().filter(w -> request.worlds.contains(w.relativePath))
                                .findFirst().orElseThrow().version;
                    var match = RELEASE.matcher(version);
                    c.activeSettings().selectedMinecraftVersion = match.find() ? match.group() : "";
                    c.activeSettings().selectedLoaderType = switch (profile.loader) {
                        case "fabric" -> "FABRIC";
                        case "forge" -> "FORGE";
                        default -> "VANILLA";
                    };
                } catch (IOException failure) { throw new UncheckedIOException(failure); }
            });
            return result[0];
        } catch (Exception failure) {
            if (owned[0] != null) cleanup(owned[0]);
            if (failure instanceof UncheckedIOException io) throw io.getCause();
            throw failure;
        }
    }

    private static void checkDestination(Path game, Path target) throws IOException {
        Path path = target.toAbsolutePath().normalize();
        Path ancestor = path;
        while (ancestor != null && Files.notExists(ancestor, NOFOLLOW_LINKS)) ancestor = ancestor.getParent();
        if (ancestor == null || ancestor.toRealPath().resolve(ancestor.relativize(path)).startsWith(game))
            throw new IOException("Папка назначения должна быть вне исходной установки.");
    }

    private static Result transfer(Request request, Path target, String id, Consumer<String> progress) throws IOException {
        var profile = request.profile;
        if (required(request) > available(target)) throw new IOException("Недостаточно места для импорта.");
        Path saves = target.resolve("saves");
        Files.createDirectories(saves);
        if (!Files.isDirectory(saves, NOFOLLOW_LINKS)) throw new IOException("Проверьте папку сохранений.");
        List<Path> created = new ArrayList<>();
        List<String> skipped = new ArrayList<>(profile.warnings);
        try {
            if (request.full) walk(profile.gameDirectory, false, target, null, progress);
            for (Path relative : request.worlds) {
                if (relative.isAbsolute() || relative.getNameCount() != 2 || !relative.startsWith("saves")
                        || !relative.normalize().equals(relative)
                        || profile.worlds.stream().noneMatch(w -> w.relativePath.equals(relative)))
                    throw new IOException("Некорректный путь к миру.");
                Path source = profile.gameDirectory.resolve(relative);
                if (!source.toRealPath().equals(source) || !Files.isRegularFile(source.resolve("level.dat"), NOFOLLOW_LINKS))
                    throw new IOException("Папка мира изменилась. Выберите её снова.");
                Path out = saves.resolve(relative.getFileName());
                if (Files.exists(out, NOFOLLOW_LINKS)) {
                    if (request.duplicate == Duplicate.FAIL) throw new IOException("Уже есть мир " + out.getFileName());
                    if (request.duplicate == Duplicate.SKIP) { skipped.add("Уже есть " + out.getFileName()); continue; }
                    int i = 1;
                    do { out = saves.resolve(relative.getFileName() + " (" + i++ + ")"); }
                    while (Files.exists(out, NOFOLLOW_LINKS));
                }
                Path temp = Files.createTempDirectory(saves, ".import-");
                try {
                    copyClosedWorld(source, temp, progress);
                    Files.move(temp, out);
                    created.add(out);
                } finally { cleanup(temp); }
            }
            return new Result(id, created.size(), List.copyOf(skipped));
        } catch (IOException | RuntimeException failure) {
            created.forEach(InstanceImport::cleanup);
            throw failure;
        }
    }

    private static void copyClosedWorld(Path source, Path target, Consumer<String> progress) throws IOException {
        Path lock = source.resolve("session.lock");
        if (Files.notExists(lock, NOFOLLOW_LINKS)) {
            walk(source, true, target, null, progress);
            if (Files.exists(lock, NOFOLLOW_LINKS)) throw new IOException("Мир открыли во время импорта.");
            return;
        }
        if (!Files.isRegularFile(lock, NOFOLLOW_LINKS)) throw new IOException("Проверьте session.lock в папке мира.");
        try (var channel = FileChannel.open(lock, StandardOpenOption.READ, NOFOLLOW_LINKS);
             var shared = channel.tryLock(0, Long.MAX_VALUE, true)) {
            if (shared == null) throw new IOException("Закройте исходный мир перед импортом.");
            walk(source, true, target, null, progress);
        } catch (OverlappingFileLockException busy) {
            throw new IOException("Закройте исходный мир перед импортом.");
        }
    }

    private static long measure(Path source, boolean world, List<String> warnings) throws IOException {
        return walk(source, world, null, warnings, s -> {});
    }

    private static long walk(Path source, boolean world, Path target, List<String> warnings, Consumer<String> progress)
            throws IOException {
        long[] bytes = {0};
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Импорт отменён.");
                if (dir.equals(source)) return CONTINUE;
                Path rel = source.relativize(dir);
                if (!(world ? WORLD_DIRS : PROFILE_DIRS).contains(rel.getName(0).toString())) return SKIP_SUBTREE;
                return CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path rel = source.relativize(file);
                if (!attrs.isRegularFile() || !allowed(rel, file, world, attrs)) {
                    if (warnings != null && warnings.size() < 50 && rel.getNameCount() > 1)
                        warnings.add("Пропущено " + rel);
                    return CONTINUE;
                }
                bytes[0] = Math.addExact(bytes[0], attrs.size());
                if (target != null) {
                    progress.accept(rel.getFileName().toString());
                    Path out = target.resolve(rel);
                    Files.createDirectories(out.getParent());
                    try (var in = Files.newInputStream(file, NOFOLLOW_LINKS);
                         var stream = Files.newOutputStream(out, StandardOpenOption.CREATE_NEW)) {
                        byte[] buffer = new byte[65536];
                        for (int n; (n = in.read(buffer)) != -1;) {
                            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Импорт отменён.");
                            progress.accept(rel.getFileName().toString());
                            stream.write(buffer, 0, n);
                        }
                    }
                    if (Files.size(out) != attrs.size() || !Files.getLastModifiedTime(file, NOFOLLOW_LINKS).equals(attrs.lastModifiedTime()))
                        throw new IOException("Файл изменился во время копирования. Закройте игру и повторите.");
                }
                return CONTINUE;
            }
        });
        return bytes[0];
    }

    private static boolean allowed(Path rel, Path file, boolean world, BasicFileAttributes attrs) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String folder = rel.getName(0).toString();
        if (rel.getNameCount() == 1) return world
                ? Set.of("level.dat", "level.dat_old", "icon.png", "levelname.txt").contains(name) : name.equals("options.txt");
        if (PRIVATE.matcher(name).find()) return false;
        if (folder.equals("config") || folder.equals("serverconfig")) {
            if (!name.matches(".+\\.(json5?|toml|properties|cfg|ya?ml)") || attrs.size() > 1_048_576) return false;
            try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                return !PRIVATE.matcher(new String(input.readNBytes(1_048_577), java.nio.charset.StandardCharsets.UTF_8)).find();
            }
        }
        if (world) return name.matches(".+\\.(mca|mcr|mcc|dat|dat_old|json|nbt|png|txt|zip|mcmeta|mcfunction)");
        if (folder.equals("mods")) return rel.getNameCount() == 2 && name.endsWith(".jar");
        return name.matches(".+\\.(zip|png|json|mcmeta|ogg|lang|fsh|vsh|glsl|properties|txt)");
    }

    private static void cleanup(Path path) {
        if (path == null || !Files.exists(path, NOFOLLOW_LINKS)) return;
        try {
            Files.walkFileTree(path, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                    Files.deleteIfExists(dir);
                    return CONTINUE;
                }
            });
        } catch (IOException ignored) { /* Never follow a replacement link or modify the source. */ }
    }
}

package ru.minelab.launcher.minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small, reversible recommendations for recognized vanilla video options. */
public final class FpsProfile {
    private static final String BACKUP = ".bestcraft-fps-options.bak";
    private static final String STATE = ".bestcraft-fps-options.sha256";

    public record Recommendation(String key, String label, String current, String proposed, String tradeoff) {}

    private FpsProfile() {}

    public static List<Recommendation> inspect(Path gameDirectory, String version, LoaderType loader) throws IOException {
        Path mods = gameDirectory.resolve("mods");
        if (version == null || !version.matches("(?:1\\.[0-9]+(?:\\.[0-9]+)?|26\\.[0-9]+(?:\\.[0-9]+)?)")) return List.of();
        if (loader == null || Files.isDirectory(mods, LinkOption.NOFOLLOW_LINKS) && hasShaders(mods)) return List.of();
        Map<String, String> options = readOptions(gameDirectory.resolve("options.txt"));
        List<Recommendation> result = new ArrayList<>();
        add(result, options, "renderDistance", "Дальность прорисовки", "8", "Дальний ландшафт появится ближе.");
        add(result, options, "simulationDistance", "Дальность симуляции", "6", "Дальние существа и механизмы будут обновляться реже.");
        add(result, options, "particles", "Частицы", "1", "Некоторые частицы будут сокращены.");
        add(result, options, "clouds", "Облака", "false", "Облака исчезнут.");
        add(result, options, "entityDistanceScaling", "Дальность существ", "0.75", "Существа появятся ближе.");
        add(result, options, "biomeBlendRadius", "Смешивание биомов", "0", "Переходы цветов между биомами станут заметнее.");
        add(result, options, "mipmapLevels", "Детализация текстур вдали", "2", "Дальние текстуры могут выглядеть менее чётко.");
        add(result, options, "entityShadows", "Тени существ", "false", "Тени существ будут отключены.");
        return List.copyOf(result);
    }

    private static boolean hasShaders(Path mods) throws IOException {
        try (var files = Files.list(mods)) {
            return files.filter(Files::isRegularFile).map(path -> path.getFileName().toString().toLowerCase())
                    .anyMatch(name -> name.contains("iris") || name.contains("oculus"));
        }
    }

    public static void apply(Path gameDirectory, String version, LoaderType loader, List<Recommendation> selected)
            throws IOException {
        if (selected.isEmpty()) throw new IOException("Выберите хотя бы одну настройку.");
        Path options = gameDirectory.resolve("options.txt");
        Path backup = gameDirectory.resolve(BACKUP);
        Path state = gameDirectory.resolve(STATE);
        if (Files.exists(backup, LinkOption.NOFOLLOW_LINKS) || Files.exists(state, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Сначала отмените предыдущую оптимизацию.");
        List<Recommendation> allowed = inspect(gameDirectory, version, loader);
        if (!allowed.containsAll(selected)) throw new IOException("Настройки изменились. Обновите список рекомендаций.");
        String original = Files.readString(options);
        String changed = original;
        for (var item : selected) {
            var line = java.util.regex.Pattern.compile("(?m)^" + java.util.regex.Pattern.quote(item.key() + ":" + item.current()) + "$");
            var match = line.matcher(changed);
            if (!match.find()) throw new IOException("Настройка изменилась во время проверки.");
            changed = match.replaceFirst(item.key() + ":" + item.proposed());
        }
        byte[] bytes = changed.getBytes(StandardCharsets.UTF_8);
        boolean saved = false;
        try {
            Files.writeString(backup, original, java.nio.file.StandardOpenOption.CREATE_NEW);
            saved = true;
            Files.writeString(state, hash(bytes) + " " + hash(original.getBytes(StandardCharsets.UTF_8)),
                    StandardCharsets.US_ASCII, java.nio.file.StandardOpenOption.CREATE_NEW);
            try {
                if (!original.equals(Files.readString(options))) throw new IOException("Настройки изменились. Повторите проверку.");
                writeAtomically(options, bytes);
            } catch (IOException failure) {
                Files.deleteIfExists(state);
                throw failure;
            }
        } catch (IOException failure) {
            if (saved) Files.deleteIfExists(backup);
            throw failure;
        }
    }

    public static boolean canRollback(Path gameDirectory) {
        return Files.isRegularFile(gameDirectory.resolve(BACKUP), LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(gameDirectory.resolve(STATE), LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(gameDirectory.resolve(STATE));
    }

    /** Preserve both files without touching the player's current options. */
    public static Path archive(Path game) throws IOException {
        if (!canRollback(game)) throw new IOException("Резервная копия настроек недоступна.");
        Path archive = Files.createTempDirectory(game, "fps-backup-");
        Path saved = archive.resolve("options.txt");
        Files.move(game.resolve(BACKUP), saved);
        try {
            Files.move(game.resolve(STATE), archive.resolve("options.sha256"));
        } catch (IOException failure) {
            Files.move(saved, game.resolve(BACKUP));
            throw failure;
        }
        return saved;
    }

    public static void rollback(Path gameDirectory) throws IOException {
        Path options = gameDirectory.resolve("options.txt");
        Path backup = gameDirectory.resolve(BACKUP);
        if (!canRollback(gameDirectory) || Files.isSymbolicLink(options) || Files.isSymbolicLink(backup)) throw new IOException("Резервная копия настроек недоступна.");
        if (!Files.isRegularFile(options, LinkOption.NOFOLLOW_LINKS) || Files.size(options) > 2_000_000
                || Files.size(backup) > 2_000_000 || Files.size(gameDirectory.resolve(STATE)) > 130)
            throw new IOException("Не удалось проверить сохранённые настройки.");
        String expected = Files.readString(gameDirectory.resolve(STATE), StandardCharsets.US_ASCII).strip();
        byte[] saved = Files.readAllBytes(backup);
        if (!expected.equals(hash(Files.readAllBytes(options)) + " " + hash(saved))) throw new IOException("Настройки изменились после оптимизации. Откат отменён, чтобы сохранить ваши изменения.");
        writeAtomically(options, saved);
        Files.delete(backup);
        Files.delete(gameDirectory.resolve(STATE));
    }

    private static Map<String, String> readOptions(Path path) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return result;
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 2_000_000) throw new IOException("Файл options.txt недоступен или слишком большой.");
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            int colon = line.indexOf(':');
            if (colon > 0 && result.put(line.substring(0, colon), line.substring(colon + 1)) != null)
                throw new IOException("В options.txt повторяется параметр. Сначала сохраните настройки в игре.");
        }
        return result;
    }

    private static void add(List<Recommendation> result, Map<String, String> options, String key, String title,
                            String proposed, String tradeoff) {
        String current = options.get(key);
        if (current == null || current.equals(proposed)) return;
        boolean improves = switch (key) {
            case "particles" -> current.equals("0");
            case "clouds", "entityShadows" -> current.equals("true");
            case "entityDistanceScaling" -> current.matches("[0-9]{1,2}(?:[.][0-9]{1,9})?")
                    && Double.parseDouble(current) > Double.parseDouble(proposed);
            default -> current.matches("[0-9]{1,5}") && Integer.parseInt(current) > Integer.parseInt(proposed);
        };
        if (improves) result.add(new Recommendation(key, title, current, proposed, tradeoff));
    }

    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static void writeAtomically(Path target, byte[] bytes) throws IOException {
        Path temp = Files.createTempFile(target.toAbsolutePath().getParent(), ".bestcraft-options-", ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
}

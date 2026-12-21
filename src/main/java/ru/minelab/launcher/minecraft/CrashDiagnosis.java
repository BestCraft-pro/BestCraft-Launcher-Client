package ru.minelab.launcher.minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A concise, offline explanation for a failed Minecraft launch. Never uploads log contents. */
public record CrashDiagnosis(String title, String advice, String details, Action action) {
    private static final long MAX_BYTES = 192 * 1024;
    private static final Pattern NAMED_MOD = Pattern.compile(
            "(?i)(?:mod(?:ification)?\\s+|mod\\s*[\\[({]|\\b)([a-z][a-z0-9 _.-]{1,39}\\.jar)(?:\\b|$)");
    private static final Pattern VERSION = Pattern.compile("(?i)(?:minecraft\\s+|version[ :=]+)(1\\.[0-9]+(?:\\.[0-9]+)?|[0-9]{2}\\.[0-9]+(?:\\.[0-9]+)?)");

    public enum Action { JAVA, MODS, FOLDER, ROLLBACK, NONE }

    public static CrashDiagnosis analyze(Path gameDir, Path processLog, long startedAtMillis, int exitCode) {
        List<String> recent = new ArrayList<>();
        addFile(recent, processLog, startedAtMillis, false);
        Path base = gameDir.toAbsolutePath().normalize();
        Path latest = base.resolve("logs/latest.log");
        addFile(recent, latest, startedAtMillis, true);
        Path reports = base.resolve("crash-reports");
        try {
            if (Files.isDirectory(reports, LinkOption.NOFOLLOW_LINKS)) {
                try (var files = Files.list(reports)) {
                    files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                            .filter(p -> p.getFileName().toString().matches("crash-[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}\\.[0-9]{2}\\.[0-9]{2}.*\\.txt"))
                            .sorted((a,b) -> Long.compare(modified(b), modified(a)))
                            .limit(2).forEach(p -> addFile(recent, p, startedAtMillis, true));
                }
            }
        } catch (IOException ignored) {
            // A missing report directory is normal.
        }
        String evidence = recent.stream().flatMap(String::lines)
                .filter(line -> !line.toUpperCase(Locale.ROOT).contains("[CHAT]"))
                .collect(java.util.stream.Collectors.joining("\n"));
        CrashDiagnosis result = classify(evidence);
        if (result != null) return new CrashDiagnosis(result.title(), result.advice(),
                "Код выхода: " + exitCode + "\n" + result.details(), result.action());
        return new CrashDiagnosis(exitCode == 0 ? "Игра закрылась" : "Minecraft завершился с ошибкой",
                "Откройте краткую диагностику. Если ошибка повторится, сохраните свою сборку и попробуйте запустить Minecraft ещё раз.",
                safeDetails(exitCode, evidence), Action.NONE);
    }

    public static CrashDiagnosis preparation(Throwable cause) {
        if (cause instanceof IOException && cause.getMessage() != null
                && cause.getMessage().startsWith("Сборка уже используется")) {
            return new CrashDiagnosis("Сборка уже используется", cause.getMessage(),
                    "Эта сборка занята в другом окне.", Action.NONE);
        }
        String text = cause == null ? "" : cause.getClass().getSimpleName() + ": " + cause.getMessage();
        CrashDiagnosis result = classify(text);
        if (result != null) return result;
        return new CrashDiagnosis("Не удалось подготовить сборку",
                "Проверьте сообщение выше. Если ошибка повторится, запустите ещё раз и откройте журнал диагностики.",
                "Ошибка произошла до запуска Minecraft.", Action.NONE);
    }

    private static CrashDiagnosis classify(String raw) {
        String text = raw.toLowerCase(Locale.ROOT);
        if (containsAny(text, "java.lang.outofmemoryerror", "java heap space", "gc overhead limit exceeded", "not enough memory", "insufficient memory"))
            return diagnosis("Не хватило памяти", "Закройте другие программы или увеличьте объём памяти в настройках сборки. Не выделяйте игре всю память компьютера.", raw, Action.JAVA);
        if (containsAny(text, "no space left on device", "not enough space", "insufficient disk space", "disk full"))
            return diagnosis("Не хватило места на диске", "Освободите место на диске игры и повторите запуск.", raw, Action.FOLDER);
        if (containsAny(text, "unsupportedclassversionerror", "compiled by a more recent version of the java runtime", "unsupported major.minor version") || text.matches("(?s).*class file version [0-9.]+ of the current runtime only recognizes class file versions up to [0-9.]+.*"))
            return diagnosis("Эта версия требует другую Java", "Выберите совместимую Java в параметрах сборки или нажмите «Авто».", raw, Action.JAVA);
        if (containsAny(text, "opengl error", "failed to create opengl", "glfw error", "could not create gl context", "graphics device lost", "vulkan error"))
            return diagnosis("Сбой графического драйвера", "Обновите драйвер видеокарты. Если включены экспериментальные графические настройки, верните стандартные настройки Minecraft.", raw, Action.NONE);
        if (containsAny(text, "duplicate mod", "duplicate mods", "duplicate mod id", "duplicate mod entry", "duplicate mod file", "already loaded as", "mod id is already registered"))
            return diagnosis("В сборке повторяется мод", "Проверьте папку mods выбранной сборки и оставьте одну совместимую версию каждого мода.", raw, Action.MODS);
        if (containsAny(text, "mixin apply failed", "mixinapplyerror", "mixintransformererror", "critical injection failure", "injectionerror"))
            return diagnosis("Моды несовместимы друг с другом или с этой версией Minecraft", "Проверьте совместимость версий модов. Отключайте моды по одному и сохраняйте копию мира перед проверкой.", raw, Action.MODS);
        if (containsAny(text, "missing mandatory dependencies", "missing required dependencies", "requires mod ", "requires mods ", "requires fabric api", "mod resolution failed", "incompatible mod set", "incompatible mods", "mod is not compatible", "depends on"))
            return diagnosis("В сборке не хватает мода или зависимости", "Откройте каталог модов, найдите названную зависимость и установите версию для этой сборки и загрузчика.", raw, Action.MODS);
        return null;
    }

    private static CrashDiagnosis diagnosis(String title, String advice, String raw, Action action) {
        String detail = safeDetails(-1, raw);
        Matcher mod = NAMED_MOD.matcher(raw);
        StringBuilder text = new StringBuilder(detail);
        if (mod.find() && !text.toString().contains("Мод:")) {
            text.append("\nМод: ").append(mod.group(1).replaceAll("[^A-Za-z0-9_. -]", "").strip());
        }
        Matcher version = VERSION.matcher(raw);
        if (version.find() && !text.toString().contains("Minecraft:")) text.append("\nMinecraft: ").append(version.group(1));
        return new CrashDiagnosis(title, advice, redact(text.toString()), action);
    }

    /** Keep only a tiny allowlist of generic facts for safe clipboard display. */
    private static String safeDetails(int code, String raw) {
        StringBuilder result = new StringBuilder();
        if (code >= 0) result.append("Код выхода: ").append(code);
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("outofmemory") || lower.contains("heap space")) append(result, "Проверка: нехватка памяти");
        if (lower.contains("no space left") || lower.contains("disk full")) append(result, "Проверка: нехватка места");
        if (lower.contains("unsupportedclassversion") || lower.contains("compiled by a more recent version of the java runtime") || lower.contains("unsupported major.minor version")) append(result, "Проверка: совместимость Java");
        if (lower.contains("duplicate mod")) append(result, "Проверка: повторяющийся мод");
        if (lower.contains("missing mandatory dependencies") || lower.contains("requires fabric api") || lower.contains("depends on")) append(result, "Проверка: зависимость мода");
        if (lower.contains("opengl") || lower.contains("glfw") || lower.contains("vulkan")) append(result, "Проверка: графическая подсистема");
        if (result.length() == 0) result.append("Причину не удалось определить по доступным данным.");
        return redact(result.toString());
    }

    private static void append(StringBuilder out, String line) { if (out.length() > 0) out.append('\n'); out.append(line); }

    public static String redact(String text) {
        if (text == null || text.isBlank()) return "";
        String value = text.replaceAll("(?i)(access[_ -]?token|refresh[_ -]?token|client[_ -]?secret|password|authorization|bearer|token)\\s*[:=]\\s*[^\\s,;]+", "$1=[скрыто]");
        value = value.replaceAll("(?i)https?://[^\\s]+", "[ссылка скрыта]");
        value = value.replaceAll("(?<![A-Za-z0-9])(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?(?![A-Za-z0-9])", "[адрес скрыт]");
        value = value.replaceAll("(?i)(?:[a-z]:\\\\|/Users/|/home/|/private/var/|/var/folders/)[^\\r\\n\\t ]+", "[путь скрыт]");
        value = value.replaceAll("(?i)\\b(?:BC-)[A-Z0-9-]{5,}\\b", "[приглашение скрыто]");
        value = value.replaceAll("(?im)^\\s*(?:at |caused by:|suppressed:).*?$", "");
        return value.replaceAll("(?m)^[ \\t]*\\r?\\n", "").strip();
    }

    private static void addFile(List<String> into, Path file, long start, boolean checkTime) {
        if (file == null) return;
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
            if (checkTime && modified(file) < start) return;
            long size = Files.size(file);
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                if (size > MAX_BYTES) input.skip(size - MAX_BYTES);
                byte[] bytes = input.readNBytes((int) MAX_BYTES);
                into.add(new String(bytes, StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
            // Partial or unavailable diagnostics must never block the game UI.
        }
    }

    private static long modified(Path file) {
        try { FileTime time = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS); return time.toMillis(); }
        catch (IOException ignored) { return 0; }
    }

    private static boolean containsAny(String text, String... values) {
        for (String value : values) if (text.contains(value)) return true;
        return false;
    }
}

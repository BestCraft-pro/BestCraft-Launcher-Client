package ru.minelab.launcher.minecraft;

import ru.minelab.launcher.auth.AuthSession;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class MinecraftProcessBuilder {
    private static final Set<String> CONNECTION_FLAGS = Set.of(
            "--server", "--port", "--quickPlaySingleplayer", "--quickPlayMultiplayer", "--quickPlayRealms");

    private final LauncherConfig config;
    private final OperatingSystem os = OperatingSystem.current();

    public MinecraftProcessBuilder(LauncherConfig config) {
        this.config = config;
    }

    public ProcessBuilder build(MinecraftInstallation installation, AuthSession session) {
        return build(installation, session, null);
    }

    public ProcessBuilder build(MinecraftInstallation installation, AuthSession session, LauncherConfig.Server target) {
        return build(installation, session, target, config.effectiveJavaPath());
    }

    public ProcessBuilder build(MinecraftInstallation installation, AuthSession session, LauncherConfig.Server target,
                                String javaPath) {
        if (installation.mainClass().isBlank()) {
            throw new IllegalStateException("Minecraft " + installation.minecraftVersion() + ": нет точки входа клиента.");
        }
        checkJavaVersion(installation, javaPath);
        Map<String, String> placeholders = placeholders(installation, session);
        List<String> command = new ArrayList<>();
        LauncherConfig.InstanceSettings settings = config.activeSettings();
        command.add(javaPath);
        command.add("-Xms" + settings.xms);
        command.add("-Xmx" + settings.xmx);

        List<String> jvmArgs = ArgumentResolver.jvmArguments(installation.launchProfile(), placeholders, os);
        addJvmArgsWithoutClasspath(command, jvmArgs);
        addClientLoggingArgument(installation, command);
        command.add("-cp");
        command.add(placeholders.get("classpath"));
        command.add(installation.mainClass());

        if (target != null) {
            placeholders.put("quickPlayMultiplayer", target.address());
        }
        Map<String, Boolean> features = target == null ? Map.of() : Map.of("is_quick_play_multiplayer", true);
        List<String> gameArgs = ArgumentResolver.gameArguments(installation.launchProfile(), placeholders, os, features);
        command.addAll(withoutConnections(gameArgs));
        if (target != null) {
            if (gameArgs.stream().anyMatch(arg -> "--quickPlayMultiplayer".equals(option(arg)))) {
                command.add("--quickPlayMultiplayer");
                command.add(target.address());
            } else {
                command.add("--server");
                command.add(target.host);
                command.add("--port");
                command.add(Integer.toString(target.port));
            }
        }

        ProcessBuilder processBuilder = new ProcessBuilder(command);
        processBuilder.environment().remove("BESTCRAFT_CURSEFORGE_API_KEY");
        processBuilder.directory(installation.gameDirectory().toFile());
        processBuilder.redirectErrorStream(true);
        processBuilder.environment().put("MAGICMC_LAUNCHED", "true");
        processBuilder.environment().remove("MAGICMC_SERVER");
        if (target != null) {
            processBuilder.environment().put("MAGICMC_SERVER", target.address());
        }
        return processBuilder;
    }

    private static List<String> withoutConnections(List<String> arguments) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            if (!CONNECTION_FLAGS.contains(option(argument))) {
                result.add(argument);
            } else if (!argument.contains("=") && i + 1 < arguments.size() && !arguments.get(i + 1).startsWith("--")) {
                i++;
            }
        }
        return result;
    }

    private static String option(String argument) {
        int separator = argument.indexOf('=');
        return separator < 0 ? argument : argument.substring(0, separator);
    }

    private static void checkJavaVersion(MinecraftInstallation installation, String javaPath) {
        var metadata = installation.launchProfile().getAsJsonObject("javaVersion");
        int required = metadata == null ? 0 : (int) Json.number(metadata, "majorVersion", 0);
        if (required <= 0) {
            return;
        }
        int selected = LocalJava.major(Path.of(javaPath));
        if (selected > 0 && selected < required) {
            throw new IllegalStateException("Minecraft " + installation.minecraftVersion()
                    + " требует Java " + required + ". Сейчас выбрана Java " + selected
                    + ". Выберите другую версию в настройках лаунчера.");
        }
    }

    private static void addClientLoggingArgument(MinecraftInstallation installation, List<String> command) {
        var metadata = MinecraftInstaller.loggingFile(installation.launchProfile());
        if (metadata == null) {
            return;
        }
        try {
            Path file = MinecraftInstaller.loggingPath(installation.assetsDirectory(), metadata);
            if (!Files.isRegularFile(file)) {
                throw new IOException("Файл отсутствует: " + file.getFileName());
            }
            command.add("-Dlog4j.configurationFile=" + file.toAbsolutePath().normalize());
        } catch (IOException e) {
            throw new IllegalStateException("Нет конфигурации журнала клиента Minecraft. Повторите загрузку версии.", e);
        }
    }

    private void addJvmArgsWithoutClasspath(List<String> command, List<String> jvmArgs) {
        boolean skipNext = false;
        for (String arg : jvmArgs) {
            if (skipNext) {
                skipNext = false;
                continue;
            }
            if ("-cp".equals(arg) || "-classpath".equals(arg)) {
                skipNext = true;
                continue;
            }
            if ("${classpath}".equals(arg) || arg.contains("${classpath}")) {
                continue;
            }
            command.add(arg);
        }
    }

    private Map<String, String> placeholders(MinecraftInstallation installation, AuthSession session) {
        Map<String, String> values = new LinkedHashMap<>();
        String uuid = normalizeUuid(session.uuid);
        String accessToken = session.accessToken == null ? "0" : session.accessToken;
        values.put("auth_player_name", session.username);
        values.put("auth_username", session.username);
        values.put("auth_session", session.online ? "token:" + accessToken + ":" + uuid : "-");
        values.put("version_name", installation.minecraftVersion() + "-" + installation.loaderType().name().toLowerCase(Locale.ROOT));
        values.put("game_directory", path(installation.gameDirectory()));
        values.put("assets_root", path(installation.assetsDirectory()));
        Path virtualAssets = installation.assetsDirectory().resolve("virtual").resolve(installation.assetIndex());
        values.put("game_assets", path(Files.isDirectory(virtualAssets) ? virtualAssets : installation.assetsDirectory()));
        values.put("assets_index_name", installation.assetIndex());
        values.put("auth_uuid", uuid);
        values.put("auth_access_token", accessToken);
        values.put("user_properties", "{}");
        values.put("profile_properties", "{}");
        values.put("clientid", "");
        values.put("auth_xuid", "");
        values.put("user_type", session.userType == null || session.userType.isBlank() ? "legacy" : session.userType);
        values.put("version_type", config.launcherName);
        values.put("natives_directory", path(installation.nativesDirectory()));
        values.put("launcher_name", config.launcherName);
        values.put("launcher_version", config.launcherVersion);
        values.put("library_directory", path(installation.librariesDirectory()));
        values.put("classpath_separator", os.classpathSeparator());
        values.put("classpath", classpath(installation.classpath()));
        return values;
    }

    private String classpath(List<Path> entries) {
        return String.join(os.classpathSeparator(), entries.stream().map(this::path).toList());
    }

    private String path(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    private String normalizeUuid(String value) {
        if (value == null || value.isBlank()) {
            return UUID.randomUUID().toString().replace("-", "");
        }
        return value.replace("-", "");
    }
}

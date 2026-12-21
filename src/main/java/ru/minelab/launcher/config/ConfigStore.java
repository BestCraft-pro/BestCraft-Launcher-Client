package ru.minelab.launcher.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.function.Consumer;

public final class ConfigStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String CONFIG_FILE = "config.json";

    private ConfigStore() {
    }

    public static Path defaultConfigDir() {
        return Path.of(System.getProperty("user.home"), ".magicmc-launcher");
    }

    public static synchronized LauncherConfig loadOrCreate(Path configDir) throws IOException {
        Path configPath = configDir.resolve(CONFIG_FILE);
        try (FileChannel channel = openLockChannel(configDir); var lock = channel.lock()) {
            String previous = readSnapshot(configPath);
            LauncherConfig config = previous == null ? null : GSON.fromJson(previous, LauncherConfig.class);
            if (config == null) {
                config = LauncherConfig.defaults();
            } else {
                config.applyDefaults();
            }
            persist(configPath, config, previous);
            return config;
        }
    }

    public static synchronized void save(Path configDir, LauncherConfig config) throws IOException {
        Path configPath = configDir.resolve(CONFIG_FILE);
        try (FileChannel channel = openLockChannel(configDir); var lock = channel.lock()) {
            String previous = readSnapshot(configPath);
            if (!Objects.equals(previous, config.savedSnapshot)) {
                throw new IOException("Настройки изменились в другом окне лаунчера. Перезапустите лаунчер и повторите действие.");
            }
            persist(configPath, config, previous);
        }
    }

    private static FileChannel openLockChannel(Path configDir) throws IOException {
        Files.createDirectories(configDir);
        // Keep this file in place so every process locks the same file, including across atomic config replacements.
        return FileChannel.open(configDir.resolve(".config.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    }

    private static String readSnapshot(Path configPath) throws IOException {
        try {
            return Files.readString(configPath, StandardCharsets.UTF_8);
        } catch (NoSuchFileException ex) {
            return null;
        }
    }

    private static void persist(Path configPath, LauncherConfig config, String previous) throws IOException {
        String updated = GSON.toJson(config);
        if (!updated.equals(previous)) {
            replaceAtomically(configPath, updated);
        }
        config.savedSnapshot = updated;
    }

    private static void replaceAtomically(Path configPath, String updated) throws IOException {
        Path temporaryPath = Files.createTempFile(configPath.toAbsolutePath().getParent(), ".config-", ".json");
        try {
            Files.writeString(temporaryPath, updated, StandardCharsets.UTF_8);
            Files.move(temporaryPath, configPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(temporaryPath);
            } catch (IOException cleanupError) {
                ex.addSuppressed(cleanupError);
            }
            throw ex;
        }
    }

    /** Saves changes to the instance list or selection and restores them if the update fails. */
    public static synchronized void updateInstances(Path configDir, LauncherConfig config,
                                                    Consumer<LauncherConfig> change) throws IOException {
        LauncherConfig.InstanceState previous = config.snapshotInstances();
        try {
            change.accept(config);
            save(configDir, config);
        } catch (IOException | RuntimeException ex) {
            config.restoreInstances(previous);
            throw ex;
        }
    }
}

package ru.minelab.launcher.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class LauncherConfig {
    private static final String DEFAULT_INSTANCE_ID = "default";
    private static final String DEFAULT_INSTANCE_NAME = "Основная";

    public enum HomeBackground { CABIN, WINTER_LAKE, CAMPFIRE, FIREPLACE }

    public String launcherName;
    public String launcherVersion;
    public boolean darkTheme;
    public boolean animations = true;
    public boolean pixelFont;
    public boolean nightCamp;
    public HomeBackground homeBackground = HomeBackground.CABIN;
    public List<Bookmark> favorites = List.of();
    public List<Bookmark> recentServers = List.of();
    public Server server;
    public Client client;
    // Preserve settings from legacy profiles without creating a password login configuration.
    public Auth auth;
    public Mods mods;
    transient String savedSnapshot;
    private InstanceState instances = new InstanceState();

    /** Saved profiles can predate the installed launcher. */
    public String buildVersion() {
        String version = LauncherConfig.class.getPackage().getImplementationVersion();
        return version == null ? launcherVersion : version;
    }

    public static LauncherConfig defaults() {
        LauncherConfig config = new LauncherConfig();
        config.launcherName = "BCLauncher";
        config.launcherVersion = "1.0.1-optifix";
        config.server = new Server();
        config.client = new Client();
        config.mods = new Mods();
        config.applyDefaults();
        return config;
    }

    public void applyDefaults() {
        if (launcherName == null || launcherName.isBlank() || "MagicMC Launcher".equals(launcherName)) {
            launcherName = "BCLauncher";
        }
        if (launcherVersion == null || launcherVersion.isBlank()) {
            launcherVersion = "1.0.1-optifix";
        }
        if (homeBackground == null) homeBackground = HomeBackground.CABIN;
        favorites = validBookmarks(favorites);
        recentServers = validBookmarks(recentServers);
        if (server == null) {
            server = new Server();
        }
        server.applyDefaults();
        if (client == null) {
            client = new Client();
        }
        client.applyDefaults();
        if (auth != null) auth.applyDefaults();
        if (mods == null) {
            mods = new Mods();
        }
        mods.applyDefaults();
        if (instances == null) {
            instances = new InstanceState();
        }
        instances.applyDefaults();
    }

    public List<InstanceChoice> instanceChoices() {
        List<InstanceChoice> choices = new ArrayList<>();
        choices.add(new InstanceChoice(DEFAULT_INSTANCE_ID, instances.defaultName));
        instances.additional.forEach((id, instance) -> choices.add(new InstanceChoice(id, instance.name())));
        return List.copyOf(choices);
    }

    public String activeInstanceId() {
        return instances.activeId;
    }

    public boolean isDefaultInstance(String id) {
        return DEFAULT_INSTANCE_ID.equals(id);
    }

    public InstanceSettings activeSettings() {
        Instance instance = instances.additional.get(activeInstanceId());
        return instance == null ? client : instance.settings();
    }

    public String instanceLoader(String id) {
        return isDefaultInstance(id) ? client.selectedLoaderType
                : requireAdditionalInstance(id).settings().selectedLoaderType;
    }

    public String instanceMinecraftVersion(String id) {
        return isDefaultInstance(id) ? client.selectedMinecraftVersion
                : requireAdditionalInstance(id).settings().selectedMinecraftVersion;
    }

    public Mods activeMods() {
        Instance instance = instances.additional.get(activeInstanceId());
        return instance == null ? mods : instance.mods();
    }

    public String createInstance(String name) {
        String checkedName = checkedInstanceName(name);
        String id;
        do {
            id = UUID.randomUUID().toString();
        } while (instances.additional.containsKey(id));
        InstanceSettings settings = new InstanceSettings();
        settings.applyDefaults();
        instances.additional.put(id, new Instance(checkedName, settings, new Mods()));
        return id;
    }

    public void selectInstance(String id) {
        if (!isDefaultInstance(id)) {
            requireAdditionalInstance(id);
        }
        instances.activeId = id;
    }

    public void renameInstance(String id, String name) {
        String checkedName = checkedInstanceName(name);
        if (isDefaultInstance(id)) {
            instances.defaultName = checkedName;
            return;
        }
        Instance instance = requireAdditionalInstance(id);
        instances.additional.put(id, new Instance(checkedName, instance.settings(), instance.mods()));
    }

    public void removeInstance(String id) {
        if (isDefaultInstance(id)) {
            throw new IllegalArgumentException("Основную сборку нельзя удалить");
        }
        requireAdditionalInstance(id);
        instances.additional.remove(id);
        if (id.equals(instances.activeId)) {
            instances.activeId = DEFAULT_INSTANCE_ID;
        }
    }

    InstanceState snapshotInstances() {
        InstanceState snapshot = new InstanceState();
        snapshot.activeId = instances.activeId;
        snapshot.defaultName = instances.defaultName;
        snapshot.additional.putAll(instances.additional);
        return snapshot;
    }

    void restoreInstances(InstanceState snapshot) {
        instances = snapshot;
    }

    private Instance requireAdditionalInstance(String id) {
        Instance instance = instances.additional.get(id);
        if (instance == null) {
            throw new IllegalArgumentException("Сборка не найдена");
        }
        return instance;
    }

    private static String checkedInstanceName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Введите имя сборки");
        }
        return name.strip();
    }

    public Path clientRoot() {
        return expandPath(client.clientDirectory);
    }

    public Path gameDirectory() {
        return gameDirectory(activeInstanceId());
    }

    public Path gameDirectory(String id) {
        if (isDefaultInstance(id)) {
            return clientRoot().resolve("game");
        }
        requireAdditionalInstance(id);
        return clientRoot().resolve("instances").resolve(id).resolve("game");
    }

    public Path cacheDirectory() {
        return clientRoot().resolve("cache");
    }

    public String effectiveJavaPath() {
        InstanceSettings settings = activeSettings();
        if (settings == null) {
            return currentJavaExecutable();
        }
        String value = settings.javaPath;
        if (value == null || value.isBlank() || "java".equalsIgnoreCase(value.trim())) {
            return currentJavaExecutable();
        }
        return value;
    }

    private static Path expandPath(String value) {
        String expanded = value.replace("${user.home}", System.getProperty("user.home"));
        if (expanded.startsWith("~/")) {
            expanded = System.getProperty("user.home") + expanded.substring(1);
        }
        return Path.of(expanded).toAbsolutePath().normalize();
    }

    public record Bookmark(String name, String host, int port, String versions, long serverId) {
        public String address() {
            return Server.formatAddress(host, port);
        }
    }

    private static List<Bookmark> validBookmarks(List<Bookmark> source) {
        if (source == null) return List.of();
        return source.stream().filter(b -> b != null && b.name != null && b.versions != null
                && b.host != null && b.host.matches("[a-zA-Z0-9.:-]+") && b.port > 0 && b.port <= 65535).toList();
    }

    public boolean isFavorite(String address) {
        return favorites.stream().anyMatch(b -> b.address().equalsIgnoreCase(address));
    }

    public void toggleFavorite(Bookmark server) {
        List<Bookmark> updated = new ArrayList<>(favorites);
        if (!updated.removeIf(b -> b.address().equalsIgnoreCase(server.address()))) updated.addFirst(server);
        favorites = List.copyOf(updated);
    }

    public void rememberServer(Bookmark server) {
        List<Bookmark> updated = new ArrayList<>(recentServers);
        updated.removeIf(b -> b.address().equalsIgnoreCase(server.address()));
        updated.addFirst(server);
        recentServers = updated.stream().limit(12).toList();
    }

    public static final class Server {
        public String name = "MagicMC";
        public String host = "play.magicmc.fun";
        public int port = 25565;
        public boolean acceptServerResourcePack = true;

        private void applyDefaults() {
            if (name == null || name.isBlank()) {
                name = "MagicMC";
            }
            if (host == null || host.isBlank() || "play.magicmc.ru".equalsIgnoreCase(host)) {
                host = "play.magicmc.fun";
            }
            if (port <= 0 || port > 65535) {
                port = 25565;
            }
        }

        public String address() {
            return formatAddress(host, port);
        }

        public static String formatAddress(String host, int port) {
            String value = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
            return port == 25565 ? value : value + ":" + port;
        }
    }

    public static class InstanceSettings {
        public String javaPath = "java";
        public String xms = "1G";
        public String xmx = "4G";
        public String selectedMinecraftVersion = "";
        public String selectedLoaderType = "VANILLA";

        void applyDefaults() {
            if (javaPath == null || javaPath.isBlank() || "java".equalsIgnoreCase(javaPath.trim())) {
                javaPath = currentJavaExecutable();
            }
            if (xms == null || xms.isBlank()) {
                xms = "1G";
            }
            if (xmx == null || xmx.isBlank()) {
                xmx = "4G";
            }
            if (selectedMinecraftVersion == null) {
                selectedMinecraftVersion = "";
            }
            if (selectedLoaderType == null || selectedLoaderType.isBlank()) {
                selectedLoaderType = "VANILLA";
            }
        }
    }

    public static final class Client extends InstanceSettings {
        public String versionManifestUrl = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
        public String clientDirectory = "${user.home}/.magicmc-client";
        public int parallelDownloads = 8;

        @Override
        void applyDefaults() {
            super.applyDefaults();
            if (versionManifestUrl == null || versionManifestUrl.isBlank()) {
                versionManifestUrl = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
            }
            if (clientDirectory == null || clientDirectory.isBlank()) {
                clientDirectory = "${user.home}/.magicmc-client";
            }
            if (parallelDownloads <= 0) {
                parallelDownloads = 8;
            }
        }
    }

    public record InstanceChoice(String id, String name) {
        @Override
        public String toString() {
            return name;
        }
    }

    private record Instance(String name, InstanceSettings settings, Mods mods) {
        private Instance {
            if (name == null || name.isBlank()) {
                name = "Сборка";
            }
            if (settings == null) {
                settings = new InstanceSettings();
            }
            if (mods == null) {
                mods = new Mods();
            }
        }
    }

    static final class InstanceState {
        private String activeId = DEFAULT_INSTANCE_ID;
        private String defaultName = DEFAULT_INSTANCE_NAME;
        private Map<String, Instance> additional = new LinkedHashMap<>();

        private void applyDefaults() {
            if (defaultName == null || defaultName.isBlank()) {
                defaultName = DEFAULT_INSTANCE_NAME;
            }
            if (additional == null) {
                additional = new LinkedHashMap<>();
            }
            additional.entrySet().removeIf(entry -> !isCanonicalInstanceId(entry.getKey()) || entry.getValue() == null);
            additional.values().forEach(instance -> {
                instance.settings().applyDefaults();
                instance.mods().applyDefaults();
            });
            if (!additional.containsKey(activeId)) {
                activeId = DEFAULT_INSTANCE_ID;
            }
        }

        private static boolean isCanonicalInstanceId(String id) {
            if (id == null) {
                return false;
            }
            try {
                return UUID.fromString(id).toString().equals(id);
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }
    }

    public static final class Mods {
        public List<String> modrinthProjects = new ArrayList<>();
        public boolean checkUpdates = true;
        public Map<String, String> ignoredVersions = new LinkedHashMap<>();

        public boolean offer(String key, String target) {
            String ignored = ignoredVersions.get(key);
            return !"*".equals(ignored) && !target.equals(ignored);
        }

        private void applyDefaults() {
            if (ignoredVersions == null) ignoredVersions = new LinkedHashMap<>();
            if (modrinthProjects == null) {
                modrinthProjects = new ArrayList<>();
            }
            // Older versions inserted this project automatically, even into existing configs.
            modrinthProjects.removeIf(project -> project == null || "simple-voice-chat".equalsIgnoreCase(project.trim()));
        }
    }

    public static final class Auth {
        public String loginUrl;
        public int connectTimeoutSeconds = 10;
        public int requestTimeoutSeconds = 20;

        private void applyDefaults() {
            if (connectTimeoutSeconds <= 0) {
                connectTimeoutSeconds = 10;
            }
            if (requestTimeoutSeconds <= 0) {
                requestTimeoutSeconds = 20;
            }
        }
    }

    private static String currentJavaExecutable() {
        String executable = System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable)
                .toAbsolutePath()
                .normalize()
                .toString();
    }
}

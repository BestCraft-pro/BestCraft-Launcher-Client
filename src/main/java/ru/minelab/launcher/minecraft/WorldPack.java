package ru.minelab.launcher.minecraft;

import ru.minelab.launcher.minecraft.ModCatalog.Source;
import ru.minelab.launcher.minecraft.ModInstaller.ModFile;
import ru.minelab.launcher.minecraft.ModInstaller.ModPlan;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** No download locations, user paths, settings, worlds or account data cross this boundary. */
public record WorldPack(String minecraft, LoaderType loader, List<Required> mods) {
    private static final int LIMIT = 64;
    public record Required(Source source, String projectId, String versionId, String sha1) {
        String key() { return source + ":" + projectId; }
        static Required of(ModFile file) {
            return new Required(file.source(), file.projectId(), file.versionId(), file.sha1());
        }
    }

    public WorldPack {
        mods = List.copyOf(mods);
        var projects = new HashSet<String>();
        if (!minecraft.matches("[0-9][0-9A-Za-z._-]{0,40}") || !minecraft.contains(".")
                || loader == LoaderType.FORGE_OPTIFINE || !loader.supportsMods() && !mods.isEmpty() || mods.size() > LIMIT)
            throw new IllegalArgumentException("Нужен релиз Minecraft с Vanilla, Fabric или Forge и до 64 модов.");
        for (var mod : mods) {
            if (mod.source == Source.ALL || !mod.projectId.matches("[a-zA-Z0-9_-]{1,64}")
                    || !mod.versionId.matches("[a-zA-Z0-9_-]{1,64}") || !mod.sha1.matches("[0-9a-f]{40}")
                    || !projects.add(mod.key())) throw new IllegalArgumentException("Некорректный список модов.");
        }
    }

    void write(DataOutputStream out) throws IOException {
        out.writeUTF(minecraft);
        out.writeUTF(loader.name());
        out.writeByte(mods.size());
        for (var mod : mods) {
            out.writeUTF(mod.source.name());
            out.writeUTF(mod.projectId);
            out.writeUTF(mod.versionId);
            out.writeUTF(mod.sha1);
        }
    }

    static WorldPack read(DataInputStream in) throws IOException {
        try {
            String mc = in.readUTF();
            var loader = LoaderType.valueOf(in.readUTF());
            int count = in.readUnsignedByte();
            if (count > LIMIT) throw new IOException("Слишком много модов для приглашения.");
            var mods = new ArrayList<Required>();
            for (int i = 0; i < count; i++) {
                mods.add(new Required(Source.valueOf(in.readUTF()), in.readUTF(), in.readUTF(), in.readUTF()));
            }
            return new WorldPack(mc, loader, mods);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("У хозяина неподдерживаемая версия или некорректные данные модов.");
        }
    }

    static Map<String, ModFile> installed(Path game, LoaderType loader) throws IOException {
        if (!loader.supportsMods()) return Map.of();
        Path dir = game.resolve("mods");
        if (Files.notExists(dir, NOFOLLOW_LINKS)) return Map.of();
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) throw new IOException("Проверьте папку модов.");
        var known = new HashMap<String, ModFile>();
        for (var file : ModStore.read(game).values()) known.put(file.name(), file);
        var result = new TreeMap<String, ModFile>();
        try (var files = Files.newDirectoryStream(dir)) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
                var file = known.get(name);
                if (file == null || !ModStore.matches(path, file))
                    throw new IOException("Установите «" + name + "» через каталог. Локальные JAR не передаются.");
                result.put(file.key(), file);
            }
        }
        ModStore.validateDependencies(result);
        return result;
    }

    public static WorldPack share(Path game, String mc, LoaderType loader, ModCatalog catalog)
            throws IOException, InterruptedException {
        var installed = installed(game, loader);
        var required = new HashSet<String>();
        installed.values().forEach(file -> required.addAll(file.required().keySet()));
        var mods = new ArrayList<Required>();
        for (var file : installed.values()) {
            if (!required.contains(file.key()) && file.source() == Source.MODRINTH
                    && catalog.clientOnly(file.projectId())) continue;
            mods.add(Required.of(file));
        }
        return new WorldPack(mc, loader, mods);
    }

    public boolean matches(Path game, String mc, LoaderType type) {
        if (!minecraft.equals(mc) || loader != type) return false;
        try {
            var files = installed(game, loader);
            return files.size() == mods.size() && mods.stream().allMatch(m ->
                    files.containsKey(m.key()) && Required.of(files.get(m.key())).equals(m));
        } catch (IOException mismatch) {
            return false;
        }
    }

    public ModPlan resolve(ModCatalog catalog) throws IOException, InterruptedException {
        var files = new LinkedHashMap<String, ModFile>();
        for (var mod : mods) files.put(mod.key(), catalog.exact(mod, minecraft, loader));
        ModStore.validateDependencies(files);
        return new ModPlan("Мир друга", List.copyOf(files.values()), "");
    }
}

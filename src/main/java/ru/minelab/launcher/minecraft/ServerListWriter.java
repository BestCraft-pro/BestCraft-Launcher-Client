package ru.minelab.launcher.minecraft;

import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;

import java.io.BufferedInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

public final class ServerListWriter {
    private static final String DEFAULT_PORT = ":25565";
    private static final int MAX_NBT_BYTES = 16 * 1024 * 1024;
    private static final int MAX_NBT_HEADER_BYTES = 3 + 0xffff;

    private ServerListWriter() {
    }

    public static boolean addServer(Path gameDirectory, String name, String address) throws IOException {
        if (name == null || name.isBlank() || address == null || address.isBlank()) {
            throw new IllegalArgumentException("Для добавления сервера нужны название и адрес.");
        }

        String key = normalizeAddress(address);
        return edit(gameDirectory, rows -> {
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i);
                if (row.getBoolean("hidden") || !normalizeAddress(row.getString("ip")).equals(key)) continue;
                if (!managed(row)) return false;
                // Explicitly saving a promoted server turns it into a personal entry.
                rows.set(i, row.putString("name", name).remove("bestcraft:place").remove("bestcraft:id")
                        .remove("bestcraft:originalName").remove("bestcraft:originalAddress"));
                return true;
            }
            rows.add(CompoundBinaryTag.builder().putString("name", name).putString("ip", address.strip()).build());
            return true;
        });
    }

    private static boolean managed(CompoundBinaryTag row) {
        return !row.getBoolean("hidden") && row.getString("name").startsWith("[Реклама] ")
                && !row.getString("bestcraft:place").isEmpty()
                && !row.getString("bestcraft:id").isEmpty()
                && row.getString("name").equals(row.getString("bestcraft:originalName"))
                && row.getString("ip").equals(row.getString("bestcraft:originalAddress"));
    }

    /** Reconcile only recognisable BestCraft records. Player-owned rows always win by address. */
    public static boolean syncPlaces(Path directory, List<MapPlaces.Reservation> placements,
                                     List<BestCraftCatalog.Entry> projects, Instant now) throws IOException {
        if (placements.isEmpty() && Files.notExists(directory.resolve("servers.dat"), NOFOLLOW_LINKS)) return false;
        return edit(directory, rows -> {
            var active = placements.stream().filter(p -> p.active(now)).toList();
            var addresses = new HashSet<String>();
            var desired = new LinkedHashMap<String, CompoundBinaryTag>();
            for (var entry : projects) {
                var place = MapPlaces.reserved(active, entry, now);
                if (place.isEmpty()) continue;
                String name = "[Реклама] " + entry.name();
                String address = entry.address();
                var row = CompoundBinaryTag.builder().putString("name", name).putString("ip", address)
                        .putString("bestcraft:place", place.get().name())
                        .putString("bestcraft:id", Long.toString(entry.serverId()))
                        .putString("bestcraft:originalName", name)
                        .putString("bestcraft:originalAddress", address).build();
                desired.putIfAbsent(normalizeAddress(address), row);
            }

            boolean changed = rows.removeIf(row -> {
                // Some game versions drop unknown NBT fields. Never delete an unmarked
                // row, or infer ownership from a name, prefix or server address alone.
                if (!managed(row)) return false;
                boolean reserved = active.stream().anyMatch(p -> p.site().name().equals(row.getString("bestcraft:place"))
                        && Long.toString(p.serverId()).equals(row.getString("bestcraft:id")));
                if (!reserved) return true;
                return desired.values().stream().anyMatch(next ->
                        next.getString("bestcraft:id").equals(row.getString("bestcraft:id"))
                        && !normalizeAddress(next.getString("ip")).equals(normalizeAddress(row.getString("ip"))));
            });
            // Minecraft keeps direct connections as hidden history, outside the visible list.
            for (var row : rows) {
                if (!row.getBoolean("hidden")) addresses.add(normalizeAddress(row.getString("ip")));
            }
            for (var entry : desired.entrySet()) {
                if (addresses.add(entry.getKey())) {
                    rows.add(entry.getValue());
                    changed = true;
                }
            }
            return changed;
        });
    }

    private static synchronized boolean edit(Path gameDirectory, Predicate<List<CompoundBinaryTag>> change)
            throws IOException {
        Files.createDirectories(gameDirectory);
        Path serversDat = gameDirectory.resolve("servers.dat");
        BasicFileAttributes previous = Files.notExists(serversDat, NOFOLLOW_LINKS) ? null
                : Files.readAttributes(serversDat, BasicFileAttributes.class, NOFOLLOW_LINKS);
        Map.Entry<String, CompoundBinaryTag> existing = previous == null
                ? Map.entry("", CompoundBinaryTag.empty())
                : read(serversDat, previous);

        BinaryTag servers = existing.getValue().get("servers");
        List<CompoundBinaryTag> rows = new ArrayList<>();
        if (servers != null) {
            if (!(servers instanceof ListBinaryTag list)
                    || (!list.isEmpty() && list.elementType() != BinaryTagTypes.COMPOUND)) {
                throw new IOException("Некорректный список серверов в servers.dat.");
            }
            for (BinaryTag entry : list) rows.add((CompoundBinaryTag) entry);
        }
        if (!change.test(rows)) return false;
        CompoundBinaryTag root = existing.getValue().put("servers", ListBinaryTag.from(rows));

        Path temporary = Files.createTempFile(gameDirectory, ".servers-", ".dat.tmp");
        try {
            BinaryTagIO.writer().writeNamed(Map.entry(existing.getKey(), root), temporary);
            if (Files.size(temporary) > MAX_NBT_BYTES) throw new IOException("Список серверов слишком большой");
            if (!matchesPreviousFile(serversDat, previous)) {
                throw new IOException("Файл servers.dat изменился. Повторите добавление после закрытия Minecraft.");
            }
            Files.move(temporary, serversDat, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return true;
    }

    private static Map.Entry<String, CompoundBinaryTag> read(Path file, BasicFileAttributes attributes) throws IOException {
        if (!attributes.isRegularFile() || attributes.size() > MAX_NBT_BYTES) {
            throw new IOException("Некорректный файл servers.dat.");
        }
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file, NOFOLLOW_LINKS)))) {
            // read(DataInput) applies the NBT limits. Read the root name separately to preserve it.
            input.mark(MAX_NBT_HEADER_BYTES);
            input.readByte();
            String rootName = input.readUTF();
            input.reset();
            CompoundBinaryTag nbt = BinaryTagIO.reader(MAX_NBT_BYTES).read((DataInput) input);
            if (input.read() != -1) {
                throw new IOException("Лишние данные после корневого тега.");
            }
            return Map.entry(rootName, nbt);
        } catch (IOException | IllegalArgumentException | NegativeArraySizeException exception) {
            throw new IOException("Не удалось прочитать servers.dat. Исходный файл сохранён.", exception);
        }
    }

    private static boolean matchesPreviousFile(Path file, BasicFileAttributes previous) throws IOException {
        if (previous == null) {
            return Files.notExists(file, NOFOLLOW_LINKS);
        }
        BasicFileAttributes current = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        return current.isRegularFile()
                && current.size() == previous.size()
                && current.lastModifiedTime().equals(previous.lastModifiedTime())
                && Objects.equals(current.fileKey(), previous.fileKey());
    }

    private static String normalizeAddress(String address) {
        String normalized = address.strip().toLowerCase(Locale.ROOT);
        if (normalized.endsWith(DEFAULT_PORT)
                && (normalized.startsWith("[") || normalized.indexOf(':') == normalized.lastIndexOf(':'))) {
            normalized = normalized.substring(0, normalized.length() - DEFAULT_PORT.length());
        }
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized;
    }
}

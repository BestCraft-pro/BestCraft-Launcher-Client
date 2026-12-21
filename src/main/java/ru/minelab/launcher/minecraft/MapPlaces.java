package ru.minelab.launcher.minecraft;

import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;
import ru.minelab.launcher.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class MapPlaces {
    public enum Site {
        NORTH_PEAK("Северный пик"), VALLEY("Долина"), LIGHTHOUSE("Маяк"),
        PINE_FOREST("Сосновый бор"), CITADEL("Цитадель"), WATERFALL("Водопад"),
        BRIDGE("Каменный мост"), COVE("Лазурная бухта"), GROVE("Зелёная роща"),
        QUARRY("Алмазный карьер"), FORT("Южный форт"), GLACIER("Ледник");

        public final String title;
        Site(String title) { this.title = title; }
    }

    public record Reservation(Site site, long serverId, Instant startsAt, Instant endsAt) {
        public boolean active(Instant now) {
            return !now.isBefore(startsAt) && now.isBefore(endsAt);
        }
    }

    private MapPlaces() {}

    // Optional local preview. Only BestCraft's public catalogue supplies names and addresses.
    public static List<Reservation> read(Path file, Instant now) throws IOException {
        if (Files.notExists(file)) return List.of();
        if (!Files.isRegularFile(file) || Files.size(file) > 65536) throw new IOException("Некорректный файл мест");
        List<Reservation> active = new ArrayList<>();
        Set<Site> sites = new HashSet<>();
        Set<Long> servers = new HashSet<>();
        try {
            for (var item : Json.readObject(file).getAsJsonArray("placements")) {
                var data = item.getAsJsonObject();
                var placement = new Reservation(Site.valueOf(data.get("site").getAsString()),
                        Long.parseLong(data.get("serverId").getAsString()),
                        Instant.parse(data.get("startsAt").getAsString()), Instant.parse(data.get("endsAt").getAsString()));
                if (placement.serverId() <= 0 || !placement.startsAt().isBefore(placement.endsAt())) {
                    throw new IllegalArgumentException("Некорректное размещение");
                }
                if (!placement.active(now)) continue;
                if (!sites.add(placement.site()) || !servers.add(placement.serverId())) {
                    throw new IllegalArgumentException("Повтор места или сервера");
                }
                active.add(placement);
            }
        } catch (RuntimeException invalid) {
            throw new IOException("Некорректный список мест BestCraft", invalid);
        }
        return List.copyOf(active);
    }

    public static Optional<Site> reserved(List<Reservation> placements, Entry entry, Instant now) {
        return placements.stream().filter(p -> p.serverId() == entry.serverId() && p.active(now))
                .map(Reservation::site).findFirst();
    }

    public static List<Entry> combine(List<Entry> featured, List<Entry> ranking) {
        List<Entry> result = new ArrayList<>();
        Set<String> addresses = new HashSet<>();
        Set<Long> servers = new HashSet<>();
        for (var source : List.of(featured, ranking)) {
            for (var entry : source) {
                if (entry.serverId() > 0 && !servers.add(entry.serverId())) continue;
                if (addresses.add(entry.address().toLowerCase(java.util.Locale.ROOT))) result.add(entry);
                if (result.size() == Site.values().length) break;
            }
            if (result.size() == Site.values().length) break;
        }
        return List.copyOf(result);
    }
}

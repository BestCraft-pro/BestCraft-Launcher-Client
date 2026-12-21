package ru.minelab.launcher.ui;

import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog.Entry;
import ru.minelab.launcher.minecraft.MinecraftVersion;

import javax.swing.*;
import java.awt.Component;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static ru.minelab.launcher.ui.LauncherTheme.scaledSize;

final class ServerCompatibility {
    private static final Pattern RELEASE_ID = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    enum Status {
        SUPPORTED, UNSUPPORTED, UNKNOWN
    }

    private ServerCompatibility() {
    }

    static Status check(String minecraftVersion, String supportedVersions) {
        return check(minecraftVersion, ranges(supportedVersions));
    }

    private static Status check(String minecraftVersion, List<Range> ranges) {
        if (minecraftVersion == null || minecraftVersion.isBlank() || ranges.isEmpty()) {
            return Status.UNKNOWN;
        }
        Release version = parse(minecraftVersion, 0);
        return version != null && ranges.stream().anyMatch(range -> range.contains(version))
                ? Status.SUPPORTED : Status.UNSUPPORTED;
    }

    static Optional<Selection> choose(Component parent, LauncherConfig config, Entry server,
                                      List<MinecraftVersion> manifest, String currentVersion) {
        List<Selection> choices = choices(config, server, manifest, currentVersion);
        JComboBox<Selection> builds = new JComboBox<>(choices.toArray(Selection[]::new));
        builds.setPreferredSize(scaledSize(420, 40));
        builds.getAccessibleContext().setAccessibleName("Сборка для подключения");
        builds.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean cellHasFocus) {
                putClientProperty("html.disable", true);
                return super.getListCellRendererComponent(list, value, index, selected, cellHasFocus);
            }
        });
        String description = choices.size() > 1
                ? "Выберите сборку для подключения или оставьте текущую."
                : "В списке версий лаунчера нет подходящего релиза.";
        Object[] message = {
                "Сервер не указал поддержку Minecraft " + currentVersion + ".",
                description,
                builds
        };
        String[] actions = {"Продолжить", "Отмена"};
        if (JOptionPane.showOptionDialog(parent, message, "Совместимость с сервером",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE, null, actions, actions[1]) != 0) {
            return Optional.empty();
        }
        return Optional.ofNullable((Selection) builds.getSelectedItem());
    }

    static List<Selection> choices(LauncherConfig config, Entry server, List<MinecraftVersion> manifest,
                                   String currentVersion) {
        List<Range> ranges = ranges(server.versions());
        List<MinecraftVersion> releases = manifest.stream()
                .filter(version -> "release".equals(version.type()))
                .filter(version -> check(version.id(), ranges) == Status.SUPPORTED)
                .toList();
        Set<String> releaseIds = releases.stream().map(MinecraftVersion::id).collect(Collectors.toSet());

        List<Selection> choices = new ArrayList<>();
        for (var instance : config.instanceChoices()) {
            if (instance.id().equals(config.activeInstanceId())) continue;
            String savedVersion = config.instanceMinecraftVersion(instance.id());
            if (!releaseIds.contains(savedVersion)) continue;
            choices.add(new Selection("Сборка «" + instance.name() + "» · " + savedVersion, savedVersion,
                    false, state -> state.selectInstance(instance.id())));
        }
        releases.stream()
                .max(Comparator.comparing(version -> parse(version.id(), 0)))
                .ifPresent(version -> choices.add(new Selection("Создать сборку Minecraft " + version.id() + " · Vanilla",
                        version.id(), false, state -> {
                            state.selectInstance(state.createInstance(server.name()));
                            state.activeSettings().selectedMinecraftVersion = version.id();
                        })));
        choices.add(new Selection("Оставить текущую версию · " + currentVersion, currentVersion, true, state -> {}));
        return List.copyOf(choices);
    }

    private static List<Range> ranges(String supportedVersions) {
        if (supportedVersions == null || supportedVersions.isBlank()) return List.of();

        List<Range> ranges = new ArrayList<>();
        for (String label : supportedVersions.split(",")) {
            String[] bounds = label.split("-", -1);
            if (bounds.length > 2) continue;
            Release first = parse(bounds[0], 0);
            // The catalogue treats a two-component upper bound as the entire release line.
            Release last = parse(bounds[bounds.length - 1], Integer.MAX_VALUE);
            if (first != null && last != null && first.compareTo(last) <= 0) {
                ranges.add(new Range(first, last));
            }
        }
        return ranges;
    }

    private static Release parse(String value, int defaultPatch) {
        var matcher = RELEASE_ID.matcher(value.strip());
        if (!matcher.matches()) return null;

        try {
            return new Release(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                    matcher.group(3) == null ? defaultPatch : Integer.parseInt(matcher.group(3)));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    record Selection(String label, String version, boolean usesCurrentInstance, Consumer<LauncherConfig> change) {
        void apply(LauncherConfig config) {
            change.accept(config);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private record Range(Release first, Release last) {
        boolean contains(Release version) {
            return first.compareTo(version) <= 0 && last.compareTo(version) >= 0;
        }
    }

    private record Release(int major, int minor, int patch) implements Comparable<Release> {
        @Override
        public int compareTo(Release other) {
            int byMajor = Integer.compare(major, other.major);
            if (byMajor != 0) return byMajor;
            int byMinor = Integer.compare(minor, other.minor);
            return byMinor == 0 ? Integer.compare(patch, other.patch) : byMinor;
        }
    }
}

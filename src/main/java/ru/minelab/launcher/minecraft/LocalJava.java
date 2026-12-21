package ru.minelab.launcher.minecraft;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

public final class LocalJava {
    private static final OperatingSystem OS = OperatingSystem.current();
    private static final String EXECUTABLE = OS == OperatingSystem.WINDOWS ? "java.exe" : "java";
    private static final Path LAUNCHER_JAVA = Path.of(System.getProperty("java.home"), "bin", EXECUTABLE)
            .toAbsolutePath().normalize();

    private LocalJava() {
    }

    public static Optional<Path> find(JavaRequirement requirement, String preferred) {
        return choose(requirement, path(preferred), List.copyOf(systemCandidates()));
    }

    static Optional<Path> choose(JavaRequirement requirement, Path preferred, List<Path> candidates) {
        if (preferred != null && requirement.accepts(candidateMajor(preferred))) {
            return Optional.of(preferred);
        }
        Path newer = null;
        for (Path candidate : new LinkedHashSet<>(candidates)) {
            int version = candidateMajor(candidate);
            if (version == requirement.major()) {
                return Optional.of(candidate);
            }
            if (newer == null && requirement.accepts(version)) {
                newer = candidate;
            }
        }
        return Optional.ofNullable(newer);
    }

    private static Set<Path> systemCandidates() {
        Set<Path> candidates = new LinkedHashSet<>();
        candidates.add(LAUNCHER_JAVA);
        for (String variable : List.of("JAVA_HOME", "JDK_HOME")) {
            Path home = path(System.getenv(variable));
            if (home != null) {
                candidates.add(home.resolve("bin").resolve(EXECUTABLE));
            }
        }
        String envPath = System.getenv("PATH");
        if (envPath != null) {
            for (String directory : envPath.split(Pattern.quote(File.pathSeparator))) {
                Path entry = path(directory);
                if (entry != null) {
                    candidates.add(entry.resolve(EXECUTABLE));
                }
            }
        }
        switch (OS) {
            case MACOS -> {
                listHomes(candidates, Path.of("/Library/Java/JavaVirtualMachines"));
                listHomes(candidates, Path.of(System.getProperty("user.home"), "Library", "Java", "JavaVirtualMachines"));
            }
            case LINUX -> listHomes(candidates, Path.of("/usr/lib/jvm"));
            case WINDOWS -> {
                for (String variable : List.of("ProgramFiles", "ProgramW6432", "ProgramFiles(x86)")) {
                    Path programFiles = path(System.getenv(variable));
                    if (programFiles != null) {
                        for (String vendor : List.of("Java", "Eclipse Adoptium", "Microsoft", "Amazon Corretto", "Zulu")) {
                            listHomes(candidates, programFiles.resolve(vendor));
                        }
                    }
                }
            }
        }
        return candidates;
    }

    private static void listHomes(Set<Path> candidates, Path root) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (var homes = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path home : homes) {
                Path javaHome = OS == OperatingSystem.MACOS ? home.resolve("Contents").resolve("Home") : home;
                candidates.add(javaHome.resolve("bin").resolve(EXECUTABLE));
            }
        } catch (IOException ignored) {
            // Unreadable vendor directories do not block other local or managed runtimes.
        }
    }

    private static int candidateMajor(Path executable) {
        return Files.isRegularFile(executable) && Files.isExecutable(executable) ? major(executable) : 0;
    }

    static int major(Path executable) {
        return major(executable, OS.archName(), OS.minecraftName());
    }

    static int major(Path executable, String expectedArch, String expectedOs) {
        Path normalized = executable.toAbsolutePath().normalize();
        if (LAUNCHER_JAVA.equals(normalized) && arch(expectedArch).equals(arch(OS.archName()))
                && osName(expectedOs).equals(osName(OS.minecraftName()))) {
            return Runtime.version().feature();
        }
        try {
            Path bin = normalized.toRealPath().getParent();
            Path home = bin == null ? null : bin.getParent();
            if (home == null) {
                return 0;
            }
            Path release = home.resolve("release");
            if (Files.notExists(release) && home.getFileName() != null && home.getFileName().toString().equals("jre")
                    && home.getParent() != null) {
                release = home.getParent().resolve("release");
            }
            Properties properties = new Properties();
            try (var input = Files.newInputStream(release)) {
                properties.load(input);
            }
            String runtimeArch = arch(properties.getProperty("OS_ARCH", ""));
            String runtimeOs = osName(properties.getProperty("OS_NAME", ""));
            if ((!runtimeArch.isBlank() && !runtimeArch.equals(arch(expectedArch)))
                    || (!runtimeOs.isBlank() && !runtimeOs.equals(osName(expectedOs)))) {
                return 0;
            }
            String version = unquoted(properties.getProperty("JAVA_VERSION", ""));
            if (version.startsWith("1.")) {
                version = version.substring(2);
            }
            return Integer.parseInt(version.split("[^0-9]", 2)[0]);
        } catch (IOException | IllegalArgumentException ignored) {
            return 0;
        }
    }

    private static String arch(String value) {
        String architecture = unquoted(value).toLowerCase(Locale.ROOT);
        return switch (architecture) {
            case "amd64", "x86_64", "x64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            case "x86", "i386", "i486", "i586", "i686" -> "x86";
            default -> architecture;
        };
    }

    private static String osName(String value) {
        String os = unquoted(value).toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            return "windows";
        }
        return switch (os) {
            case "darwin", "mac os x", "osx", "macos" -> "macos";
            default -> os;
        };
    }

    private static String unquoted(String value) {
        return value.replace("\"", "").strip();
    }

    private static Path path(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Path path = Path.of(value);
            return path.isAbsolute() ? path.normalize() : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }
}

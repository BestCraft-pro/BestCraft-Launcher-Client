package ru.minelab.launcher.minecraft;

import java.util.Locale;

public enum OperatingSystem {
    WINDOWS("windows", ";"),
    MACOS("osx", ":"),
    LINUX("linux", ":");

    private final String minecraftName;
    private final String classpathSeparator;

    OperatingSystem(String minecraftName, String classpathSeparator) {
        this.minecraftName = minecraftName;
        this.classpathSeparator = classpathSeparator;
    }

    public static OperatingSystem current() {
        String name = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (name.contains("win")) {
            return WINDOWS;
        }
        if (name.contains("mac") || name.contains("darwin")) {
            return MACOS;
        }
        return LINUX;
    }

    public String minecraftName() {
        return minecraftName;
    }

    public String classpathSeparator() {
        return classpathSeparator;
    }

    public String archBits() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return arch.contains("64") || arch.contains("aarch64") || arch.contains("arm64") ? "64" : "32";
    }

    public String archName() {
        return System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
    }
}

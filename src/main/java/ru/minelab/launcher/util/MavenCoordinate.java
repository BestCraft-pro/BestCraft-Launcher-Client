package ru.minelab.launcher.util;

public record MavenCoordinate(String group, String artifact, String version, String classifier, String extension) {
    public static MavenCoordinate parse(String value) {
        String coordinate = value;
        String extension = "jar";
        int extensionIndex = coordinate.indexOf('@');
        if (extensionIndex >= 0) {
            extension = coordinate.substring(extensionIndex + 1);
            coordinate = coordinate.substring(0, extensionIndex);
        }

        String[] parts = coordinate.split(":");
        if (parts.length < 3 || parts.length > 4) {
            throw new IllegalArgumentException("Unsupported Maven coordinate: " + value);
        }
        return new MavenCoordinate(parts[0], parts[1], parts[2], parts.length == 4 ? parts[3] : "", extension);
    }

    public String path() {
        String base = group.replace('.', '/') + "/" + artifact + "/" + version + "/" + artifact + "-" + version;
        if (classifier != null && !classifier.isBlank()) {
            base += "-" + classifier;
        }
        return base + "." + extension;
    }
}

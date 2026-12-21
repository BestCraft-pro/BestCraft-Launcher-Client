package ru.minelab.launcher.minecraft;

public record MinecraftVersion(String id, String type, String url, String sha1, String releaseTime) {
    @Override
    public String toString() {
        return id;
    }
}

package ru.minelab.launcher.minecraft;

import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.List;

public record MinecraftInstallation(
        String minecraftVersion,
        LoaderType loaderType,
        JsonObject launchProfile,
        Path gameDirectory,
        Path assetsDirectory,
        Path librariesDirectory,
        Path nativesDirectory,
        Path clientJar,
        List<Path> classpath,
        String mainClass,
        String assetIndex
) {
}

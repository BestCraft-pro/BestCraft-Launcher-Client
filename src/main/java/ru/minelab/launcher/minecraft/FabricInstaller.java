package ru.minelab.launcher.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ru.minelab.launcher.util.Json;

public final class FabricInstaller {
    private final DownloadService downloadService;

    public FabricInstaller(DownloadService downloadService) {
        this.downloadService = downloadService;
    }

    public FabricProfile resolve(String minecraftVersion, ProgressListener listener) throws Exception {
        if (listener != null) {
            listener.info("Проверяю Fabric Loader для " + minecraftVersion);
        }
        JsonArray versions = downloadService
                .getJson("https://meta.fabricmc.net/v2/versions/loader/" + minecraftVersion)
                .getAsJsonArray();
        if (versions.isEmpty()) {
            throw new IllegalStateException("Fabric Loader не найден для Minecraft " + minecraftVersion);
        }

        JsonObject selected = versions.get(0).getAsJsonObject();
        String loaderVersion = selected.getAsJsonObject("loader").get("version").getAsString();
        String profileUrl = "https://meta.fabricmc.net/v2/versions/loader/"
                + minecraftVersion + "/" + loaderVersion + "/profile/json";
        JsonObject profile = downloadService.getJson(profileUrl).getAsJsonObject();
        if (listener != null) {
            listener.info("Fabric Loader: " + loaderVersion);
        }
        return new FabricProfile(
                loaderVersion,
                Json.string(profile, "mainClass", "net.fabricmc.loader.impl.launch.knot.KnotClient"),
                profile
        );
    }

    public record FabricProfile(String loaderVersion, String mainClass, JsonObject profile) {
    }
}

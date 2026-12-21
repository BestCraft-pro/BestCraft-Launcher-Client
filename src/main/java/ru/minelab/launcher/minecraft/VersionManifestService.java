package ru.minelab.launcher.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.util.Json;

import java.util.ArrayList;
import java.util.List;

public final class VersionManifestService {
    private final LauncherConfig config;
    private final DownloadService downloadService;

    public VersionManifestService(LauncherConfig config, DownloadService downloadService) {
        this.config = config;
        this.downloadService = downloadService;
    }

    public List<MinecraftVersion> loadSupportedVersions() throws Exception {
        return parse(downloadService.getJson(config.client.versionManifestUrl).getAsJsonObject());
    }

    static List<MinecraftVersion> parse(JsonObject manifest) {
        JsonArray versions = manifest.getAsJsonArray("versions");
        List<MinecraftVersion> result = new ArrayList<>();
        for (JsonElement element : versions) {
            JsonObject version = element.getAsJsonObject();
            String id = Json.string(version, "id", "");
            String type = Json.string(version, "type", "");
            if (!id.matches("[A-Za-z0-9][A-Za-z0-9_. +\\-]*") || id.endsWith(".") || id.endsWith(" ")) {
                continue;
            }
            result.add(new MinecraftVersion(
                    id,
                    type,
                    Json.string(version, "url", ""),
                    Json.string(version, "sha1", ""),
                    Json.string(version, "releaseTime", "")
            ));
        }
        return result;
    }
}

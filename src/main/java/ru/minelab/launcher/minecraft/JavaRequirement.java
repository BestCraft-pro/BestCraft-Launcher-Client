package ru.minelab.launcher.minecraft;

import com.google.gson.JsonObject;
import ru.minelab.launcher.util.Json;

public record JavaRequirement(int major, boolean exact) {
    static JavaRequirement fromProfile(JsonObject profile, LoaderType loader) {
        JsonObject metadata = profile.getAsJsonObject("javaVersion");
        // Older Minecraft profiles omit javaVersion and target Java 8.
        int major = metadata == null ? 8 : (int) Json.number(metadata, "majorVersion", 8);
        if (major < 8 || major > 99) {
            throw new IllegalArgumentException("Профиль Minecraft содержит неподдерживаемое требование Java " + major);
        }
        // Older clients and Forge may rely on behavior removed in later JVM releases.
        return new JavaRequirement(major, major < 17 || loader == LoaderType.FORGE || loader == LoaderType.FORGE_OPTIFINE);
    }

    boolean accepts(int candidate) {
        return exact ? candidate == major : candidate >= major;
    }
}

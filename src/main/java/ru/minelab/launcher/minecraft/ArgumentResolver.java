package ru.minelab.launcher.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class ArgumentResolver {
    private ArgumentResolver() {
    }

    static List<String> gameArguments(JsonObject profile, Map<String, String> placeholders, OperatingSystem os) {
        return gameArguments(profile, placeholders, os, Map.of());
    }

    static List<String> gameArguments(JsonObject profile, Map<String, String> placeholders, OperatingSystem os,
                                      Map<String, Boolean> features) {
        if (profile.has("arguments") && profile.getAsJsonObject("arguments").has("game")) {
            return resolve(profile.getAsJsonObject("arguments").getAsJsonArray("game"), placeholders, os, features);
        }

        if (profile.has("minecraftArguments")) {
            List<String> result = new ArrayList<>();
            for (String part : profile.get("minecraftArguments").getAsString().split(" ")) {
                if (!part.isBlank()) {
                    result.add(replace(part, placeholders));
                }
            }
            return result;
        }
        return new ArrayList<>();
    }

    static List<String> jvmArguments(JsonObject profile, Map<String, String> placeholders, OperatingSystem os) {
        if (profile.has("arguments") && profile.getAsJsonObject("arguments").has("jvm")) {
            return resolve(profile.getAsJsonObject("arguments").getAsJsonArray("jvm"), placeholders, os, Map.of());
        }
        return new ArrayList<>(List.of(
                "-Djava.library.path=${natives_directory}",
                "-Dminecraft.launcher.brand=${launcher_name}",
                "-Dminecraft.launcher.version=${launcher_version}"
        ).stream().map(value -> replace(value, placeholders)).toList());
    }

    private static List<String> resolve(JsonArray arguments, Map<String, String> placeholders, OperatingSystem os,
                                        Map<String, Boolean> features) {
        List<String> result = new ArrayList<>();
        for (JsonElement element : arguments) {
            if (element.isJsonPrimitive()) {
                result.add(replace(element.getAsString(), placeholders));
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            if (!RuleEvaluator.allows(object, os, features) || !object.has("value")) {
                continue;
            }
            JsonElement value = object.get("value");
            if (value.isJsonArray()) {
                for (JsonElement item : value.getAsJsonArray()) {
                    result.add(replace(item.getAsString(), placeholders));
                }
            } else {
                result.add(replace(value.getAsString(), placeholders));
            }
        }
        return result;
    }

    static String replace(String value, Map<String, String> placeholders) {
        String result = value;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            result = result.replace("${" + entry.getKey() + "}", entry.getValue());
        }
        return result;
    }
}

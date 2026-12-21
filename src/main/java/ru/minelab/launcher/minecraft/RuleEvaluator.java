package ru.minelab.launcher.minecraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Map;

final class RuleEvaluator {
    private RuleEvaluator() {
    }

    static boolean allows(JsonObject object, OperatingSystem os) {
        return allows(object, os, Map.of());
    }

    static boolean allows(JsonObject object, OperatingSystem os, Map<String, Boolean> enabledFeatures) {
        if (!object.has("rules")) {
            return true;
        }

        boolean allowed = false;
        for (JsonElement element : object.getAsJsonArray("rules")) {
            JsonObject rule = element.getAsJsonObject();
            if (matches(rule, os, enabledFeatures)) {
                allowed = "allow".equals(rule.get("action").getAsString());
            }
        }
        return allowed;
    }

    private static boolean matches(JsonObject rule, OperatingSystem os, Map<String, Boolean> enabledFeatures) {
        if (rule.has("os")) {
            JsonObject osRule = rule.getAsJsonObject("os");
            if (osRule.has("name") && !os.minecraftName().equals(osRule.get("name").getAsString())) {
                return false;
            }
            if (osRule.has("arch") && !os.archName().contains(osRule.get("arch").getAsString())) {
                return false;
            }
        }

        if (rule.has("features")) {
            JsonObject features = rule.getAsJsonObject("features");
            for (String key : features.keySet()) {
                boolean required = features.get(key).getAsBoolean();
                if (enabledFeatures.getOrDefault(key, false) != required) {
                    return false;
                }
            }
        }

        return true;
    }
}

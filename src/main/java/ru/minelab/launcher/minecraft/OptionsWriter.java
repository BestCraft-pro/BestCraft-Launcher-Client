package ru.minelab.launcher.minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class OptionsWriter {
    private OptionsWriter() {
    }

    public static void setRussianLanguage(Path gameDirectory) throws IOException {
        Files.createDirectories(gameDirectory);
        Path optionsFile = gameDirectory.resolve("options.txt");
        Map<String, String> options = new LinkedHashMap<>();
        if (Files.exists(optionsFile)) {
            List<String> lines = Files.readAllLines(optionsFile, StandardCharsets.UTF_8);
            for (String line : lines) {
                int delimiter = line.indexOf(':');
                if (delimiter > 0) {
                    options.put(line.substring(0, delimiter), line.substring(delimiter + 1));
                }
            }
        }
        options.put("lang", "ru_ru");

        StringBuilder result = new StringBuilder();
        for (Map.Entry<String, String> entry : options.entrySet()) {
            result.append(entry.getKey()).append(':').append(entry.getValue()).append(System.lineSeparator());
        }
        Files.writeString(optionsFile, result.toString(), StandardCharsets.UTF_8);
    }
}

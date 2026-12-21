package ru.minelab.launcher.auth;

import ru.minelab.launcher.util.Json;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

public final class AuthStore {
    private final Path authFile;

    public AuthStore(Path configDir) {
        this.authFile = configDir.resolve("auth-session.json");
    }

    public Optional<AuthSession> load() {
        if (Files.notExists(authFile)) {
            return Optional.empty();
        }
        try (Reader reader = Files.newBufferedReader(authFile, StandardCharsets.UTF_8)) {
            AuthSession session = Json.GSON.fromJson(reader, AuthSession.class);
            return Optional.ofNullable(session);
        } catch (IOException exception) {
            return Optional.empty();
        }
    }

    public void save(AuthSession session) throws IOException {
        Files.createDirectories(authFile.getParent());
        try (Writer writer = Files.newBufferedWriter(authFile, StandardCharsets.UTF_8)) {
            Json.GSON.toJson(session, writer);
        }
    }
}

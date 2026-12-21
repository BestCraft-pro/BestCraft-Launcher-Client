package ru.minelab.launcher.minecraft;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class CrashDiagnosisTest {
    @TempDir Path temp;

    @Test void classifiesCommonFailuresAndUsesConcreteActions() {
        assertEquals(CrashDiagnosis.Action.JAVA, CrashDiagnosis.preparation(new RuntimeException("java.lang.OutOfMemoryError: Java heap space")).action());
        assertEquals(CrashDiagnosis.Action.FOLDER, CrashDiagnosis.preparation(new RuntimeException("No space left on device")).action());
        assertEquals(CrashDiagnosis.Action.JAVA, CrashDiagnosis.preparation(new RuntimeException("UnsupportedClassVersionError: class file version 65.0")).action());
        assertEquals(CrashDiagnosis.Action.MODS, CrashDiagnosis.preparation(new RuntimeException("Duplicate mod entry detected")).action());
        assertEquals(CrashDiagnosis.Action.MODS, CrashDiagnosis.preparation(new RuntimeException("Missing mandatory dependencies: sodium requires fabric-api.jar")).action());
        assertEquals(CrashDiagnosis.Action.NONE, CrashDiagnosis.preparation(new RuntimeException("Unexpected failure")).action());
    }

    @Test void mentionsOnlyRecognizedModFilenameAndMinecraftVersion() {
        var result = CrashDiagnosis.preparation(new IllegalStateException("Missing mandatory dependencies: iris.jar requires fabric-api.jar for Minecraft 1.21.1"));
        assertTrue(result.details().contains("fabric-api.jar"));
        assertTrue(result.details().contains("Minecraft: 1.21.1"));
        assertFalse(result.details().contains("/Users/"));
    }

    @Test void readsOnlyDiagnosticsWrittenForThisLaunch() throws Exception {
        Path game = temp.resolve("instance/game");
        Path log = game.resolve("logs/latest.log");
        Files.createDirectories(log.getParent());
        Files.writeString(log, "java.lang.OutOfMemoryError: Java heap space");
        Files.setLastModifiedTime(log, FileTime.fromMillis(1_000));
        var result = CrashDiagnosis.analyze(game, temp.resolve("missing-process-log"), 5_000, 1);
        assertEquals("Minecraft завершился с ошибкой", result.title());
        Files.setLastModifiedTime(log, FileTime.fromMillis(6_000));
        result = CrashDiagnosis.analyze(game, temp.resolve("missing-process-log"), 5_000, 1);
        assertEquals("Не хватило памяти", result.title());
    }

    @Test void ignoresCrashReportsCreatedBeforeRun() throws Exception {
        Path game = temp.resolve("game"); Path reports = game.resolve("crash-reports"); Files.createDirectories(reports);
        Path old = reports.resolve("crash-2026-01-02_03.04.05-client.txt");
        Files.writeString(old, "java.lang.OutOfMemoryError: Java heap space");
        Files.setLastModifiedTime(old, FileTime.fromMillis(100));
        assertNotEquals("Не хватило памяти", CrashDiagnosis.analyze(game, temp.resolve("absent"), 5_000, 1).title());
    }

    @Test void boundsMemoryAndRedactsPrivateFactsFromClipboard() {
        String longText = IntStream.range(0, 100_000).mapToObj(i -> "line " + i).collect(Collectors.joining("\n"));
        var result = CrashDiagnosis.preparation(new RuntimeException(longText));
        assertTrue(result.details().length() < 200);
        String safe = CrashDiagnosis.redact("token=abc xyz path=/Users/alice/world host=192.168.1.15 invite BC-123456");
        assertFalse(safe.contains("abc")); assertFalse(safe.contains("/Users/alice"));
        assertFalse(safe.contains("192.168.1.15")); assertFalse(safe.contains("BC-123456"));
    }

    @Test void chatCannotOverrideTheActualFailure(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var log = java.nio.file.Files.writeString(temp.resolve("client.log"),
                "[Render thread/INFO]: [CHAT] <Dude> java.lang.OutOfMemoryError\n"
                        + "[Render thread/ERROR]: No space left on device\n");
        var result = CrashDiagnosis.analyze(temp, log, 0L, 1);
        assertEquals(CrashDiagnosis.Action.FOLDER, result.action());
        assertFalse(result.details().contains("памяти"));
    }
}

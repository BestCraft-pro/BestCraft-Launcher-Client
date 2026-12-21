package ru.minelab.launcher.minecraft;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class FpsProfileTest {
    @TempDir Path directory;

    @Test void offersOnlyKnownChangedSettingsAndKeepsUnknownValues() throws Exception {
        Path options = directory.resolve("options.txt");
        Files.writeString(options, "renderDistance:16\nclouds:true\nfutureGraphicsMode:cinematic\n");
        var choices = FpsProfile.inspect(directory, "1.21.1", LoaderType.VANILLA);
        assertEquals(2, choices.size());
        assertEquals("16", choices.getFirst().current());
        FpsProfile.apply(directory, "1.21.1", LoaderType.VANILLA, choices.subList(0, 1));
        String updated = Files.readString(options);
        assertTrue(updated.contains("renderDistance:8"));
        assertTrue(updated.contains("clouds:true"));
        assertTrue(updated.contains("futureGraphicsMode:cinematic"));
        assertTrue(FpsProfile.canRollback(directory));
    }

    @Test void rollbackRestoresOriginalBytesAndRefusesManualEdits() throws Exception {
        Path options = directory.resolve("options.txt");
        String original = "renderDistance:16\nclouds:true\n";
        Files.writeString(options, original);
        FpsProfile.apply(directory, "1.21.1", LoaderType.VANILLA, FpsProfile.inspect(directory, "1.21.1", LoaderType.FABRIC));
        assertThrows(IOException.class, () -> FpsProfile.apply(directory, "1.21.1", LoaderType.FABRIC,
                FpsProfile.inspect(directory, "1.21.1", LoaderType.FABRIC)));
        Files.writeString(options, Files.readString(options) + "music:0.2\n");
        assertThrows(IOException.class, () -> FpsProfile.rollback(directory));
        assertTrue(Files.readString(options).endsWith("music:0.2\n"));
        Files.writeString(options, Files.readString(options).replace("music:0.2\n", ""));
        FpsProfile.rollback(directory);
        assertEquals(original, Files.readString(options));
        assertFalse(FpsProfile.canRollback(directory));
    }

    @Test void blocksUnsupportedVersionsShadersAndSymbolicLinks() throws Exception {
        Path options = directory.resolve("options.txt");
        Files.writeString(options, "renderDistance:16\n");
        assertFalse(FpsProfile.inspect(directory, "26.1", LoaderType.FABRIC).isEmpty());
        assertTrue(FpsProfile.inspect(directory, "unknown", LoaderType.FABRIC).isEmpty());
        Files.createDirectory(directory.resolve("mods"));
        Files.writeString(directory.resolve("mods/iris.jar"), "not installed");
        assertTrue(FpsProfile.inspect(directory, "1.21.1", LoaderType.FABRIC).isEmpty());
        Files.delete(directory.resolve("mods/iris.jar"));
        Files.delete(directory.resolve("mods"));
        Path real = directory.resolve("real.txt");
        Files.writeString(real, "renderDistance:18\n");
        Files.deleteIfExists(options);
        Files.createSymbolicLink(options, real);
        assertThrows(IOException.class, () -> FpsProfile.inspect(directory, "1.21.1", LoaderType.FABRIC));
    }
    @Test void refusesStaleChangesAndNeverIncreasesGraphicsSettings() throws Exception {
        Path options = directory.resolve("options.txt");
        Files.writeString(options, "renderDistance:4\nparticles:2\nentityShadows:true\n");
        var choices = FpsProfile.inspect(directory, "26.4.1", LoaderType.FABRIC);
        assertEquals(1, choices.size());
        assertEquals("entityShadows", choices.getFirst().key());
        Files.writeString(options, "entityShadows:false\n");
        assertThrows(IOException.class, () -> FpsProfile.apply(directory, "26.4.1", LoaderType.FABRIC, choices));
        assertFalse(FpsProfile.canRollback(directory));
    }

    @Test void archivesBackupWithoutOverwritingLaterAudioChanges() throws Exception {
        var file = directory.resolve("options.txt");
        var old = "renderDistance:16\nentityShadows:true\n";
        Files.writeString(file, old);
        FpsProfile.apply(directory, "26.1", LoaderType.VANILLA,
                FpsProfile.inspect(directory, "26.1", LoaderType.VANILLA).subList(0, 1));
        Files.writeString(file, Files.readString(file) + "music:0.2\n");
        assertThrows(IOException.class, () -> FpsProfile.rollback(directory));
        assertEquals(old, Files.readString(FpsProfile.archive(directory)));
        assertFalse(FpsProfile.canRollback(directory));
        FpsProfile.apply(directory, "26.1", LoaderType.VANILLA, FpsProfile.inspect(directory, "26.1", LoaderType.VANILLA));
        assertEquals("renderDistance:8\nentityShadows:false\nmusic:0.2\n", Files.readString(file));
    }
}

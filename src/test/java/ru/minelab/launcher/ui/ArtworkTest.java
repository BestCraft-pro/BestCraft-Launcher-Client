package ru.minelab.launcher.ui;

import org.junit.jupiter.api.Test;
import ru.minelab.launcher.config.LauncherConfig.HomeBackground;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArtworkTest {
    @Test void allDefaultScenesAreDistinctWithoutResourceFiles() {
        assertTrue(LauncherTheme.artwork("absent.png").isEmpty());
        var previews = new HashSet<Integer>();
        for (var scene : HomeBackground.values()) {
            BufferedImage image = DefaultArtwork.background(scene);
            int width = image.getWidth(), height = image.getHeight();
            assertTrue(width >= height);
            assertTrue(previews.add(Arrays.hashCode(image.getRGB(0, 0, width, height, null, 0, width))),
                    scene.name());
        }
        var badge = DefaultArtwork.badge();
        assertNotEquals(badge.getRGB(0, 0), badge.getRGB(48, 34));
    }

    @Test void packagedArtworkMatchesLocalFilesAndOfficialSetIsComplete() throws IOException {
        boolean official = Boolean.getBoolean("bestcraft.official");
        for (String name : List.of("bestcraft-logo.png", "grass-block.jpg", "cabin.png",
                "winter-lake.png", "campfire.png", "fireplace.png")) {
            Path file = Path.of("src/main/resources/ui", name);
            if (official) assertTrue(Files.isRegularFile(file), "Missing official artwork: " + name);
            try (var packaged = getClass().getResourceAsStream("/ui/" + name)) {
                if (!Files.isRegularFile(file)) {
                    assertNull(packaged, "Stale resource, run mvn clean: " + name);
                    continue;
                }
                assertNotNull(packaged, name);
                assertArrayEquals(Files.readAllBytes(file), packaged.readAllBytes(), name);
                assertTrue(LauncherTheme.artwork(name).isPresent(), name);
            }
        }
        if (official) assertTrue(Files.size(Path.of("packaging/windows/bclauncher.ico")) > 0);
    }
}

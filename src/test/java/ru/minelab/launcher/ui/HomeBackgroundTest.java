package ru.minelab.launcher.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.config.LauncherConfig.HomeBackground;

import javax.swing.*;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class HomeBackgroundTest {
    @Test void oldAndUnknownBackgroundsUseCabinAndSelectionSurvivesRestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{}");
        assertEquals(HomeBackground.CABIN, ConfigStore.loadOrCreate(dir).homeBackground);
        Files.writeString(file, "{\"homeBackground\":\"UNKNOWN\",\"nightCamp\":true}");
        var config = ConfigStore.loadOrCreate(dir);
        assertEquals(HomeBackground.CABIN, config.homeBackground);
        config.homeBackground = HomeBackground.FIREPLACE;
        ConfigStore.save(dir, config);
        var reloaded = ConfigStore.loadOrCreate(dir);
        assertEquals(HomeBackground.FIREPLACE, reloaded.homeBackground);
        assertTrue(reloaded.nightCamp);
    }

    @Test void onlySuccessfulSaveChangesTheVisibleSceneWithoutResizing() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(true);
            var ui = new LauncherPanel(LauncherConfig.defaults(), LauncherTheme.logo(64));
            var root = new JRootPane();
            root.setContentPane(ui);
            try {
                ui.camp.setSize(LauncherTheme.scaledSize(900, 620));
                int cabin = sample(ui.camp);
                ui.sheets.settings();
                assertTrue(ui.sheets.getPreferredSize().height <= ui.camp.getHeight());
                assertTrue(choice(ui.sheets, HomeBackground.CABIN).isSelected());
                choice(ui.sheets, HomeBackground.FIREPLACE).doClick(0);
                ui.sheets.close();
                assertEquals(HomeBackground.CABIN, ui.config.homeBackground);

                ui.sheets.settings();
                choice(ui.sheets, HomeBackground.CAMPFIRE).doClick(0);
                ui.saveAppearance = () -> false;
                root.getDefaultButton().doClick(0);
                assertTrue(ui.sheets.isVisible());
                assertEquals(HomeBackground.CABIN, ui.config.homeBackground);
                assertEquals(cabin, sample(ui.camp));

                ui.saveAppearance = () -> true;
                root.getDefaultButton().doClick(0);
                assertFalse(ui.sheets.isVisible());
                assertEquals(HomeBackground.CAMPFIRE, ui.config.homeBackground);
                int campfire = sample(ui.camp);
                assertNotEquals(cabin, campfire);
                ui.sheets.settings();
                assertTrue(choice(ui.sheets, HomeBackground.CAMPFIRE).isSelected());
                choice(ui.sheets, HomeBackground.FIREPLACE).doClick(0);
                root.getDefaultButton().doClick(0);
                assertEquals(HomeBackground.FIREPLACE, ui.config.homeBackground);
                int fireplace = sample(ui.camp);
                assertNotEquals(campfire, fireplace);
                assertNotEquals(cabin, fireplace);
                ui.sheets.settings();
                choice(ui.sheets, HomeBackground.WINTER_LAKE).doClick(0);
                root.getDefaultButton().doClick(0);
                assertEquals(HomeBackground.WINTER_LAKE, ui.config.homeBackground);
                assertNotEquals(cabin, sample(ui.camp));
            } finally {
                ui.servers.close();
            }
        });
    }

    private static JToggleButton choice(Container parent, HomeBackground background) {
        for (var child : parent.getComponents()) {
            if (child instanceof JToggleButton button && background.name().equals(button.getActionCommand()))
                return button;
            if (child instanceof Container container) {
                var match = choice(container, background);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static int sample(CampScene scene) {
        scene.doLayout();
        var image = new BufferedImage(scene.getWidth(), scene.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        scene.printAll(graphics);
        graphics.dispose();
        return image.getRGB(image.getWidth() * 4 / 5, image.getHeight() / 2);
    }
}

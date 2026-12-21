package ru.minelab.launcher;

import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.ui.LauncherFrame;
import ru.minelab.launcher.ui.LauncherTheme;

import javax.swing.SwingUtilities;
import java.nio.file.Path;

public final class BCLauncher {
    private BCLauncher() {
    }

    public static void main(String[] args) {
        System.setProperty("apple.awt.application.name", "BCLauncher");
        LauncherTheme.prepareArtwork();
        SwingUtilities.invokeLater(() -> {
            try {
                Path configDir = ConfigStore.defaultConfigDir();
                LauncherConfig config = ConfigStore.loadOrCreate(configDir);
                LauncherTheme.install(config.darkTheme);
                new LauncherFrame(configDir, config).setVisible(true);
            } catch (Exception exception) {
                exception.printStackTrace();
            }
        });
    }
}

package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatClientProperties;
import org.junit.jupiter.api.Test;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.LoaderType;
import ru.minelab.launcher.minecraft.MinecraftVersion;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.JList;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LauncherPanelTest {
    @Test void minimumHeightLeavesRoomForBuildControlAndDisablesChangesWhilePlaying() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(true);
            var ui = new LauncherPanel(LauncherConfig.defaults(), LauncherTheme.logo(64));
            ui.setVersions(List.of(version()), "");
            ui.setBusy(false);
            for (var width : List.of(900, 1100, 1440)) {
                ui.camp.setSize(width, 592);
                ui.camp.doLayout();
                var controls = List.of(ui.camp.home, ui.camp.builds, ui.camp.catalog, ui.camp.servers,
                        ui.camp.friends, ui.camp.transfer, ui.camp.performance, ui.settings);
                for (int i = 1; i < controls.size(); i++) {
                    var before = controls.get(i - 1);
                    var next = controls.get(i);
                    assertTrue(before.getY() + before.getHeight() <= next.getY(), next.getText());
                    assertTrue(next.getHeight() > 0);
                    assertEquals(before.getX(), next.getX());
                    assertEquals(before.getWidth(), next.getWidth());
                }
                assertTrue(ui.settings.getY() + ui.settings.getHeight() < ui.camp.time.getY());
                assertTrue(ui.camp.profile.getX() + ui.camp.profile.getWidth() < ui.camp.minimize.getX());
                assertTrue(ui.play.getX() >= ui.camp.home.getX() + ui.camp.home.getWidth());
                assertTrue(ui.camp.active.getX() > ui.play.getX() + ui.play.getWidth());
                assertEquals(ui.play.getY(), ui.camp.active.getY());
                assertTrue(ui.play.getY() > ui.camp.profile.getY() + ui.camp.profile.getHeight());
                for (var item : ui.camp.getComponents()) {
                    assertTrue(item.getHeight() > 0 && item.getWidth() > 0);
                    assertTrue(ui.camp.getBounds().contains(item.getBounds()));
                    for (var other : ui.camp.getComponents()) {
                        if (item != other) assertFalse(item.getBounds().intersects(other.getBounds()));
                    }
                }
            }
            ui.setBusy(true);
            ui.gameStarted();
            assertFalse(ui.importBuild.isEnabled());
            assertFalse(ui.camp.transfer.isEnabled());
            assertFalse(ui.camp.performance.isEnabled());
            assertFalse(ui.camp.folder.isEnabled());
            assertFalse(ui.camp.download.isEnabled());
            assertFalse(ui.camp.builds.isEnabled());
            assertFalse(ui.play.isEnabled());
            ui.setBusy(false);
            assertTrue(ui.importBuild.isEnabled());
            assertTrue(ui.camp.friends.isEnabled());
            ui.servers.close();
        });
    }

    @Test void importSizeUsesCorrectUnits() {
        assertEquals("1.0 КБ", ImportDialog.pretty(1024));
        assertEquals("1.5 МБ", ImportDialog.pretty(1572864));
        assertEquals("2.0 ГБ", ImportDialog.pretty(2147483648L));
    }

    @Test
    void emptyManifestOffersRetryWithoutLosingNickname() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(false);
            LauncherPanel panel = new LauncherPanel(LauncherConfig.defaults(), LauncherTheme.logo(64));
            panel.setBusy(true);
            panel.nickname.setText("BestCraft");
            assertFalse(panel.play.isEnabled());
            assertEquals("Загрузка…", emptyVersionLabel(panel));

            panel.setBusy(false);
            assertFalse(panel.versions.isEnabled());
            assertTrue(panel.play.isEnabled());
            assertEquals("Повторить", panel.play.getText());
            assertEquals("Нет версий", emptyVersionLabel(panel));

            panel.setBusy(true);
            panel.versions.addItem(version());
            panel.setBusy(false);
            assertEquals("BestCraft", panel.nickname.getText());
            assertTrue(panel.versions.isEnabled());
            assertEquals("Играть", panel.play.getText());

            panel.setBusy(true);
            assertFalse(panel.nickname.isEnabled());
            assertFalse(panel.settings.isEnabled());
            assertFalse(panel.play.isEnabled());
            panel.setBusy(false);
        });
    }

    @Test
    void selectsReleaseByDefaultAndRestoresHistoricalVersion() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(false);
            LauncherPanel panel = new LauncherPanel(LauncherConfig.defaults(), LauncherTheme.logo(64));
            var alpha = new MinecraftVersion("a1.2.6", "old_alpha", "", "", "");
            var snapshot = new MinecraftVersion("24w14a", "snapshot", "", "", "");
            var catalog = java.util.List.of(snapshot, version(), alpha);
            panel.setVersions(catalog, "");
            panel.setBusy(false);
            assertEquals(version(), panel.versions.getSelectedItem());
            assertTrue(panel.download.isEnabled());
            panel.setVersions(catalog, alpha.id());
            assertEquals(alpha, panel.versions.getSelectedItem());
            assertEquals(LauncherPanel.VersionGroup.ALPHA, panel.group.getSelectedItem());
            panel.group.setSelectedItem(LauncherPanel.VersionGroup.SNAPSHOT);
            assertEquals(snapshot, panel.versions.getSelectedItem());
            panel.setBusy(true);
            assertFalse(panel.download.isEnabled());
            assertFalse(panel.mods.isEnabled());
            panel.setBusy(false);
        });
    }

    @Test
    void themeChangeKeepsSelectionAndDefaultAction() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(false);
            LauncherPanel panel = new LauncherPanel(LauncherConfig.defaults(), LauncherTheme.logo(64));
            JRootPane root = new JRootPane();
            root.setContentPane(panel);
            root.setDefaultButton(panel.play);
            panel.versions.addItem(version());
            panel.loaders.setSelectedItem(LoaderType.FORGE_OPTIFINE);
            panel.setBusy(false);
            panel.showNicknameError();
            assertEquals("error", panel.nickname.getClientProperty(FlatClientProperties.OUTLINE));
            panel.nickname.setText("Player_01");
            assertNull(panel.nickname.getClientProperty(FlatClientProperties.OUTLINE));

            assertTrue(panel.sheets.isVisible());
            assertEquals("Сохранить ник", root.getDefaultButton().getText());
            root.getDefaultButton().doClick(0);
            assertFalse(panel.sheets.isVisible());
            for (boolean dark : new boolean[]{true, false}) {
                LauncherTheme.install(dark);
                panel.updateThemeButton(dark);
                SwingUtilities.updateComponentTreeUI(root);
                assertEquals("Player_01", panel.nickname.getText());
                assertEquals(version(), panel.versions.getSelectedItem());
                assertEquals(LoaderType.FORGE_OPTIFINE, panel.loaders.getSelectedItem());
                assertSame(panel.play, root.getDefaultButton());
                assertEquals("Играть", panel.play.getText());
                assertNotNull(panel.play.getIcon());
            }
        });
    }

    @Test
    void cancelProfileKeepsLastNicknameAndRestoresPlay() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(false);
            LauncherPanel panel = new LauncherPanel(LauncherConfig.defaults(), LauncherTheme.logo(64));
            JRootPane root = new JRootPane();
            root.setContentPane(panel);
            root.setDefaultButton(panel.play);
            panel.setBusy(false);
            panel.nickname.setText("Explorer");
            panel.editNickname();
            panel.nickname.setText("?");
            root.getDefaultButton().doClick(0);
            assertTrue(panel.sheets.isVisible());
            assertEquals("error", panel.nickname.getClientProperty(FlatClientProperties.OUTLINE));
            panel.getActionForKeyStroke(KeyStroke.getKeyStroke("ESCAPE")).actionPerformed(null);
            assertFalse(panel.sheets.isVisible());
            assertEquals("Explorer", panel.nickname.getText());
            assertEquals("Explorer", panel.camp.profile.getText());
            assertNull(panel.nickname.getClientProperty(FlatClientProperties.OUTLINE));
            assertSame(panel.play, root.getDefaultButton());
        });
    }

    @Test
    void serverMenuEnterOpensSidePanelAndEscapeRestoresHome() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(false);
            LauncherConfig config = LauncherConfig.defaults();
            config.animations = false;
            LauncherPanel panel = new LauncherPanel(config, LauncherTheme.logo(64));
            panel.setVersions(List.of(version()), version().id());
            panel.setBusy(false);
            panel.play.addActionListener(e -> fail("Navigation must not start Minecraft"));
            var enter = KeyStroke.getKeyStroke("ENTER");
            assertEquals(JComponent.WHEN_FOCUSED, panel.camp.servers.getConditionForKeyStroke(enter));
            panel.camp.servers.getActionForKeyStroke(enter).actionPerformed(null);
            assertTrue(panel.camp.isVisible());
            assertSame(panel.camp, panel.play.getParent());
            assertTrue(panel.servers.isVisible());
            assertTrue(panel.camp.servers.isSelected());
            assertFalse(panel.camp.home.isSelected());
            assertFalse(panel.camp.selected.isVisible());
            panel.setSize(LauncherTheme.scaledSize(900, 590));
            layoutTree(panel);
            assertTrue(panel.servers.getX() >= panel.play.getX() + panel.play.getWidth());
            assertFalse(panel.servers.getBounds().intersects(panel.camp.active.getBounds()));
            assertFalse(panel.servers.getBounds().intersects(panel.camp.close.getBounds()));
            assertNull(panel.servers.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke("pressed 2")));
            panel.getActionForKeyStroke(KeyStroke.getKeyStroke("ESCAPE")).actionPerformed(null);
            assertFalse(panel.servers.isVisible());
            assertTrue(panel.camp.selected.isVisible());
            assertTrue(panel.camp.home.isSelected());
            panel.showServers();
            panel.camp.home.doClick(0);
            assertFalse(panel.servers.isVisible());
            panel.showServers();
            panel.servers.back.doClick(0);
            assertTrue(panel.camp.isVisible());
            assertSame(panel.camp, panel.play.getParent());
            assertEquals(version(), panel.versions.getSelectedItem());
        });
    }

    @Test
    void assemblyControlsFitMinimumWindowAndLockDuringGameOperations() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (boolean dark : new boolean[]{false, true}) {
                LauncherTheme.install(dark);
                LauncherConfig config = LauncherConfig.defaults();
                String primaryId = config.activeInstanceId();
                String name = "Сборка с длинным названием ".repeat(20);
                String secondId = config.createInstance(name);
                var snapshot = new MinecraftVersion("24w14a", "snapshot", "", "", "");
                LauncherPanel panel = new LauncherPanel(config, LauncherTheme.logo(64));
                panel.nickname.setText("BestCraft");
                panel.setInstances(config.instanceChoices(), primaryId);
                panel.setVersions(List.of(version(), snapshot), version().id());

                panel.setInstances(config.instanceChoices(), secondId);
                panel.restoreVersion(snapshot.id());
                assertEquals(secondId, ((LauncherConfig.InstanceChoice) panel.instances.getSelectedItem()).id());
                assertEquals(snapshot, panel.versions.getSelectedItem());
                assertEquals(LauncherPanel.VersionGroup.SNAPSHOT, panel.group.getSelectedItem());
                assertEquals("BestCraft", panel.nickname.getText());

                panel.setSize(LauncherTheme.scaledSize(890, 580));
                layoutTree(panel);
                assertTrue(panel.camp.isVisible());
                assertTrue(panel.play.isVisible());
                assertTrue(panel.play.getHeight() >= LauncherTheme.px(46));
                assertEquals(panel.play.getSize(), panel.play.getVisibleRect().getSize());
                assertTrue(panel.play.isFocusable());
                panel.sheets.editor();
                layoutTree(panel);
                for (JComponent control : List.of(panel.instances, panel.manageInstances, panel.loaders, panel.mods, panel.versions)) {
                    String description = control.getClass().getSimpleName() + " "
                            + control.getAccessibleContext().getAccessibleName();
                    assertTrue(control.getWidth() > 0 && control.getHeight() >= LauncherTheme.px(46),
                            () -> description + " " + control.getSize());
                    assertEquals(control.getSize(), control.getVisibleRect().getSize(), description);
                    assertTrue(control.isFocusable());
                }

                panel.setBusy(true);
                assertFalse(panel.instances.isEnabled());
                assertFalse(panel.manageInstances.isEnabled());
                assertFalse(panel.settings.isEnabled());
                assertTrue(panel.theme.isEnabled());
                panel.setBusy(false);
                assertTrue(panel.instances.isEnabled());
                assertTrue(panel.manageInstances.isEnabled());
            }
        });
    }

    @Test
    void playKeyPaintsItsIconAndCaptionAndMovesDownOnPress() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (boolean dark : new boolean[]{true, false}) {
                LauncherTheme.install(dark);
                LaunchButton play = new LaunchButton();
                play.setSize(play.getPreferredSize());
                int ink = UIManager.getColor("BC.playInk").getRGB();
                int mid = play.getWidth() / 2;
                int iconStart = play.getWidth() - LauncherTheme.px(56);
                play.describe("Основная", "1.21.1 Fabric");
                assertTrue(play.getAccessibleContext().getAccessibleDescription().contains("1.21.1 Fabric"));
                for (boolean down : new boolean[]{false, true}) {
                    play.getModel().setArmed(down);
                    play.getModel().setPressed(down);
                    BufferedImage image = new BufferedImage(play.getWidth(), play.getHeight(), BufferedImage.TYPE_INT_ARGB);
                    var g = image.createGraphics();
                    play.paint(g);
                    g.dispose();
                    assertEquals(down, image.getRGB(mid, 0) == 0);
                    assertEquals(0, image.getRGB(0, 0));
                    assertEquals(0, image.getRGB(play.getWidth() - 1, 0));
                    assertTrue(hasInk(image, ink, iconStart, play.getWidth()), "Play icon on the right");
                    assertTrue(hasInk(image, GameStyle.TEXT.getRGB(), 0, mid), "Play label on the left");
                    assertNotEquals(image.getRGB(mid, 7), image.getRGB(mid, play.getHeight() - 7));
                }
            }
        });
    }

    @Test void selectingBuildAndVersionUpdatesLaunchDetailsWithoutStartingGame() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LauncherTheme.install(true);
            var config = LauncherConfig.defaults();
            String id = config.createInstance("Техническая");
            var panel = new LauncherPanel(config, LauncherTheme.logo(64));
            panel.play.addActionListener(e -> fail("Navigation must not start Minecraft"));
            panel.setInstances(config.instanceChoices(), id);
            panel.setVersions(List.of(version()), version().id());
            panel.loaders.setSelectedItem(LoaderType.FABRIC);
            panel.setBusy(false);
            assertEquals("Техническая · 1.21.11 Fabric", panel.play.getAccessibleContext().getAccessibleDescription());
            panel.camp.active.doClick(0);
            assertTrue(panel.sheets.isVisible());
            panel.sheets.close();
            panel.camp.builds.doClick(0);
            assertTrue(panel.sheets.isVisible());
            panel.sheets.close();
            panel.servers.close();
        });
    }

    private static boolean hasInk(BufferedImage image, int ink, int x1, int x2) {
        for (int x = x1; x < x2; x++) {
            for (int y = 0; y < image.getHeight(); y++) {
                if (image.getRGB(x, y) == ink) return true;
            }
        }
        return false;
    }

    private static void layoutTree(Container container) {
        container.doLayout();
        for (Component component : container.getComponents()) {
            if (component instanceof Container child) layoutTree(child);
        }
    }

    private static String emptyVersionLabel(LauncherPanel panel) {
        return ((JLabel) panel.versions.getRenderer().getListCellRendererComponent(
                new JList<>(), null, -1, false, false)).getText();
    }

    private static MinecraftVersion version() {
        return new MinecraftVersion("1.21.11", "release", "", "", "");
    }
}

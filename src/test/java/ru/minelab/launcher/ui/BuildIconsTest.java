package ru.minelab.launcher.ui;

import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

class BuildIconsTest {
    @Test void returnsRequestedScaleAndPaintsEachBuildIcon() {
        for (int kind = 0; kind < 3; kind++) {
            Icon icon = BuildIcons.icon(kind, 32);
            assertEquals(LauncherTheme.px(32), icon.getIconWidth());
            assertEquals(LauncherTheme.px(32), icon.getIconHeight());
            BufferedImage canvas = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            icon.paintIcon(null, canvas.getGraphics(), 0, 0);
            long visiblePixels = 0;
            for (int y = 0; y < canvas.getHeight(); y++) {
                for (int x = 0; x < canvas.getWidth(); x++) {
                    if ((canvas.getRGB(x, y) >>> 24) != 0) visiblePixels++;
                }
            }
            assertTrue(visiblePixels > icon.getIconWidth() * icon.getIconHeight() / 4,
                    "Icon " + kind + " should paint an identifiable solid cube");
        }
    }

    @Test void primaryBlockHasGrassAboveTexturedSoilAndTransparentCorners() {
        for (int size : new int[]{24, 40, 42, 84}) {
            BufferedImage block = render(BuildIcons.icon(0, size));
            int w = block.getWidth();
            assertEquals(0, block.getRGB(0, 0) >>> 24);
            assertEquals(0, block.getRGB(w - 1, w - 1) >>> 24);
            var grass = new java.awt.Color(block.getRGB(w / 2, w / 6));
            assertTrue(grass.getGreen() > grass.getRed());
            var soil = new java.util.HashSet<Integer>();
            for (int y = w / 2; y < w * 3 / 4; y++) {
                for (int x = w / 4; x < w * 3 / 4; x++) soil.add(block.getRGB(x, y));
            }
            assertTrue(soil.size() > 15);
        }
    }

    @Test void cyclesIconsForEveryBuildIndex() {
        BufferedImage base = render(BuildIcons.icon(0, 32));
        assertEquals(java.util.Arrays.hashCode(base.getRGB(0, 0, 32, 32, null, 0, 32)),
                java.util.Arrays.hashCode(render(BuildIcons.icon(3, 32)).getRGB(0, 0, 32, 32, null, 0, 32)));
    }

    private static BufferedImage render(Icon icon) {
        BufferedImage image = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(),
                BufferedImage.TYPE_INT_ARGB);
        icon.paintIcon(null, image.getGraphics(), 0, 0);
        return image;
    }
}

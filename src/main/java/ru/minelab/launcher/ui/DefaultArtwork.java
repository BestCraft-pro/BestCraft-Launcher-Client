package ru.minelab.launcher.ui;

import ru.minelab.launcher.config.LauncherConfig.HomeBackground;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.Random;

/** Small, deterministic landscapes for builds without the optional illustrations. */
final class DefaultArtwork {
    private DefaultArtwork() {}

    static BufferedImage badge() {
        var image = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x48248a));
        g.fillRect(0, 0, 96, 96);
        g.setColor(Color.WHITE);
        g.fillPolygon(new int[]{48, 74, 48, 22}, new int[]{20, 33, 46, 33}, 4);
        g.fillPolygon(new int[]{22, 45, 45, 22}, new int[]{39, 51, 77, 65}, 4);
        g.setColor(new Color(0xcab4ff));
        g.fillPolygon(new int[]{51, 74, 74, 51}, new int[]{51, 39, 65, 77}, 4);
        g.dispose();
        return image;
    }

    static BufferedImage background(HomeBackground scene) {
        int width = scene == HomeBackground.CAMPFIRE ? 180 : 320;
        var image = new BufferedImage(width, 180, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        Color horizon = new Color(switch (scene) {
            case CABIN -> 0xe9a173;
            case WINTER_LAKE -> 0x7adad8;
            case CAMPFIRE -> 0x8372c6;
            case FIREPLACE -> 0xef6953;
        });
        g.setPaint(new GradientPaint(0, 0, new Color(0x121937), 0, 116, horizon));
        g.fillRect(0, 0, width, 180);
        Random stars = new Random(409);
        g.setColor(new Color(0xffefd5));
        for (int i = 0; i < 100; i++) g.fillRect(stars.nextInt(width), stars.nextInt(78), 1, 1);
        int sun = width * 2 / 3;
        g.fillRect(sun - 11, 42, 22, 22);
        for (int layer = 0; layer < 3; layer++) {
            g.setColor(new Color(21, 29, 60, 90 + layer * 50));
            for (int x = 0; x < width; x += 3) {
                int y = 80 + 18 * layer + (int) (12 * Math.sin(x * .045 + layer)
                        + 6 * Math.cos(x * .097 - layer));
                g.fillRect(x, y, 3, 180 - y);
            }
        }
        g.setPaint(new GradientPaint(0, 126, horizon.darker(), 0, 180, new Color(0x11172d)));
        g.fillRect(0, 126, width, 54);
        g.setColor(new Color(255, 237, 199, 110));
        for (int y = 126; y < 170; y += 3) {
            g.fillRect(sun - 16 + stars.nextInt(18), y, 6 + stars.nextInt(20), 1);
        }
        g.setColor(new Color(0x0d152b));
        for (int x = 0; x < width; x += 9) {
            if (Math.abs(x - sun) < 44) continue;
            int base = 136 + stars.nextInt(20);
            int height = 20 + stars.nextInt(40);
            g.fillRect(x, base - height, 3, 180);
            for (int i = 1; i < height / 3; i++) {
                int half = i / 2 + i % 4;
                g.fillRect(x - half, base - height + i * 3, 2 * half + 3, 3);
            }
            g.fillRect(x, base, 10, 180 - base);
        }
        if (scene == HomeBackground.CABIN) {
            g.fillRect(sun + 16, 102, 36, 27);
            for (int i = 0; i < 8; i++) g.fillRect(sun + 31 - i * 3, 88 + i * 2, 6 + i * 6, 2);
            g.setColor(new Color(0xffce70));
            for (int x = 21; x < 36; x += 6) g.fillRect(sun + x, 111, 4, 8);
        }
        g.dispose();
        return image;
    }
}

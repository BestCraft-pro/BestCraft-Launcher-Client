package ru.minelab.launcher.ui;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.Objects;

import static ru.minelab.launcher.ui.LauncherTheme.px;

/** Fonts are loaded once, independent of FlatLaf theme changes. */
final class GameStyle {
    static final Color TEXT = new Color(0xfafafe);
    static final Color MUTED = new Color(0xc8cad6);
    static final Color VIOLET = new Color(0xb28aff);
    static final Color CANVAS = new Color(0x0d0e12);
    static final Color PANEL = new Color(0x191a20);
    private static final Font PIXEL = load("PixelifySans");
    private static final Font RUBIK = load("Rubik");
    private static final Font SEMIBOLD = load("Rubik-SemiBold");
    private static boolean pixel;

    private GameStyle() {}

    private static Font load(String name) {
        try (var data = GameStyle.class.getResourceAsStream("/ui/fonts/" + name + ".ttf")) {
            return Font.createFont(Font.TRUETYPE_FONT, Objects.requireNonNull(data));
        } catch (IOException | FontFormatException | NullPointerException failure) {
            return new Font(Font.SANS_SERIF, Font.PLAIN, 14);
        }
    }

    static void usePixel(boolean enabled) {
        pixel = enabled;
    }

    static Font heading(int size) {
        return pixel ? PIXEL.deriveFont(px(size) * 1.1f) : body(size, true);
    }

    static void accent(Graphics2D g, int w, int h, int radius, boolean hover, boolean down) {
        Color top = new Color(down ? 0x8550e9 : hover ? 0xab80ff : 0xa476fb);
        Color bottom = new Color(down ? 0x7340ce : hover ? 0x8050e7 : 0x7442dc);
        g.setPaint(new GradientPaint(0, 0, top, 0, h, bottom));
        g.fillRoundRect(0, 0, w, h, radius * 2, radius * 2);
        g.setColor(new Color(255, 255, 255, 32));
        g.drawRoundRect(0, 0, w - 1, h - 1, radius * 2, radius * 2);
    }

    static void focus(Graphics2D g, int w, int h, int radius) {
        int pad = px(3);
        g.setStroke(new BasicStroke(px(1)));
        g.setColor(new Color(255, 255, 255, 195));
        g.drawRoundRect(pad, pad, w - 2 * pad - 1, h - 2 * pad - 1, radius * 2, radius * 2);
    }

    static Font body(int size, boolean bold) {
        return (bold ? SEMIBOLD : RUBIK).deriveFont((float) px(size));
    }

    static void smooth(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    static Icon avatar(int logicalSize) {
        return new Icon() {
            private final int[] colors = {0x292931, 0x47424b, 0x8c8084, 0xebc2b5, 0xf7ece1, 0x75b190};
            private final String[] face = {"21111112","23100132","22100122","11211211",
                    "45422454","40444404","14433441","11444411"};
            public int getIconWidth() { return px(logicalSize); }
            public int getIconHeight() { return getIconWidth(); }
            public void paintIcon(Component c, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                int size = getIconWidth();
                g.translate(x, y);
                for (int j = 0; j < 8; j++) for (int i = 0; i < 8; i++) {
                    g.setColor(new Color(colors[face[j].charAt(i) - '0']));
                    g.fillRect(i * size / 8, j * size / 8, (i + 1) * size / 8 - i * size / 8,
                            (j + 1) * size / 8 - j * size / 8);
                }
                g.dispose();
            }
        };
    }

    static void drawText(Graphics2D g, String value, int x, int y, int width) {
        FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(value) > width) {
            int end = value.length();
            int available = width - fm.stringWidth("…");
            while (end > 0 && fm.stringWidth(value.substring(0, end)) > available) end--;
            value = value.substring(0, end) + "…";
        }
        g.drawString(value, x, y + (fm.getAscent() - fm.getDescent()) / 2);
    }
}

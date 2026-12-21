package ru.minelab.launcher.ui;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.io.InputStream;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;

/** The primary build uses the supplied grass block artwork. Other builds can use local textures. */
final class BuildIcons {
    private static final AtomicReference<BufferedImage[]> CACHE = new AtomicReference<>();
    private static final List<Path> ROOTS = roots();
    private static final BufferedImage[] DEFAULTS = fallback();

    private BuildIcons() {}

    /**
     * Call once from the launcher startup worker before constructing the Swing UI.
     * If Minecraft is absent, authored fallback textures are used.
     */
    static void preload() {
        if (CACHE.get() != null) return;
        CACHE.compareAndSet(null, load());
    }

    static Icon icon(int index, int logicalSize) {
        int size = LauncherTheme.px(Math.max(16, logicalSize));
        BufferedImage[] textures = CACHE.get();
        if (textures == null) {
            textures = DEFAULTS;
        }
        BufferedImage[] current = textures;
        int kind = Math.floorMod(index, 3);
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }

            @Override public void paintIcon(java.awt.Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.translate(x, y);
                g.scale(size / 48.0, size / 48.0);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                cube(g, kind, current);
                g.dispose();
            }
        };
    }

    private static BufferedImage[] load() {
        BufferedImage tableTop = null, tableSide = null, tableFront = null, ore = null;
        for (Path root : ROOTS) {
            for (String version : List.of("1.21.11", "1.21.4", "1.20.1", "1.19.4", "1.18.2", "1.16.5", "1.12.2")) {
                Path jar = root.resolve("versions").resolve(version).resolve(version + ".jar");
                if (!Files.isRegularFile(jar)) continue;
                try (ZipFile zip = new ZipFile(jar.toFile())) {
                    tableTop = readZip(zip, "assets/minecraft/textures/block/crafting_table_top.png");
                    tableFront = readZip(zip, "assets/minecraft/textures/block/crafting_table_front.png");
                    tableSide = readZip(zip, "assets/minecraft/textures/block/crafting_table_side.png");
                    ore = readZip(zip, "assets/minecraft/textures/block/diamond_ore.png");
                    if (tableTop != null && tableSide != null && ore != null) break;
                } catch (IOException ignored) {
                    // A broken local version is skipped. The fallback stays available.
                }
            }
            if (tableTop != null && tableSide != null && ore != null) break;
        }
        BufferedImage[] authored = DEFAULTS;
        return new BufferedImage[] {
                authored[0],
                tableTop == null ? authored[1] : tableTop,
                ore == null ? authored[2] : ore,
                tableSide == null ? authored[3] : tableSide,
                tableFront == null ? authored[4] : tableFront
        };
    }

    private static BufferedImage grassBlock() {
        return LauncherTheme.artwork("grass-block.jpg").map(BuildIcons::cropBlock)
                .orElseGet(BuildIcons::defaultBlock);
    }

    private static BufferedImage defaultBlock() {
        var grass = texture(new Color(112, 184, 68), new Color(80, 152, 54), new Color(156, 207, 89), 0);
        var earth = texture(new Color(150, 97, 63), new Color(112, 71, 48), new Color(183, 132, 82), 0);
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 3 + (x * 7 % 5) / 2; y++) earth.setRGB(x, y, grass.getRGB(x, y));
        }
        var block = new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = block.createGraphics();
        drawCube(g, grass, earth, earth);
        g.dispose();
        return block;
    }

    private static BufferedImage cropBlock(BufferedImage source) {
        // The source is a complete illustration. Use its six edges as the icon silhouette.
        BufferedImage icon = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = icon.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.scale(128.0 / 476, 128.0 / 476);
            g.translate(-397, -162);
            g.setPaint(new java.awt.TexturePaint(source, new java.awt.Rectangle(0, 0,
                    source.getWidth(), source.getHeight())));
            g.fillPolygon(new int[]{422, 633, 847, 850, 638, 425},
                    new int[]{240, 167, 234, 534, 634, 540}, 6);
        } finally {
            g.dispose();
        }
        return icon;
    }

    private static BufferedImage readZip(ZipFile zip, String entry) {
        var item = zip.getEntry(entry);
        if (item == null || item.getSize() > 32768) return null;
        try (var stream = zip.getInputStream(item)) {
            return readPng(stream, 16);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static BufferedImage readPng(InputStream stream, int expectedSize) throws IOException {
        try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(stream)) {
            var reader = ImageIO.getImageReadersByFormatName("png").next();
            try {
                reader.setInput(input);
                return reader.getWidth(0) == expectedSize && reader.getHeight(0) == expectedSize
                        ? reader.read(0) : null;
            } finally {
                reader.dispose();
            }
        }
    }

    private static List<Path> roots() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", "");
        if (os.contains("mac")) return List.of(Path.of(home, "Library/Application Support/minecraft"));
        if (os.contains("win")) {
            String app = System.getenv("APPDATA");
            return app == null ? List.of() : List.of(Path.of(app, ".minecraft"));
        }
        return List.of(Path.of(home, ".minecraft"));
    }

    private static BufferedImage[] fallback() {
        BufferedImage tableTop = texture(new Color(162, 108, 61), new Color(139, 91, 52), new Color(85, 55, 37), 1);
        BufferedImage ore = texture(new Color(102, 119, 124), new Color(67, 82, 88), new Color(24, 178, 191), 2);
        return new BufferedImage[] {grassBlock(), tableTop, ore, tableTop, tableTop};
    }

    private static BufferedImage texture(Color top, Color side, Color dark, int type) {
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(top); g.fillRect(0, 0, 16, 16);
        int seed = 13 + type * 17;
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
            seed = (seed * 73 + 19) & 255;
            if (seed < 42) { g.setColor(side); g.fillRect(x, y, 1, 1); }
            else if (seed < 58) { g.setColor(dark); g.fillRect(x, y, 1, 1); }
        }
        if (type == 2) {
            g.setColor(new Color(56, 233, 225)); g.fillRect(3, 3, 3, 2);g.fillRect(11, 9, 3, 3);g.fillRect(7, 13, 2, 2);
        } else if (type == 1) {
            g.setColor(new Color(228, 172, 92));g.fillRect(2, 2, 3, 2);g.fillRect(10, 4, 3, 2);g.fillRect(6, 11, 4, 2);
        }
        g.dispose();
        return image;
    }

    private static void cube(Graphics2D g, int kind, BufferedImage[] textures) {
        if (kind == 0) {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(textures[0], 0, 0, 48, 48, null);
            return;
        }
        var top = textures[kind];
        var left = kind == 1 ? textures[4] : top;
        var right = kind == 1 ? textures[3] : top;
        drawCube(g, top, left, right);
    }

    private static void drawCube(Graphics2D g, BufferedImage top, BufferedImage left, BufferedImage right) {
        g.drawImage(top, new AffineTransform(1.3125, .75, -1.3125, .75, 24, 0), null);
        g.drawImage(left, new AffineTransform(1.3125, .75, 0, 1.5, 3, 12), null);
        g.drawImage(right, new AffineTransform(1.3125, -.75, 0, 1.5, 24, 24), null);
        g.setColor(new Color(8, 11, 19, 48));
        g.fill(new Polygon(new int[]{3, 24, 24, 3}, new int[]{12, 24, 48, 36}, 4));
        g.setColor(new Color(9, 7, 18, 110));
        g.fill(new Polygon(new int[]{24, 45, 45, 24}, new int[]{24, 12, 36, 48}, 4));
    }
}

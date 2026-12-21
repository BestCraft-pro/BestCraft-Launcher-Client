package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import com.formdev.flatlaf.util.UIScale;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.UIManager;
import javax.swing.border.Border;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Optional;

public final class LauncherTheme {
    static {
        FlatLaf.registerCustomDefaultsSource("ui");
    }

    private LauncherTheme() {
    }

    public static void prepareArtwork() {
        BuildIcons.preload();
        CampScene.preload();
    }

    public static void install(boolean dark) {
        if (dark) {
            FlatDarkLaf.setup();
        } else {
            FlatLightLaf.setup();
        }
    }

    static int px(int size) {
        return UIScale.scale(size);
    }

    static Dimension scaledSize(int width, int height) {
        return new Dimension(px(width), px(height));
    }

    static Border padding(int top, int left, int bottom, int right) {
        return BorderFactory.createEmptyBorder(px(top), px(left), px(bottom), px(right));
    }

    static void font(JComponent component, int style, int size) {
        component.setFont(UIManager.getFont("Label.font").deriveFont(style, (float) px(size)));
    }

    static Optional<BufferedImage> artwork(String name) {
        try (var stream = LauncherTheme.class.getResourceAsStream("/ui/" + name)) {
            return stream == null ? Optional.empty() : Optional.ofNullable(ImageIO.read(stream));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    static BufferedImage logo(int size) {
        BufferedImage logo = artwork("bestcraft-logo.png").orElseGet(DefaultArtwork::badge);
        BufferedImage result = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.fill(new Ellipse2D.Float(0, 0, size, size));
        g.setComposite(java.awt.AlphaComposite.SrcIn);
        int bleed = Math.max(1, size / 80);
        g.drawImage(logo, -bleed, -bleed, size + bleed * 2, size + bleed * 2, null);
        g.dispose();
        return result;
    }
}

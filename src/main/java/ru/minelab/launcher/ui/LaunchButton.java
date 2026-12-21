package ru.minelab.launcher.ui;

import javax.swing.*;
import java.awt.*;

import static ru.minelab.launcher.ui.GameStyle.*;
import static ru.minelab.launcher.ui.LauncherTheme.*;

/** The only default action on the home screen. The adjacent block opens the build selector. */
final class LaunchButton extends JButton {
    private String build = "", target = "";

    LaunchButton() {
        super("Играть", LauncherIcon.PLAY);
        setContentAreaFilled(false);
        setBorderPainted(false);
        setRolloverEnabled(true);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setPreferredSize(scaledSize(292, 66));
        setToolTipText("Открыть главное меню Minecraft");
        setFont(heading(18));
        setOpaque(false);
    }

    void describe(String name, String version) {
        target = version;
        build = name + " · " + version;
        getAccessibleContext().setAccessibleDescription(build);
        setToolTipText("Главное меню Minecraft · " + build);
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        smooth(g);
        boolean down = getModel().isPressed() && getModel().isArmed();
        int w = getWidth(), h = getHeight(), radius = px(18);
        if (down) g.translate(0, px(2));
        if (isEnabled()) accent(g, w, h, radius, getModel().isRollover(), down);
        else {
            g.setColor(new Color(0x44385e));
            g.fillRoundRect(0, 0, w, h, 2 * radius, 2 * radius);
        }
        boolean small = w < px(220);
        int inset = px(small ? 13 : 22);
        int side = small ? px(24) : Math.min(px(38), h - px(18));
        int right = getIcon() != null ? w - side - px(small ? 10 : 18) : w - inset;
        g.setColor(TEXT);
        g.setFont(heading(small ? 16 : 18));
        drawText(g, getText(), inset, h / 2 - (build.isEmpty() ? 0 : px(9)), right - inset - px(4));
        if (!build.isEmpty()) {
            g.setFont(body(12, false));
            String caption = g.getFontMetrics().stringWidth(build) <= right - inset - px(5) ? build : target;
            drawText(g, caption, inset, h / 2 + px(11), small ? w - 2 * inset : right - inset - px(5));
        }
        if (getIcon() != null) {
            g.setColor(new Color(255, 255, 255, getModel().isRollover() ? 56 : 36));
            int center = small ? h / 2 - px(9) : h / 2;
            g.fillRoundRect(right, center - side / 2, side, side, px(small ? 14 : 22), px(small ? 14 : 22));
            int icon = px(13);
            Graphics2D glyph = (Graphics2D) g.create();
            glyph.translate(right + (side - icon) / 2, center - icon / 2);
            glyph.scale(icon / (double) getIcon().getIconWidth(), icon / (double) getIcon().getIconHeight());
            getIcon().paintIcon(this, glyph, 0, 0);
            glyph.dispose();
        }
        if (isFocusOwner() && !getModel().isRollover()) {
            g.setColor(new Color(255, 255, 255, 172));
            g.drawRoundRect(0, 0, w - 1, h - 1, 2 * radius, 2 * radius);
        }
        g.dispose();
    }
}

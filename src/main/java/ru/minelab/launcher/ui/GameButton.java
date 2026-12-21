package ru.minelab.launcher.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

import static ru.minelab.launcher.ui.GameStyle.*;
import static ru.minelab.launcher.ui.LauncherTheme.px;

/** Small custom-painted Swing controls with normal button actions, focus and keyboard support. */
class GameButton extends JButton {
    enum Kind { MENU, ACCOUNT, TOOL, WINDOW, BUILD, RECENT, ROW }

    private final Kind kind;
    private String detail = "";

    GameButton(Kind kind, String title, Icon icon, Runnable action) {
        this.kind = kind;
        putClientProperty("html.disable", true);
        setText(title);
        setIcon(icon);
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder());
        setContentAreaFilled(false);
        setBorderPainted(false);
        setDefaultCapable(false);
        setRolloverEnabled(true);
        setForeground(TEXT);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        registerKeyboardAction(e -> doClick(0), KeyStroke.getKeyStroke("ENTER"), WHEN_FOCUSED);
        if (action != null) addActionListener(e -> action.run());
    }

    void describe(String title, String detail, Icon icon) {
        this.detail = detail;
        setIcon(icon);
        setText(title);
        getAccessibleContext().setAccessibleName(title + " " + detail);
        setToolTipText((kind == Kind.RECENT ? "Сервер " : "Сборка ") + title + " · " + detail);
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        int h = getHeight(), w = getWidth(), mid = h / 2;
        Graphics2D g = (Graphics2D) graphics.create();
        smooth(g);
        boolean hover = isEnabled() && getModel().isRollover();
        boolean down = getModel().isPressed() && getModel().isArmed();
        if (!isEnabled()) g.setComposite(AlphaComposite.SrcOver.derive(.53f));
        if (down) g.translate(0, px(1));
        int radius = switch (kind) {
            case ACCOUNT, BUILD -> px(17);
            case MENU -> px(14);
            case RECENT -> mid;
            default -> px(11);
        };
        if (kind == Kind.MENU && isSelected()) accent(g, w, h, radius, hover, down);
        else {
            Color surface = switch (kind) {
                case MENU, ROW -> isSelected() ? new Color(0x42335f) : hover ? new Color(0x2a2b33) : null;
                case ACCOUNT, WINDOW -> hover && getIcon() == LauncherIcon.CLOSE
                        ? new Color(0xb84859) : new Color(hover ? 0x36363f : 0x1d1e23);
                case TOOL -> new Color(hover ? 0x353640 : 0x202127);
                case BUILD -> new Color(hover ? 0x393a46 : 0x25262e);
                case RECENT -> new Color(255, 255, 255, hover ? 75 : 44);
            };
            if (surface != null) {
                g.setColor(surface);
                g.fillRoundRect(0, 0, w, h, radius * 2, radius * 2);
            }
        }
        if (isFocusOwner()) focus(g, w, h, Math.max(px(4), radius - px(3)));
        Color ink = isSelected() || hover || kind == Kind.ACCOUNT || kind == Kind.RECENT || kind == Kind.ROW
                ? TEXT : MUTED;
        g.setColor(ink);
        switch (kind) {
            case TOOL, WINDOW, BUILD -> {
                int side = (kind == Kind.BUILD) ? Math.min(px(40), h - px(14)) : px(16);
                glyph(g, (w - side) / 2, mid, side, false);
            }
            case MENU -> {
                glyph(g, px(15), mid, px(17), false);
                g.setFont(getFont());
                drawText(g, getText(), px(45), mid, w - px(50));
            }
            case ACCOUNT -> {
                glyph(g, px(6), mid, px(34), true);
                g.setFont(body(14, true));
                drawText(g, getText(), px(50), mid, w - px(80));
                int x = w - px(20);
                g.setStroke(new BasicStroke(px(1), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(MUTED);
                g.drawPolyline(new int[]{x - px(4), x, x + px(4)}, new int[]{mid - px(2), mid + px(2), mid - px(2)}, 3);
            }
            case RECENT -> {
                g.setFont(body(12, true));
                drawText(g, getText(), px(14), mid, w - px(28));
            }
            case ROW -> {
                int left = px(66);
                glyph(g, px(12), mid, px(40), false);
                g.setFont(body(14, true));
                drawText(g, getText(), left, mid - px(9), w - left - px(40));
                g.setFont(body(12, false));
                g.setColor(MUTED);
                drawText(g, detail, left, mid + px(10), w - left - px(40));
                if (isSelected()) LauncherIcon.CHECK.paintIcon(this, g, w - px(32), mid - px(9));
            }
        }
        g.dispose();
    }

    private void glyph(Graphics2D g, int x, int center, int side, boolean clip) {
        var icon = getIcon();
        if (icon == null || side <= 0) return;
        Graphics2D child = (Graphics2D) g.create();
        child.translate(x, center - side / 2);
        if (clip) child.clip(new RoundRectangle2D.Float(0, 0, side, side, px(16), px(16)));
        child.scale(side / (double) icon.getIconWidth(), side / (double) icon.getIconHeight());
        icon.paintIcon(this, child, 0, 0);
        child.dispose();
    }
}

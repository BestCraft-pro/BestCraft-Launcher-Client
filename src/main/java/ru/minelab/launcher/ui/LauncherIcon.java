package ru.minelab.launcher.ui;

import javax.swing.Icon;
import javax.swing.UIManager;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

import static ru.minelab.launcher.ui.LauncherTheme.px;

enum LauncherIcon implements Icon {
    HOME, MOD, FRIENDS, MONITOR, IMPORT, CLOSE, MINUS, BOX, BLOCK, SERVERS, GLOBE, TELEGRAM, MOON, SUN, SETTINGS, FOLDER, PLAYER, CUBE, LAYERS, PLAY, CHECK, ERROR, RETRY, ADD, JOIN, SEARCH, DOWNLOAD, COPY, STAR, STARRED, FILTER;

    @Override public int getIconWidth() { return px(18); }
    @Override public int getIconHeight() { return px(18); }

    @Override
    public void paintIcon(Component c, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.translate(x, y);
        g.scale(getIconWidth() / 24d, getIconHeight() / 24d);
        g.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(c instanceof GameButton ? c.getForeground() : switch (this) {
            case PLAYER, CUBE, LAYERS -> UIManager.getColor("BC.muted");
            case CHECK -> UIManager.getColor("BC.success");
            case ERROR -> UIManager.getColor("BC.error");
            case PLAY -> UIManager.getColor("BC.playInk");
            case STARRED -> UIManager.getColor("BC.gold");
            default -> c instanceof LaunchButton ? UIManager.getColor("BC.playInk") : c.getForeground();
        });
        switch (this) {
            case HOME -> g.draw(path(3, 10, 12, 2, 21, 10, 21, 21, 15, 21, 15, 14, 9, 14, 9, 21, 3, 21, 3, 10));
            case MOD -> {
                g.draw(path(3, 9, 3, 6, 9, 6, 9, 5));
                g.drawArc(9, 2, 6, 6, 0, 180);
                g.draw(path(15, 5, 15, 6, 19, 6, 19, 11));
                g.drawArc(16, 11, 6, 6, 90, -180);
                g.draw(path(19, 17, 19, 21, 3, 21, 3, 9));
            }
            case FRIENDS -> {
                g.drawOval(5, 3, 8, 8);
                g.drawArc(1, 14, 16, 12, 0, 180);
                g.drawArc(13, 3, 6, 8, 80, -160);
                g.drawArc(12, 14, 11, 12, 0, 70);
            }
            case MONITOR -> {
                g.drawRoundRect(2, 3, 20, 14, 2, 2);
                g.drawLine(12, 17, 12, 21);
                g.drawLine(8, 21, 16, 21);
            }
            case IMPORT -> {
                g.draw(path(10, 4, 20, 4, 20, 20, 10, 20));
                g.drawLine(2, 12, 14, 12);
                g.draw(path(9, 7, 14, 12, 9, 17));
            }
            case MINUS -> g.drawLine(5, 12, 19, 12);
            case CLOSE -> {
                g.drawLine(6, 6, 18, 18);
                g.drawLine(6, 18, 18, 6);
            }
            case STAR, STARRED -> {
                var star = path(12, 2, 15, 9, 22, 9, 17, 14, 19, 21, 12, 17, 5, 21, 7, 14, 2, 9, 9, 9, 12, 2);
                if (this == STARRED) g.fill(star);
                g.draw(star);
            }
            case FILTER -> {
                g.drawLine(3, 6, 21, 6);
                g.drawLine(6, 12, 18, 12);
                g.drawLine(10, 18, 14, 18);
            }
            case GLOBE -> {
                g.drawOval(2, 2, 20, 20);
                g.drawOval(8, 2, 8, 20);
                g.drawLine(2, 12, 22, 12);
            }
            case TELEGRAM -> g.fill(path(1, 11, 22, 3, 18, 22, 10, 16, 18, 8, 7, 14, 1, 11));
            case MOON -> {
                Path2D moon = new Path2D.Double();
                moon.moveTo(20.8, 14.3);
                moon.curveTo(16, 17, 7, 12, 10, 3);
                moon.curveTo(0, 5, 1, 21, 12, 21);
                moon.curveTo(16, 21, 19.5, 18.5, 20.8, 14.3);
                g.draw(moon);
            }
            case SUN -> {
                g.drawOval(7, 7, 10, 10);
                for (int i = 0; i < 8; i++) {
                    g.drawLine(12, 1, 12, 3);
                    g.rotate(Math.PI / 4, 12, 12);
                }
            }
            case SETTINGS -> {
                g.drawOval(9, 9, 6, 6);
                g.draw(path(10, 2, 14, 2, 15, 5, 17, 6, 20, 6, 22, 9, 20, 12,
                        22, 15, 20, 18, 17, 18, 15, 19, 14, 22, 10, 22, 9, 19, 7, 18,
                        4, 18, 2, 15, 4, 12, 2, 9, 4, 6, 7, 6, 9, 5, 10, 2));
            }
            case FOLDER -> g.draw(path(2, 19, 2, 5, 9, 5, 12, 8, 22, 8, 22, 19, 2, 19));
            case PLAYER, BLOCK, PLAY -> {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
                if (this == PLAYER) {
                    g.setColor(new Color(0x513b54));
                    g.fillRect(0, 0, 24, 24);
                    g.setColor(new Color(0xffc28f));
                    g.fillRect(0, 9, 24, 12);
                    g.fillRect(6, 6, 9, 6);
                    g.fillRect(6, 21, 12, 3);
                    g.setColor(new Color(0x34263f));
                    g.fillRect(6, 12, 3, 6);
                    g.fillRect(15, 12, 3, 6);
                    g.fillRect(9, 0, 12, 3);
                    g.fillRect(18, 3, 6, 3);
                } else if (this == BLOCK) {
                    g.setColor(new Color(0x946041));
                    g.fillRect(0, 0, 24, 24);
                    g.setColor(new Color(0x644338));
                    g.fillRect(0, 18, 8, 6);
                    g.fillRect(15, 12, 6, 6);
                    g.fillRect(9, 12, 3, 3);
                    g.setColor(new Color(0x548839));
                    g.fillRect(0, 0, 24, 9);
                    g.fillRect(3, 9, 6, 6);
                    g.fillRect(18, 9, 6, 3);
                    g.setColor(new Color(0x92d454));
                    g.fillRect(0, 0, 24, 3);
                    g.fillRect(9, 3, 6, 3);
                } else {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.fill(path(4, 2, 22, 12, 4, 22, 4, 2));
                }
            }
            case SERVERS -> {
                for (int row : new int[]{3, 13}) {
                    g.drawRect(2, row, 20, 8);
                    g.drawLine(6, row + 4, 8, row + 4);
                }
            }
            case BOX, CUBE -> {
                g.draw(path(12, 2, 21, 7, 21, 17, 12, 22, 3, 17, 3, 7, 12, 2));
                g.draw(path(3, 7, 12, 12, 21, 7));
                g.drawLine(12, 12, 12, 22);
                if (this == BOX) g.drawLine(7, 5, 16, 9);
            }
            case LAYERS -> {
                g.draw(path(2, 7, 12, 2, 22, 7, 12, 12, 2, 7));
                g.draw(path(2, 12, 12, 17, 22, 12));
                g.draw(path(2, 17, 12, 22, 22, 17));
            }
            case DOWNLOAD -> {
                g.drawLine(12, 3, 12, 15);
                g.draw(path(7, 10, 12, 15, 17, 10));
                g.draw(path(3, 15, 3, 20, 21, 20, 21, 15));
            }
            case ADD -> {
                g.drawLine(5, 12, 19, 12);
                g.drawLine(12, 5, 12, 19);
            }
            case JOIN -> {
                g.drawLine(4, 12, 20, 12);
                g.draw(path(13, 5, 20, 12, 13, 19));
            }
            case COPY -> {
                g.drawRoundRect(8, 8, 12, 13, 3, 3);
                g.draw(path(5, 16, 3, 16, 3, 3, 15, 3, 15, 5));
            }
            case SEARCH -> {
                g.drawOval(3, 3, 14, 14);
                g.drawLine(15, 15, 21, 21);
            }
            case CHECK -> {
                g.drawOval(2, 2, 20, 20);
                g.draw(path(7, 12, 11, 16, 17, 9));
            }
            case ERROR -> {
                g.drawOval(2, 2, 20, 20);
                g.drawLine(12, 7, 12, 13);
                g.fillOval(11, 16, 2, 2);
            }
            case RETRY -> {
                g.drawArc(3, 3, 18, 18, 180, 315);
                g.draw(path(3, 5, 3, 12, 10, 12));
            }
        }
        g.dispose();
    }

    private static Path2D path(int... points) {
        Path2D line = new Path2D.Double();
        line.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) {
            line.lineTo(points[i], points[i + 1]);
        }
        return line;
    }
}

package ru.minelab.launcher.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;

import static ru.minelab.launcher.ui.LauncherTheme.px;

/** The camp stays live while the ranking is open. */
final class GameDeck extends JLayeredPane {
    private final CampScene camp;
    private final ServerPanel ranking;

    GameDeck(CampScene camp, ServerPanel ranking) {
        this.camp = camp;
        this.ranking = ranking;
        add(camp, DEFAULT_LAYER);
        add(ranking, PALETTE_LAYER);
        ranking.setVisible(false);
    }

    void showRanking(boolean open) {
        ranking.setVisible(open);
        camp.home.setSelected(!open);
        camp.selected.setVisible(!open);
        camp.servers.setSelected(open);
        camp.updateAnimation();
        camp.revalidate();
        revalidate();
        repaint();
    }

    static int rankingLeft(int width) {
        return width - px(12) - Math.clamp(width / 2 - px(12), px(444), px(506));
    }

    @Override public void doLayout() {
        int left = rankingLeft(getWidth());
        camp.setBounds(0, 0, getWidth(), getHeight());
        ranking.setBounds(left, px(88), getWidth() - px(12) - left, getHeight() - px(100));
    }

    BufferedImage snapshot() {
        if (getWidth() <= 0 || getHeight() <= 0) return null;
        BufferedImage image = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        printAll(g);
        g.dispose();
        return image;
    }
}

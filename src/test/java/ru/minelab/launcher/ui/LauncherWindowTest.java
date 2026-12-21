package ru.minelab.launcher.ui;

import org.junit.jupiter.api.Test;

import java.awt.Dimension;
import java.awt.Rectangle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.minelab.launcher.ui.LauncherWindow.Edge.*;

class LauncherWindowTest {
    private final Rectangle initial = new Rectangle(80, 60, 1180, 700);
    private final Dimension minimum = new Dimension(900, 620);

    @Test void hitTestsAllCornersEdgesAndTheInteriorWithScaledInsets() {
        var expected = new LauncherWindow.Edge[][]{{NW, N, NE}, {W, NONE, E}, {SW, S, SE}};
        for (int margin : new int[]{8, 12, 16}) {
            int[] xs = {margin - 1, margin, 1180 - margin};
            int[] ys = {margin - 1, margin, 700 - margin};
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++)
                    assertEquals(expected[row][col], LauncherWindow.Edge.at(xs[col], ys[row], 1180, 700, margin));
            }
            assertEquals(NONE, LauncherWindow.Edge.at(1179 - margin, 699 - margin, 1180, 700, margin));
        }
    }

    @Test void backgroundDragCanCrossMonitorsWithoutChangingSizeOrMovingAnchor() {
        assertEquals(new Rectangle(-120, 10, 1180, 700), NONE.drag(initial, -200, -50, minimum));
        assertEquals(new Rectangle(100, 50, 1180, 700), NONE.drag(initial, 20, -10, minimum));
        assertEquals(new Rectangle(80, 60, 1180, 700), initial);
    }

    @Test void cornerDragsClampEachAxisAndKeepTheOppositeCornerFixed() {
        assertEquals(new Rectangle(360, 140, 900, 620), NW.drag(initial, 600, 300, minimum));
        assertEquals(new Rectangle(80, 140, 900, 620), NE.drag(initial, -600, 300, minimum));
        assertEquals(new Rectangle(360, 60, 900, 620), SW.drag(initial, 600, -300, minimum));
        assertEquals(new Rectangle(80, 60, 900, 620), SE.drag(initial, -600, -300, minimum));
        assertEquals(new Rectangle(-20, 140, 1280, 620), NW.drag(initial, -100, 300, minimum));
    }

    @Test void sideDragsIgnoreMovementAlongTheEdge() {
        assertEquals(new Rectangle(60, 60, 1200, 700), W.drag(initial, -20, 300, minimum));
        assertEquals(new Rectangle(80, 60, 1200, 700), E.drag(initial, 20, 300, minimum));
        assertEquals(new Rectangle(80, 50, 1180, 710), N.drag(initial, -300, -10, minimum));
        assertEquals(new Rectangle(80, 60, 1180, 710), S.drag(initial, -300, 10, minimum));
    }
}

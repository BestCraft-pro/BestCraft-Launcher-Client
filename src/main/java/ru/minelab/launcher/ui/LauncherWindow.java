package ru.minelab.launcher.ui;

import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

import static ru.minelab.launcher.ui.LauncherTheme.px;

/** Window gestures are local to the uncovered background. Child controls keep their own mouse events. */
final class LauncherWindow extends MouseAdapter {
    private final JFrame frame;
    private final JComponent surface;
    private Rectangle initial;
    private Point anchor;
    private Edge edge;

    static void install(JFrame frame, JComponent surface) {
        if (frame.isDisplayable() || !SwingUtilities.isDescendingFrom(surface, frame)) return;
        frame.setUndecorated(true);
        var gestures = new LauncherWindow(frame, surface);
        surface.addMouseListener(gestures);
        surface.addMouseMotionListener(gestures);
    }

    private LauncherWindow(JFrame frame, JComponent surface) {
        this.frame = frame;
        this.surface = surface;
    }

    private boolean maximized() {
        return (frame.getExtendedState() & Frame.MAXIMIZED_BOTH) != 0;
    }

    private Edge edgeAt(MouseEvent event) {
        if (!frame.isResizable() || maximized()) return Edge.NONE;
        return Edge.at(event.getX(), event.getY(), surface.getWidth(), surface.getHeight(), px(8));
    }

    @Override public void mouseMoved(MouseEvent event) {
        int type = edgeAt(event).cursor;
        if (surface.getCursor().getType() != type) surface.setCursor(Cursor.getPredefinedCursor(type));
    }

    @Override public void mouseExited(MouseEvent event) {
        if (anchor == null) surface.setCursor(null);
    }

    @Override public void mousePressed(MouseEvent event) {
        if (!SwingUtilities.isLeftMouseButton(event) || event.isPopupTrigger() || maximized()) return;
        edge = edgeAt(event);
        initial = frame.getBounds();
        anchor = event.getLocationOnScreen();
    }

    @Override public void mouseDragged(MouseEvent event) {
        if (anchor == null || maximized()) return;
        // The surface moves during the drag. Always measure from the same point on the screen.
        int dx = event.getXOnScreen() - anchor.x;
        int dy = event.getYOnScreen() - anchor.y;
        frame.setBounds(edge.drag(initial, dx, dy, frame.getMinimumSize()));
    }

    @Override public void mouseReleased(MouseEvent event) {
        if (!SwingUtilities.isLeftMouseButton(event)) return;
        anchor = null;
        surface.setCursor(null);
    }

    @Override public void mouseClicked(MouseEvent event) {
        if (event.getClickCount() != 2 || !SwingUtilities.isLeftMouseButton(event) || event.isPopupTrigger()
                || event.getY() >= px(72) || edgeAt(event) != Edge.NONE || !frame.isResizable()
                || !frame.getToolkit().isFrameStateSupported(Frame.MAXIMIZED_BOTH)) return;
        frame.setExtendedState(maximized() ? Frame.NORMAL : Frame.MAXIMIZED_BOTH);
    }

    enum Edge {
        NONE(0, 0, Cursor.DEFAULT_CURSOR),
        W(-1, 0, Cursor.W_RESIZE_CURSOR), E(1, 0, Cursor.E_RESIZE_CURSOR),
        N(0, -1, Cursor.N_RESIZE_CURSOR), S(0, 1, Cursor.S_RESIZE_CURSOR),
        NW(-1, -1, Cursor.NW_RESIZE_CURSOR), NE(1, -1, Cursor.NE_RESIZE_CURSOR),
        SW(-1, 1, Cursor.SW_RESIZE_CURSOR), SE(1, 1, Cursor.SE_RESIZE_CURSOR);

        private final int horizontal, vertical, cursor;

        Edge(int horizontal, int vertical, int cursor) {
            this.horizontal = horizontal;
            this.vertical = vertical;
            this.cursor = cursor;
        }

        static Edge at(int x, int y, int width, int height, int margin) {
            boolean left = x < margin, right = x >= width - margin;
            if (y < margin) return left ? NW : right ? NE : N;
            if (y >= height - margin) return left ? SW : right ? SE : S;
            return left ? W : right ? E : NONE;
        }

        Rectangle drag(Rectangle initial, int dx, int dy, Dimension minimum) {
            if (this == NONE) return new Rectangle(initial.x + dx, initial.y + dy, initial.width, initial.height);
            int width = Math.max(minimum.width, initial.width + horizontal * dx);
            int height = Math.max(minimum.height, initial.height + vertical * dy);
            int x = horizontal < 0 ? initial.x + initial.width - width : initial.x;
            int y = vertical < 0 ? initial.y + initial.height - height : initial.y;
            return new Rectangle(x, y, width, height);
        }
    }
}

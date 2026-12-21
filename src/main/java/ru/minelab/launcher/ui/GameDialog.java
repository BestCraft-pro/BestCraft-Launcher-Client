package ru.minelab.launcher.ui;

import javax.swing.*;
import java.awt.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

import static ru.minelab.launcher.ui.LauncherTheme.*;

/** Common Swing dialog controls. Project names, descriptions and errors are plain text. */
class GameDialog extends JDialog {
    private SwingWorker<?, ?> task;
    private boolean writing;
    final JLabel status = text(" ", 12, false);

    GameDialog(Window owner, String title, int width, int height) {
        super(owner, title, Dialog.ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setSize(scaledSize(width, height));
        setLocationRelativeTo(owner);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { closeDialog(); }
        });
        getRootPane().registerKeyboardAction(e -> closeDialog(), KeyStroke.getKeyStroke("ESCAPE"),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        status.setForeground(UIManager.getColor("BC.muted"));
    }

    private void closeDialog() {
        if (!writing) dispose();
    }

    @Override public void dispose() {
        if (task != null && !writing) task.cancel(true);
        task = null;
        super.dispose();
    }

    static JLabel text(String caption, int size, boolean bold) {
        var label = new JLabel();
        label.putClientProperty("html.disable", true);
        label.setText(caption);
        label.setFont(GameStyle.body(size, bold));
        return label;
    }

    static JTextArea paragraph(String body) {
        JTextArea area = new JTextArea(body);
        area.setEditable(false);
        area.setOpaque(false);
        area.setFont(GameStyle.body(14, false));
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setCaretPosition(0);
        return area;
    }

    static JButton action(String title, boolean main, Runnable onClick) {
        JButton b = LauncherPanel.button(title, null, main ? "join" : "tool");
        b.setFont(GameStyle.body(14, main));
        b.setPreferredSize(new Dimension(b.getPreferredSize().width + px(12), px(39)));
        b.registerKeyboardAction(e -> b.doClick(0), KeyStroke.getKeyStroke("ENTER"), JComponent.WHEN_FOCUSED);
        b.addActionListener(e -> onClick.run());
        return b;
    }

    static JScrollPane scroll(JComponent content) {
        var pane = new JScrollPane(content);
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        pane.getVerticalScrollBar().setUnitIncrement(px(24));
        pane.setOpaque(false);
        pane.getViewport().setOpaque(false);
        return pane;
    }

    void note(String message, boolean error) {
        status.setText(message);
        status.setToolTipText("Статус · " + message);
        status.setForeground(UIManager.getColor(error ? "BC.error" : "BC.muted"));
    }

    void lockActions(boolean locked) {}

    void failed(Throwable cause) {
        String message = cause.getMessage();
        note(message == null || message.isBlank() ? "Не удалось выполнить операцию" : message, true);
    }

    /** Only the last read updates the view. A file transaction cannot be superseded. */
    final <T> void run(boolean write, String caption, Callable<T> operation, Consumer<T> success) {
        if (writing) return;
        if (task != null) task.cancel(true);
        writing = write;
        if (write) lockActions(true);
        note(caption, false);
        task = new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return operation.call(); }
            @Override protected void done() {
                if (task != this || isCancelled()) return;
                task = null;
                writing = false;
                if (write) lockActions(false);
                try {
                    success.accept(get());
                } catch (CancellationException ignored) {
                    note("Отменено", false);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failed) {
                    failed(failed.getCause());
                }
            }
        };
        task.execute();
    }
}

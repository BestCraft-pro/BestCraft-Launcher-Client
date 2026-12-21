package ru.minelab.launcher.ui;

import ru.minelab.launcher.minecraft.CrashDiagnosis;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;

import static ru.minelab.launcher.ui.LauncherTheme.*;
import static ru.minelab.launcher.ui.LauncherPanel.transparent;

final class CrashDialog extends GameDialog {
    CrashDialog(Window owner, CrashDiagnosis diagnosis, boolean rollback, Runnable javaSettings, Runnable mods,
                Runnable folder, Runnable undo) {
        super(owner, "Диагностика запуска", 600, 412);
        setMinimumSize(scaledSize(580, 390));
        var root = new JPanel(new BorderLayout(0, px(16)));
        setContentPane(root);
        root.setBorder(padding(20, 22, 18, 22));
        var heading = text(diagnosis.title(), 18, true);
        heading.setFont(GameStyle.heading(18));
        heading.setIcon(LauncherIcon.ERROR);
        heading.setIconTextGap(px(10));
        root.add(heading, BorderLayout.NORTH);
        String report = diagnosis.title() + "\n\n" + diagnosis.details();
        var body = paragraph(diagnosis.advice() + "\n\nКраткая диагностика\n" + diagnosis.details());
        body.setRows(8);
        root.add(scroll(body));
        var actions = transparent(new BorderLayout(0, px(8)));
        var buttons = transparent(new GridLayout(1, 0, px(6), 0));
        switch (diagnosis.action()) {
            case JAVA -> buttons.add(action("Java и память", true, () -> open(javaSettings)));
            case MODS -> buttons.add(action("Моды", true, () -> open(mods)));
            default -> { }
        }
        if (rollback) buttons.add(action("Вернуть моды", false, () -> open(undo)));
        buttons.add(action("Папка игры", false, () -> open(folder)));
        buttons.add(action("Копировать", false, () -> {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(report), null);
                note("Краткая диагностика скопирована", false);
            } catch (IllegalStateException unavailable) {
                note("Буфер обмена занят", true);
            }
        }));
        actions.add(buttons);
        actions.add(status, BorderLayout.SOUTH);
        note("Отчёт остаётся на компьютере. Содержимое журналов не отправляется.", false);
        root.add(actions, BorderLayout.SOUTH);
    }

    private void open(Runnable callback) {
        dispose();
        callback.run();
    }
}

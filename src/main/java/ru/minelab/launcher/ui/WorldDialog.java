package ru.minelab.launcher.ui;

import ru.minelab.launcher.auth.BestCraftClient;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.*;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static ru.minelab.launcher.ui.LauncherTheme.*;

/** The dialog owns its pending socket until the user explicitly accepts the session. */
final class WorldDialog extends GameDialog {
    record Session(WorldChannel link, int port, WorldPack pack, String previous) {}
    private record Invitation(WorldChannel link, int port, WorldPack pack, String code) {
        @Override public String toString() { return "Invitation[redacted]"; }
    }
    private record Preview(WorldPack pack, boolean same, ModInstaller.ModPlan plan) {}
    private final LauncherConfig config;
    private final Path configDir;
    private final GameSession.Running game;
    private final ModCatalog catalog;
    private final ModInstaller installer;
    private final Consumer<Session> accepted;
    private final Set<String> releases;
    private final String mc, nickname;
    private final LoaderType loader;
    private final JTextField code = new JTextField();
    private final JTextArea info = paragraph("");
    private final JPanel actions = LauncherPanel.transparent(new GridLayout(1, 0, px(8), 0));
    private final BestCraftClient.Social social;
    private final FriendsDialog.Choice choice;
    private volatile WorldChannel pending;
    private volatile boolean disposed;

    WorldDialog(Window owner, LauncherPanel ui, Path configDir, GameSession.Running game,
                ModCatalog catalog, ModInstaller installer, Consumer<Session> accepted,
                BestCraftClient.Social social, FriendsDialog.Choice choice) {
        super(owner, "Играть с другом", 565, 400);
        this.config = ui.config;
        this.configDir = configDir;
        this.game = game;
        this.catalog = catalog;
        this.installer = installer;
        this.accepted = accepted;
        this.social = social;
        this.choice = choice;
        mc = String.valueOf(ui.versions.getSelectedItem());
        nickname = ui.nickname.getText().strip();
        loader = (LoaderType) ui.loaders.getSelectedItem();
        releases = ui.availableVersions().stream().filter(v -> "release".equals(v.type()))
                .map(MinecraftVersion::id).collect(Collectors.toSet());
        var root = new JPanel(new BorderLayout(0, px(14)));
        root.setBorder(padding(20, 22, 16, 22));
        var intro = LauncherPanel.transparent(new BorderLayout(0, px(12)));
        intro.add(text(game == null ? "Войти в мир друга" : "Пригласить в свой мир", 21, true), BorderLayout.NORTH);
        code.setFont(GameStyle.body(17, true));
        code.setPreferredSize(scaledSize(360, 43));
        code.getAccessibleContext().setAccessibleName("Код или ссылка приглашения");
        code.putClientProperty("JTextField.placeholderText", game == null ? "Код или ссылка приглашения" : "Код появится здесь");
        code.setEditable(game == null && (social != null || WorldLink.configured()));
        if (choice != null && choice.code() != null) code.setText(choice.code());
        intro.add(code);
        root.add(intro, BorderLayout.NORTH);
        root.add(scroll(info));
        var bottom = LauncherPanel.transparent(new BorderLayout(0, px(10)));
        bottom.add(status, BorderLayout.NORTH);
        bottom.add(actions);
        root.add(bottom, BorderLayout.SOUTH);
        setContentPane(root);
        if (social == null && !WorldLink.configured()) {
            info.setText("В этой сборке ещё не подключён сервис приглашений BestCraft.\n\n"
                    + "Для игры в одной сети откройте мир в меню паузы Minecraft. Друг сможет найти его в «Сетевой игре».");
            code.setVisible(false);
            buttons("Закрыть");
        } else if (game == null) {
            info.setText((code.getText().isBlank() ? "Вставьте приглашение от друга. " : "Вас приглашает " + choice.displayName() + ". ")
                    + "Хозяин увидит ваш ник и подтвердит вход. "
                    + "Вы сможете проверить сборку до скачивания.\n\nЧтобы пригласить друга, запустите одиночный мир, "
                    + "откройте его для сети и вернитесь сюда.");
            var check = action("Запросить вход", true, this::request);
            code.addActionListener(e -> { if (code.isEditable()) request(); });
            buttons("Отмена", check);
        } else {
            info.setText((social == null ? "Создайте код и передайте его только другу."
                    : "Приглашение получит только " + choice.displayName() + " @" + choice.username() + ". Друг увидит его в лаунчере.")
                    + "\n\nВ меню паузы откройте мир для локальной сети. Приглашение действует один раз в течение 10 минут. "
                    + "Мир останется доступен в вашей локальной сети.");
            buttons("Закрыть", action(social == null ? "Создать код" : "Пригласить", true, this::invite));
        }
    }

    private void buttons(String close, JButton... others) {
        actions.removeAll();
        for (var option : others) actions.add(option);
        actions.add(action(close, false, this::dispose));
        actions.revalidate();
        actions.repaint();
    }

    private WorldChannel connect(String id) throws IOException, InterruptedException {
        var link = social == null ? WorldLink.connect() : social.open(choice.username(), id, id == null ? null : nickname);
        pending = link;
        if (disposed || Thread.currentThread().isInterrupted()) {
            link.close();
            throw new IOException("Операция отменена.");
        }
        return link;
    }

    private void invite() {
        buttons("Отмена");
        run(false, "Ищем открытый мир…", () -> {
            if (!releases.contains(mc)) throw new IOException("Для приглашения выберите релиз Minecraft.");
            int port = WorldLink.publishedPort(game);
            WorldPack pack = WorldPack.share(config.gameDirectory(), mc, loader, catalog);
            var link = connect(null);
            return new Invitation(link, port, pack, link.invite());
        }, invitation -> {
            String id = invitation.code();
            code.setText(id);
            buttons("Отозвать", action("Копировать код", false, () -> copy(id)),
                    action("Копировать ссылку", false, () -> copy("bestcraft://join/" + id)));
            run(false, "Ждём друга · код на 10 минут", () -> invitation.link().awaitGuest(), name -> {
                code.setVisible(false);
                info.setText("Войти хочет " + (social == null ? "" : choice.displayName() + " ") + name + ". Подтвердите ник у друга до входа. Никнейм сам по себе "
                        + "не подтверждает личность.\n\nПосле разрешения друг увидит версию игры, загрузчик и список модов.");
                buttons("Отклонить", action("Разрешить вход", true, () -> {
                    buttons("Отмена");
                    run(false, "Открываем сеанс…", () -> {
                        invitation.link().answer(invitation.pack());
                        return new Session(invitation.link(), invitation.port(), invitation.pack(), null);
                    }, this::handoff);
                }));
            });
        });
    }

    private void copy(String value) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(value), null);
            note("Друг может вставить приглашение в «Ввести код мира».", false);
        } catch (IllegalStateException unavailable) {
            note("Буфер обмена занят. Выделите код и скопируйте вручную.", true);
        }
    }

    private void request() {
        String id;
        try { id = WorldLink.normalize(code.getText()); }
        catch (IOException invalid) { note(invalid.getMessage(), true); return; }
        code.setEditable(false);
        buttons("Отмена");
        run(false, "Ждём подтверждения хозяина и сверяем моды…", () -> {
            WorldPack pack = connect(id).request(id, nickname);
            if (!releases.contains(pack.minecraft())) throw new IOException("Обновите список версий Minecraft.");
            boolean same = pack.matches(config.gameDirectory(), mc, loader);
            return new Preview(pack, same, same ? null : pack.resolve(catalog));
        }, this::review);
    }

    private void review(Preview preview) {
        var pack = preview.pack();
        var summary = "У вас " + mc + " · " + loader + "\nУ друга " + pack.minecraft() + " · " + pack.loader() + "\n\n";
        if (preview.same()) summary += "Версии и моды совпадают. Откроется выбранная сборка.";
        else summary += "Создадим отдельную сборку «Мир друга». Ваши миры и моды останутся на месте.\n"
                + String.format(Locale.ROOT, "Моды для загрузки · %.2f МБ\n", preview.plan().size() / 1048576d)
                + String.join("\n", preview.plan().descriptions());
        info.setText(summary);
        info.setCaretPosition(0);
        note("Подключайтесь только к знакомым игрокам.", false);
        buttons("Отмена", action(preview.same() ? "Подключиться" : "Создать и войти", true, () -> prepare(preview)));
    }

    private void prepare(Preview preview) {
        var link = pending;
        String old = config.activeInstanceId();
        buttons("Отмена");
        run(true, "Подготавливаем игру…", () -> {
            int port = link.listen();
            var pack = preview.pack();
            if (!preview.same()) {
                ConfigStore.updateInstances(configDir, config, c -> {
                    c.selectInstance(c.createInstance("Мир друга · " + pack.minecraft()));
                    c.activeSettings().selectedMinecraftVersion = pack.minecraft();
                    c.activeSettings().selectedLoaderType = pack.loader().name();
                });
                try {
                    if (!pack.mods().isEmpty()) GameSession.exclusive(config.gameDirectory(), () -> {
                        installer.install(preview.plan(), null);
                        return null;
                    });
                } catch (Exception failure) {
                    ConfigStore.updateInstances(configDir, config, c -> {
                        String failed = c.activeInstanceId();
                        c.selectInstance(old);
                        c.removeInstance(failed);
                    });
                    throw failure;
                }
            }
            if (link.isClosed()) {
                if (!old.equals(config.activeInstanceId()))
                    ConfigStore.updateInstances(configDir, config, c -> c.selectInstance(old));
                throw new java.io.EOFException();
            }
            return new Session(link, port, pack, old);
        }, this::handoff);
    }

    private void handoff(Session session) {
        pending = null;
        dispose();
        accepted.accept(session);
    }

    @Override void failed(Throwable cause) {
        if (pending != null) pending.close();
        pending = null;
        code.setVisible(true);
        if (game == null) {
            code.setEditable(true);
            code.selectAll();
            code.requestFocusInWindow();
            buttons("Отмена", action("Запросить вход", true, this::request));
        } else {
            code.setText("");
            buttons("Закрыть", action(social == null ? "Создать код" : "Пригласить", true, this::invite));
        }
        if (cause instanceof BestCraftClient.RequestFailure failure) {
            note(switch (failure.status) {
                case 401, 403 -> "Войдите заново и разрешите совместную игру.";
                case 404 -> "Приглашение недоступно. Проверьте код и список друзей.";
                case 409 -> "У вас уже есть открытый сеанс.";
                case 429 -> "Слишком много попыток. Повторите через минуту.";
                default -> "Не удалось открыть сеанс BestCraft.";
            }, true);
        } else if (cause instanceof java.net.SocketTimeoutException || cause instanceof java.io.EOFException)
            note("Время вышло или сеанс закрыт. Потребуется новый код.", true);
        else if (cause instanceof java.net.SocketException || cause instanceof javax.net.ssl.SSLException)
            note("Не удалось подключиться к сервису приглашений.", true);
        else super.failed(cause);
        info.setText(status.getText());
    }

    @Override void lockActions(boolean locked) {
        for (Component button : actions.getComponents()) button.setEnabled(!locked);
    }

    @Override public void dispose() {
        disposed = true;
        if (pending != null) pending.close();
        super.dispose();
    }
}

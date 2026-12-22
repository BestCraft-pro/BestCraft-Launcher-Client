package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.FlatLaf;
import ru.minelab.launcher.auth.AuthSession;
import ru.minelab.launcher.auth.AuthStore;
import ru.minelab.launcher.auth.BestCraftClient;
import ru.minelab.launcher.auth.LauncherTokenStore;
import ru.minelab.launcher.config.ConfigStore;
import ru.minelab.launcher.config.LauncherConfig;
import ru.minelab.launcher.minecraft.BestCraftCatalog;
import ru.minelab.launcher.minecraft.DownloadService;
import ru.minelab.launcher.minecraft.CrashDiagnosis;
import ru.minelab.launcher.minecraft.GameSession;
import ru.minelab.launcher.minecraft.ModUpdates;
import ru.minelab.launcher.minecraft.JavaRequirement;
import ru.minelab.launcher.minecraft.LoaderType;
import ru.minelab.launcher.minecraft.LocalJava;
import ru.minelab.launcher.minecraft.ManagedJava;
import ru.minelab.launcher.minecraft.MapPlaces;
import ru.minelab.launcher.minecraft.MinecraftInstallation;
import ru.minelab.launcher.minecraft.MinecraftInstaller;
import ru.minelab.launcher.minecraft.MinecraftProcessBuilder;
import ru.minelab.launcher.minecraft.MinecraftVersion;
import ru.minelab.launcher.minecraft.ModInstaller;
import ru.minelab.launcher.minecraft.ModCatalog;
import ru.minelab.launcher.minecraft.OptionsWriter;
import ru.minelab.launcher.minecraft.ServerListWriter;
import ru.minelab.launcher.minecraft.VersionManifestService;
import ru.minelab.launcher.minecraft.WorldChannel;
import ru.minelab.launcher.minecraft.WorldLink;
import ru.minelab.launcher.minecraft.WorldPack;
import ru.minelab.launcher.util.LogFiles;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static ru.minelab.launcher.ui.LauncherPanel.*;
import static ru.minelab.launcher.ui.LauncherTheme.*;

public final class LauncherFrame extends JFrame {
    private final LauncherConfig config;
    private final Path configDir;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicReference<Thread> javaInstallThread = new AtomicReference<>();
    private final DownloadService downloadService = new DownloadService();
    private final VersionManifestService versionManifestService;
    private final MinecraftInstaller minecraftInstaller;
    private final MinecraftProcessBuilder minecraftProcessBuilder;
    private final ModInstaller modInstaller;
    private final ModCatalog modCatalog;
    private final UpdateCenter updates;
    private final AuthStore authStore;

    private final LauncherPanel ui;
    private boolean restoringInstance;
    private GameSession.Running running;
    private WorldChannel world;
    private FriendsDialog socialDialog;
    private String previousBuild;
    private WorldDialog invitations;

    public LauncherFrame(Path configDir, LauncherConfig config) {
        super(config.launcherName);
        this.configDir = configDir;
        this.config = config;
        this.versionManifestService = new VersionManifestService(config, downloadService);
        this.minecraftInstaller = new MinecraftInstaller(config, downloadService);
        this.minecraftProcessBuilder = new MinecraftProcessBuilder(config);
        this.modInstaller = new ModInstaller(config, downloadService);
        this.modCatalog = new ModCatalog(modInstaller);
        this.authStore = new AuthStore(configDir);

        writeLauncherLog("Launcher build: " + config.launcherVersion);
        BufferedImage logo = LauncherTheme.logo(256);
        setIconImage(logo);
        if (Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE)) {
            Taskbar.getTaskbar().setIconImage(logo);
        }
        ui = new LauncherPanel(config, logo);
        ui.login = new BestCraftLogin(ui, new BestCraftClient(), new LauncherTokenStore(configDir), configDir,
                () -> openExternalUrl(BestCraftClient.CONNECT.toString(), "BestCraft.pro"));
        ui.login.restore();
        setContentPane(ui);
        LauncherWindow.install(this, ui.camp);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        getRootPane().setDefaultButton(ui.play);
        setMinimumSize(LauncherTheme.scaledSize(900, 620));
        setPreferredSize(LauncherTheme.scaledSize(1180, 700));
        pack();
        setLocationRelativeTo(null);
        restoreInstanceSelection();
        updates = new UpdateCenter(ui, modInstaller);
        bindEvents();
        restoreAccountHint();
        loadVersions();
        try {
            ui.servers.setPlacements(MapPlaces.read(configDir.resolve("map-placements.json"), java.time.Instant.now()));
        } catch (IOException failure) {
            writeLauncherLog("Размещения отключены: " + errorDetails(failure));
        }
        ui.servers.start(this::saveServer, this::joinServer);
    }

    private void bindEvents() {
        ui.servers.card.favorite.addActionListener(event -> {
            var entry = ui.servers.list.getSelectedValue();
            if (entry == null) return;
            if (ui.servers.toggleAccountFavorite(entry)) return;
            var previous = config.favorites;
            config.toggleFavorite(entry.bookmark());
            try {
                ConfigStore.save(configDir, config);
                ui.servers.applyFilters();
            } catch (IOException failure) {
                config.favorites = previous;
                onError("Не удалось сохранить избранное", failure);
            }
        });
        ui.play.addActionListener(event -> {
            if (ui.sheets.isVisible()) return;
            if (ui.versions.getItemCount() == 0) {
                loadVersions();
            } else {
                startLaunch(null);
            }
        });
        ui.advanced.addActionListener(event -> openSettingsDialog());
        ui.createInstance.addActionListener(event -> promptInstanceName("Новая сборка", "",
                name -> updateInstances(state -> state.selectInstance(state.createInstance(name)), "Сборка создана")));
        ui.saveAppearance = () -> {
            try {
                ConfigStore.save(configDir, config);
                return true;
            } catch (IOException failure) {
                onError("Не удалось сохранить оформление", failure);
                return false;
            }
        };
        ui.directory.addActionListener(event -> openInstallDirectory());
        ui.servers.fullRanking.addActionListener(event -> openExternalUrl(ui.servers.filters.ranking().url(), "Топ серверов BestCraft"));
        ui.website.addActionListener(event -> openExternalUrl("https://bestcraft.pro", "Сайт BestCraft"));
        ui.telegram.addActionListener(event -> openExternalUrl("https://t.me/bestcrafting", "Telegram"));
        ui.theme.addActionListener(event -> switchTheme());
        ui.download.addActionListener(event -> downloadClient());
        ui.cancelJava.addActionListener(event -> {
            Thread worker = javaInstallThread.getAndSet(null);
            if (worker != null) {
                ui.cancelJava.setEnabled(false);
                worker.interrupt();
            }
        });
        ui.camp.friends.addActionListener(event -> friends());
        ui.importBuild.addActionListener(event -> {
            if (ui.isBusy()) return;
            updates.cancel();
            new ImportDialog(this, configDir, config, this::restoreInstanceSelection).setVisible(true);
            updates.selectionChanged();
        });
        ui.mods.addActionListener(event -> chooseMod());
        ui.fps.addActionListener(event -> {
            if (ui.isBusy() || !(ui.versions.getSelectedItem() instanceof MinecraftVersion version)) return;
            ui.sheets.close();
            new FpsDialog(this, config.gameDirectory(), version.id(), (LoaderType) ui.loaders.getSelectedItem(),
                    () -> chooseMod(true)).setVisible(true);
        });
        ui.versions.addActionListener(event -> persistSelectedVersion());
        ui.loaders.addActionListener(event -> persistSelectedLoader());
        ui.instances.addActionListener(event -> selectInstance());
        ui.manageInstances.addActionListener(event -> showInstanceMenu());
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                ui.play.requestFocusInWindow();
            }

            @Override public void windowIconified(WindowEvent e) { ui.camp.updateAnimation(); }
            @Override public void windowDeiconified(WindowEvent e) { ui.camp.updateAnimation(); }
            @Override public void windowActivated(WindowEvent e) { ui.camp.updateAnimation(); }
            @Override public void windowDeactivated(WindowEvent e) { ui.camp.updateAnimation(); }
            @Override
            public void windowClosing(WindowEvent e) {
                if (running != null) setState(Frame.ICONIFIED);
            }
            @Override
            public void windowClosed(WindowEvent e) {
                disconnectWorld();
                ui.login.close();
                updates.close();
                ui.servers.close();
                executor.shutdownNow();
            }
        });
    }

    private void restoreInstanceSelection() {
        restoringInstance = true;
        try {
            ui.setInstances(config.instanceChoices(), config.activeInstanceId());
            ui.restoreVersion(config.activeSettings().selectedMinecraftVersion);
            restoreSelectedLoader();
        } finally {
            restoringInstance = false;
        }
    }

    private void selectInstance() {
        if (restoringInstance || ui.isBusy()) return;
        var choice = (LauncherConfig.InstanceChoice) ui.instances.getSelectedItem();
        if (choice == null || choice.id().equals(config.activeInstanceId())) return;
        updateInstances(state -> state.selectInstance(choice.id()), "Сборка выбрана");
    }

    private void showInstanceMenu() {
        if (ui.isBusy()) return;
        var choice = (LauncherConfig.InstanceChoice) ui.instances.getSelectedItem();
        if (choice == null) return;

        JPopupMenu menu = new JPopupMenu();
        JMenuItem create = new JMenuItem("Создать сборку…");
        create.addActionListener(event -> promptInstanceName("Новая сборка", "",
                name -> updateInstances(state -> state.selectInstance(state.createInstance(name)), "Сборка создана")));
        JMenuItem rename = new JMenuItem("Переименовать…");
        rename.addActionListener(event -> promptInstanceName("Переименовать сборку", choice.name(),
                name -> updateInstances(state -> state.renameInstance(choice.id(), name), "Сборка переименована")));
        JMenuItem remove = new JMenuItem("Удалить из списка…");
        remove.setEnabled(!config.isDefaultInstance(choice.id()));
        remove.addActionListener(event -> confirmInstanceRemoval(choice));
        menu.add(create);
        menu.add(rename);
        menu.add(remove);
        menu.show(ui.manageInstances, 0, ui.manageInstances.getHeight());
    }

    private void promptInstanceName(String title, String initialName, Consumer<String> onConfirm) {
        Object name = JOptionPane.showInputDialog(this, "Название сборки", title,
                JOptionPane.PLAIN_MESSAGE, null, null, initialName);
        if (name instanceof String entered) onConfirm.accept(entered);
    }

    private void confirmInstanceRemoval(LauncherConfig.InstanceChoice choice) {
        JTextArea folder = new JTextArea(config.gameDirectory(choice.id()).toString(), 2, 38);
        folder.setEditable(false);
        folder.setLineWrap(true);
        folder.getAccessibleContext().setAccessibleName("Папка сборки");
        Object[] message = {
                "Удалить выбранную сборку из списка?",
                "Лаунчер удалит настройки запуска этой сборки.",
                "Миры, моды и настройки Minecraft останутся в папке сборки.",
                new JScrollPane(folder)
        };
        if (JOptionPane.showOptionDialog(this, message, "Удаление сборки",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null,
                new String[]{"Удалить из списка", "Отмена"}, "Отмена") == 0) {
            updateInstances(state -> state.removeInstance(choice.id()), "Сборка удалена из списка");
        }
    }

    private void updateInstances(Consumer<LauncherConfig> update, String message) {
        if (ui.isBusy()) return;
        try {
            ConfigStore.updateInstances(configDir, config, update);
            setStatus(message, false);
        } catch (IOException | IllegalArgumentException exception) {
            onError("Не удалось сохранить сборки", exception);
        } finally {
            restoreInstanceSelection();
        }
    }

    private void switchTheme() {
        config.darkTheme = !config.darkTheme;
        LauncherTheme.install(config.darkTheme);
        ui.updateThemeButton(config.darkTheme);
        FlatLaf.updateUI();
        ui.refreshAppearance();
        try {
            ConfigStore.save(configDir, config);
        } catch (Exception exception) {
            onError("Не удалось сохранить тему", exception);
        }
    }

    private void saveServer(BestCraftCatalog.Entry entry) {
        if (ui.isBusy()) return;
        try {
            boolean added = ServerListWriter.addServer(config.gameDirectory(), entry.name(), entry.address());
            String message = (added ? "Сервер добавлен" : "Сервер уже есть")
                    + " в списке сетевой игры сборки «" + ui.instances.getSelectedItem() + "»";
            JOptionPane.showMessageDialog(this, message + " · " + entry.address(), "Серверы BestCraft",
                    JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception exception) {
            onError("Не удалось добавить сервер", exception);
        }
    }

    private void joinServer(BestCraftCatalog.Entry entry) {
        if (ui.isBusy() || ui.sheets.isVisible() || !validNickname()) return;
        String version = String.valueOf(ui.versions.getSelectedItem());
        String build = "Minecraft " + version + " · " + ui.loaders.getSelectedItem();
        ServerCompatibility.Selection selection = null;
        if (ServerCompatibility.check(version, entry.versions()) == ServerCompatibility.Status.UNSUPPORTED) {
            var choice = ServerCompatibility.choose(this, config, entry, ui.availableVersions(), version);
            if (choice.isEmpty()) return;
            selection = choice.get();
            if (!selection.usesCurrentInstance()) build = selection.label();
        }
        String message = "Подключиться к " + entry.address() + "?\n" + build
                + (entry.versions().isBlank() ? "" : "\nВерсии сервера — " + entry.versions())
                + "\n\nВы входите по никнейму. Если сервер проверяет аккаунт Minecraft,"
                + "\nдля подключения понадобится вход через Microsoft.";
        if (JOptionPane.showOptionDialog(this, message, "Подключение к серверу",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                new String[]{"Подключиться", "Отмена"}, "Отмена") == 0) {
            if (selection != null && !selection.usesCurrentInstance()) {
                try {
                    ConfigStore.updateInstances(configDir, config, selection::apply);
                    restoreInstanceSelection();
                } catch (IOException | IllegalArgumentException failure) {
                    onError("Не удалось сохранить сборку", failure);
                    return;
                }
            }
            startLaunch(entry);
        }
    }

    private boolean validNickname() {
        if (ui.nickname.getText().trim().matches("[A-Za-z0-9_]{3,16}")) return true;
        ui.showNicknameError();
        return false;
    }

    private void downloadClient() {
        if (ui.isBusy()) return;
        MinecraftVersion version = (MinecraftVersion) ui.versions.getSelectedItem();
        LoaderType loader = (LoaderType) ui.loaders.getSelectedItem();
        if (version == null || loader == null) return;
        ui.setBusy(true);
        setStatus("Скачивание Minecraft " + version.id() + " · " + loader, false);
        executor.submit(() -> {
            try {
                String javaPath = config.effectiveJavaPath();
                if (loader == LoaderType.FORGE || loader == LoaderType.FORGE_OPTIFINE) {
                    javaPath = selectJava(version, loader);
                    if (javaPath == null) return;
                }
                minecraftInstaller.install(version, loader, javaPath, this::log);
                setStatus("Установлен Minecraft " + version.id() + " · " + loader, false);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } catch (Exception exception) {
                onError("Не удалось скачать Minecraft " + version.id(), exception);
            } finally {
                SwingUtilities.invokeLater(() -> ui.setBusy(false));
            }
        });
    }

    private void chooseMod() { chooseMod(false); }

    private void chooseMod(boolean optimization) {
        if (ui.isBusy() || !(ui.versions.getSelectedItem() instanceof MinecraftVersion version)) return;
        ui.sheets.close();
        updates.cancel();
        var dialog = new ModBrowser(this, ui, modCatalog, modInstaller, version, this::openExternalUrl, updates.available());
        if (optimization) dialog.showOptimization();
        dialog.onUpdates(() -> openUpdates(this));
        dialog.setVisible(true);
        updates.selectionChanged();
    }

    private void openUpdates(Window owner) {
        if (ui.isBusy() || !(ui.versions.getSelectedItem() instanceof MinecraftVersion version)) return;
        updates.cancel();
        new UpdatesDialog(owner, ui, updates, version.id(), (LoaderType) ui.loaders.getSelectedItem()).setVisible(true);
    }

    private void restoreAccountHint() {
        authStore.load().ifPresent(session -> {
            if (session.username != null && !session.username.isBlank()) {
                ui.nickname.setText(session.username);
            }
        });
    }

    private void loadVersions() {
        if (ui.isBusy()) return;
        ui.setBusy(true);
        setStatus("Загрузка версий Minecraft…", false);
        executor.submit(() -> {
            try {
                List<MinecraftVersion> versions = versionManifestService.loadSupportedVersions();
                SwingUtilities.invokeLater(() -> {
                    ui.setVersions(versions, config.activeSettings().selectedMinecraftVersion);
                    ui.setBusy(false);
                    if (versions.isEmpty()) {
                        setStatus("Нет подходящих версий Minecraft. Проверьте конфигурацию.", true);
                    } else {
                        setStatus("Версии загружены · Вход по никнейму", false);
                    }
                });
            } catch (Exception exception) {
                writeLauncherLog(stackTrace(exception));
                SwingUtilities.invokeLater(() -> {
                    ui.setBusy(false);
                    setStatus("Не удалось загрузить версии. Проверьте соединение и повторите.", true);
                });
            }
        });
    }

    private String selectJava(MinecraftVersion version, LoaderType loader) throws Exception {
        setStatus("Подбираю Java для Minecraft " + version.id() + "…", false);
        JavaRequirement requirement = minecraftInstaller.javaRequirement(version, loader);
        String preferred = config.effectiveJavaPath();
        Optional<Path> local = LocalJava.find(requirement, preferred);
        if (local.isPresent()) {
            return local.get().toString();
        }

        ManagedJava managed = new ManagedJava(config.clientRoot());
        Optional<Path> cached = managed.installed(requirement.major());
        if (cached.isPresent()) {
            return cached.get().toString();
        }

        ManagedJava.Distribution distribution = managed.lookup(requirement.major());
        if (!confirmJavaDownload(version, distribution)) {
            setStatus("Загрузка Java отменена", false);
            return null;
        }
        setStatus("Устанавливаю Java " + distribution.major() + "…", false);
        javaInstallThread.set(Thread.currentThread());
        SwingUtilities.invokeLater(() -> {
            ui.cancelJava.setEnabled(true);
            ui.cancelJava.setVisible(true);
        });
        try {
            Path installed = managed.install(distribution, this::log);
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException();
            }
            return installed.toString();
        } catch (InterruptedException exception) {
            setStatus("Загрузка Java отменена", false);
            throw exception;
        } finally {
            javaInstallThread.set(null);
            SwingUtilities.invokeLater(() -> ui.cancelJava.setVisible(false));
        }
    }

    private boolean confirmJavaDownload(MinecraftVersion version, ManagedJava.Distribution distribution)
            throws Exception {
        var confirmation = new FutureTask<>(() -> {
            if (!isDisplayable()) {
                return false;
            }
            String size = (distribution.sizeExact() ? "" : "около ")
                    + "%.1f МиБ".formatted(distribution.size() / (1024.0 * 1024.0));
            String message = "Для Minecraft " + version.id() + " нужна Java " + distribution.major() + "."
                    + "\nПакет " + distribution.name() + " · " + size
                    + "\nИсточник — Azul Zulu (" + distribution.url().getHost() + ")."
                    + "\n\nЛаунчер установит Java в каталог клиента.";
            return JOptionPane.showOptionDialog(this, message, "Загрузка Java", JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, new String[]{"Скачать и установить", "Отмена"}, "Отмена") == 0;
        });
        SwingUtilities.invokeLater(confirmation);
        return confirmation.get();
    }

    private void friends() {
        if (world != null) {
            if (JOptionPane.showConfirmDialog(this, "Завершить соединение с другом?", "Совместная игра",
                    JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) disconnectWorld();
            return;
        }
        if (running == null && ui.isBusy()) return;
        var social = ui.login.social();
        FriendsDialog.Choice choice = null;
        if (social != null) {
            var dialog = new FriendsDialog(this, social, running != null);
            socialDialog = dialog;
            dialog.setVisible(true);
            socialDialog = null;
            choice = dialog.choice();
            if (choice == null || ui.login.social() == null) return;
        } else if (!WorldLink.configured()) {
            String hint = ui.login.accountName() == null
                    ? "Войдите через BestCraft.pro и разрешите доступ к друзьям и совместной игре."
                    : "Выйдите из BestCraft и войдите снова. Включите «Друзья и совместная игра» на сайте.";
            if (running != null) {
                JOptionPane.showMessageDialog(this, hint + "\nПрофиль доступен после закрытия игры.", "Друзья", JOptionPane.INFORMATION_MESSAGE);
            } else if (JOptionPane.showConfirmDialog(this, hint + "\nОткрыть профиль?", "Друзья BestCraft",
                    JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) ui.editNickname();
            return;
        }
        if (running == null && !validNickname()) return;
        updates.cancel();
        invitations = new WorldDialog(this, ui, configDir, running, modCatalog, modInstaller, this::connected, social, choice);
        invitations.setVisible(true);
        invitations = null;
        if (!ui.isBusy()) {
            restoreInstanceSelection();
            updates.selectionChanged();
        }
    }

    private void connected(WorldDialog.Session session) {
        GameSession.Running host = running;
        boolean guest = session.previous() != null;
        if (session.link().isClosed() || !guest && host == null) {
            session.link().close();
            if (guest && !session.previous().equals(config.activeInstanceId()))
                updateInstances(c -> c.selectInstance(session.previous()), "Сборка восстановлена");
            ui.setStatus("Сеанс закрыт. Попросите новое приглашение.", true);
            return;
        }
        world = session.link();
        if (guest) {
            previousBuild = session.previous();
            restoreInstanceSelection();
            var target = new LauncherConfig.Server();
            target.host = "127.0.0.1";
            target.port = session.port();
            target.name = "Мир друга";
            target.acceptServerResourcePack = false;
            startLaunch(null, target, session.pack());
        } else {
            ui.setStatus("Ожидаем подключения друга", false);
            ui.camp.friends.setText("Завершить сеанс");
        }
        Thread.startVirtualThread(() -> {
            try (var link = session.link()) {
                if (guest) link.guest();
                else link.host(host, session.port());
            } catch (IOException ignored) {
                // Both peers can end the session. Never write invitation data to a log.
            } finally {
                SwingUtilities.invokeLater(() -> {
                    if (world != session.link()) return;
                    disconnectWorld();
                    ui.setStatus("Связь прервана. Для входа нужен новый код.", true);
                });
            }
        });
    }

    private void disconnectWorld() {
        if (world != null) world.close();
        world = null;
        ui.camp.friends.setText("Играть с другом");
        if (running != null) ui.camp.friends.setEnabled(previousBuild == null);
    }

    private void startLaunch(BestCraftCatalog.Entry server) {
        startLaunch(server, null, null);
    }

    private void startLaunch(BestCraftCatalog.Entry server, LauncherConfig.Server friend, WorldPack pack) {
        if (ui.isBusy()) return;
        MinecraftVersion version = (MinecraftVersion) ui.versions.getSelectedItem();
        LoaderType loaderType = (LoaderType) ui.loaders.getSelectedItem();
        if (version == null || loaderType == null) {
            JOptionPane.showMessageDialog(this, "Список версий еще не загружен", config.launcherName, JOptionPane.WARNING_MESSAGE);
            return;
        }

        if (!validNickname()) return;
        String nickname = ui.nickname.getText().trim();
        updates.cancel();
        ui.setBusy(true);
        var game = config.gameDirectory();
        var invitation = world;
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        executor.submit(() -> {
            CrashDiagnosis failure = null;
            try {
                failure = GameSession.exclusive(game, () -> {
                    log("Начинаю запуск Minecraft " + version.id() + " · " + loaderType);
                    String javaPath = selectJava(version, loaderType);
                    if (javaPath == null) return null;
                    AuthSession session = AuthSession.offline(nickname);
                    authStore.save(session);
                    setStatus("Подготавливаю клиент…", false);
                    MinecraftInstallation installation = minecraftInstaller.install(version, loaderType, javaPath, this::log);
                    if (pack == null) modInstaller.installRequiredMods(version.id(), loaderType, this::log);
                    else if (!pack.matches(game, version.id(), loaderType))
                        throw new IOException("Сборка изменилась. Попросите новое приглашение.");
                    if (Files.notExists(game.resolve("options.txt"))) OptionsWriter.setRussianLanguage(game);
                    setStatus("Запускаю Minecraft…", false);
                    ProcessBuilder command = minecraftProcessBuilder.build(installation, session,
                            server == null ? friend : server.target(), javaPath);
                    syncMapPlaces();
                    if (friend != null && (invitation == null || invitation.isClosed()))
                        throw new IOException("Сеанс закрыт. Попросите новое приглашение.");
                    return GameSession.monitor(command, game, state ->
                            SwingUtilities.invokeLater(() -> gameStarted(state, server)));
                });
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (Exception exception) {
                failure = CrashDiagnosis.preparation(exception);
            } finally {
                var report = failure;
                boolean undo = failure != null && ModUpdates.canRollback(game);
                SwingUtilities.invokeLater(() -> gameFinished(report, undo));
            }
        });
    }

    private void gameStarted(GameSession.Running state, BestCraftCatalog.Entry server) {
        if (!isDisplayable()) return;
        running = state;
        ui.gameStarted();
        ui.camp.friends.setEnabled(server == null && (previousBuild == null || world != null));
        if (world != null) ui.camp.friends.setText("Завершить сеанс");
        if (state.process().isAlive()) setState(Frame.ICONIFIED);
        if (server != null && state.process().isAlive()) {
            config.rememberServer(server.bookmark());
            try {
                ConfigStore.save(configDir, config);
            } catch (IOException failure) {
                writeLauncherLog("Не удалось сохранить недавний сервер");
            }
        }
    }

    private void gameFinished(CrashDiagnosis failure, boolean undo) {
        if (!isDisplayable()) return;
        boolean started = running != null;
        running = null;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        if (socialDialog != null) socialDialog.dispose();
        if (invitations != null) invitations.dispose();
        disconnectWorld();
        ui.setBusy(false);
        if (started) setState(Frame.NORMAL);
        updates.selectionChanged();
        if (failure == null) {
            setStatus(started ? "Игра закрыта" : "Запуск отменён", false);
        } else {
            setStatus(failure.title(), true);
            new CrashDialog(this, failure, undo, this::openSettingsDialog, this::chooseMod,
                    this::openInstallDirectory, () -> openUpdates(this)).setVisible(true);
        }
        if (previousBuild != null) {
            String id = previousBuild;
            previousBuild = null;
            if (!id.equals(config.activeInstanceId())) updateInstances(c -> c.selectInstance(id), "Сборка восстановлена");
        }
    }

    private void syncMapPlaces() throws InterruptedException {
        try {
            var placements = MapPlaces.read(configDir.resolve("map-placements.json"), java.time.Instant.now());
            var entries = ui.servers.resolvePartners(placements);
            ServerListWriter.syncPlaces(config.gameDirectory(), placements, entries, java.time.Instant.now());
        } catch (IOException | RuntimeException failure) {
            log("Не удалось обновить список серверов BestCraft: " + errorDetails(failure));
        }
    }

    private void persistSelectedVersion() {
        if (restoringInstance || ui.isBusy()) return;
        Object selectedItem = ui.versions.getSelectedItem();
        if (!(selectedItem instanceof MinecraftVersion version)) {
            return;
        }
        var settings = config.activeSettings();
        String previousVersion = settings.selectedMinecraftVersion;
        if (version.id().equals(previousVersion)) return;
        settings.selectedMinecraftVersion = version.id();
        try {
            ConfigStore.save(configDir, config);
        } catch (IOException exception) {
            settings.selectedMinecraftVersion = previousVersion;
            restoreInstanceSelection();
            setStatus("Не удалось сохранить выбранную версию. " + errorDetails(exception), true);
        }
    }

    private void restoreSelectedLoader() {
        try {
            ui.loaders.setSelectedItem(LoaderType.valueOf(config.activeSettings().selectedLoaderType));
        } catch (IllegalArgumentException exception) {
            ui.loaders.setSelectedItem(LoaderType.VANILLA);
        }
    }

    private void persistSelectedLoader() {
        if (restoringInstance || ui.isBusy()) return;
        Object selectedItem = ui.loaders.getSelectedItem();
        if (!(selectedItem instanceof LoaderType loaderType)) {
            return;
        }
        var settings = config.activeSettings();
        String previousLoader = settings.selectedLoaderType;
        if (loaderType.name().equals(previousLoader)) return;
        settings.selectedLoaderType = loaderType.name();
        try {
            ConfigStore.save(configDir, config);
        } catch (IOException exception) {
            settings.selectedLoaderType = previousLoader;
            restoreInstanceSelection();
            setStatus("Не удалось сохранить выбранный загрузчик. " + errorDetails(exception), true);
        }
    }

    private void setStatus(String message, boolean error) {
        writeLauncherLog(message);
        if (SwingUtilities.isEventDispatchThread()) {
            ui.setStatus(message, error);
        } else {
            SwingUtilities.invokeLater(() -> ui.setStatus(message, error));
        }
    }

    private void log(String message) {
        setStatus(message, false);
    }

    private void onError(String title, Exception exception) {
        String details = errorDetails(exception);
        writeLauncherLog(title + ": " + details);
        writeLauncherLog(stackTrace(exception));
        setStatus(details, true);
        SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                this,
                title + System.lineSeparator() + details,
                config.launcherName,
                JOptionPane.ERROR_MESSAGE
        ));
    }

    private void writeLauncherLog(String message) {
        LogFiles.append(config.clientRoot().resolve("logs").resolve("launcher.log"), message);
    }

    private void openSettingsDialog() {
        if (ui.isBusy()) return;
        JDialog dialog = new JDialog(this, "Настройки", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel panel = new JPanel(new BorderLayout(0, px(18)));
        panel.setBorder(padding(22, 26, 22, 26));
        panel.add(label("Настройки игры", 23, Font.BOLD), BorderLayout.NORTH);

        JTextField path = new JTextField(config.clientRoot().toString());
        JTextField min = new JTextField(config.activeSettings().xms);
        JTextField max = new JTextField(config.activeSettings().xmx);
        JTextField java = new JTextField(config.effectiveJavaPath());
        JPanel paths = new JPanel(new GridLayout(2, 1, 0, px(12)));
        paths.add(pathField("Общая папка клиента", path, true));
        paths.add(pathField("Предпочитаемая Java для Minecraft", java, false));
        JPanel memory = new JPanel(new GridLayout(1, 2, px(12), 0));
        memory.add(field("Начальная память", min));
        memory.add(field("Максимальная память", max));
        JLabel hint = label("Если указанная Java не подходит, лаунчер подберёт другую.", 13, Font.PLAIN);
        min.setToolTipText("Память в МБ или ГБ, например 1024M");
        max.setToolTipText("Память в МБ или ГБ, например 4G");
        hint.putClientProperty(FlatClientProperties.STYLE_CLASS, "muted");
        JPanel fields = new JPanel(new BorderLayout(0, px(12)));
        fields.add(paths, BorderLayout.NORTH);
        fields.add(memory);
        fields.add(hint, BorderLayout.SOUTH);
        panel.add(fields);

        JButton cancel = button("Отмена", null, "nav");
        cancel.addActionListener(event -> dialog.dispose());
        JButton save = button("Сохранить", null, null);
        save.addActionListener(event -> {
            try {
                saveSettings(path.getText(), java.getText(), min.getText(), max.getText());
                dialog.dispose();
                ui.showSettingsSaved();
            } catch (Exception exception) {
                writeLauncherLog(stackTrace(exception));
                String reason = exception instanceof IllegalArgumentException
                        ? exception.getMessage() : errorDetails(exception);
                JOptionPane.showMessageDialog(dialog, reason, "Не удалось сохранить настройки",
                        JOptionPane.ERROR_MESSAGE);
            }
        });
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.TRAILING, px(6), 0));
        actions.add(cancel);
        actions.add(save);
        panel.add(actions, BorderLayout.SOUTH);
        dialog.setContentPane(panel);
        dialog.getRootPane().setDefaultButton(save);
        dialog.getRootPane().registerKeyboardAction(event -> dialog.dispose(),
                KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack();
        dialog.setSize(px(540), dialog.getHeight());
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void saveSettings(String rawPath, String javaPath, String min, String max) throws Exception {
        Path directory = resolveDirectory(rawPath);
        String executable = javaPath.strip();
        if (!executable.equals(config.effectiveJavaPath())) {
            Path file = Path.of(executable);
            if (!file.isAbsolute() || !Files.isRegularFile(file) || !Files.isExecutable(file)
                    || !file.getFileName().toString().matches("(?i)java(w?\\.exe)?")) {
                throw new IllegalArgumentException("Выберите исполняемый файл java или java.exe в папке bin.");
            }
        }
        String xms = normalizeMemoryValue(min, "Начальная память");
        String xmx = normalizeMemoryValue(max, "Максимальная память");
        if (memoryToMegabytes(xms) > memoryToMegabytes(xmx)) {
            throw new IllegalArgumentException("Начальная память не может быть больше максимальной.");
        }
        Files.createDirectories(directory);
        String oldDirectory = config.client.clientDirectory;
        var settings = config.activeSettings();
        String oldJava = settings.javaPath;
        String oldXms = settings.xms;
        String oldXmx = settings.xmx;
        try {
            config.client.clientDirectory = directory.toString();
            settings.javaPath = executable;
            settings.xms = xms;
            settings.xmx = xmx;
            ConfigStore.save(configDir, config);
        } catch (Exception exception) {
            config.client.clientDirectory = oldDirectory;
            settings.javaPath = oldJava;
            settings.xms = oldXms;
            settings.xmx = oldXmx;
            throw exception;
        }
    }

    private JPanel pathField(String title, JTextField input, boolean directory) {
        JPanel row = field(title, input);
        JButton browse = button("Выбрать", LauncherIcon.FOLDER, "tool");
        browse.addActionListener(event -> {
            Path current = resolveDirectorySafely(input.getText());
            JFileChooser chooser = new JFileChooser((directory || current.getParent() == null
                    ? current : current.getParent()).toFile());
            chooser.setFileSelectionMode(directory ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
            chooser.setDialogTitle(directory ? "Выберите общую папку клиента" : "Выберите файл java или java.exe");
            if (chooser.showOpenDialog(input) == JFileChooser.APPROVE_OPTION && chooser.getSelectedFile() != null) {
                input.setText(chooser.getSelectedFile().toPath().toAbsolutePath().normalize().toString());
            }
        });
        JPanel action = new JPanel(new BorderLayout());
        action.setBorder(padding(0, 8, 0, 0));
        action.add(browse);
        row.add(action, BorderLayout.EAST);
        return row;
    }

    private void openInstallDirectory() {
        if (ui.isBusy()) return;
        try {
            Path gameDirectory = config.gameDirectory();
            Files.createDirectories(gameDirectory);
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                throw new IllegalStateException("Система не поддерживает открытие папок из лаунчера.");
            }
            Desktop.getDesktop().open(gameDirectory.toFile());
        } catch (Exception exception) {
            onError("Не удалось открыть директорию", exception);
        }
    }

    private void openExternalUrl(String url, String label) {
        try {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                throw new IllegalStateException("Система не поддерживает открытие ссылок из лаунчера.");
            }
            Desktop.getDesktop().browse(URI.create(url));
        } catch (Exception exception) {
            onError("Не удалось открыть " + label.toLowerCase(), exception);
        }
    }

    private Path resolveDirectory(String rawValue) {
        String value = rawValue == null ? "" : rawValue.trim();
        if (value.isBlank()) {
            throw new IllegalArgumentException("Нужно указать директорию установки.");
        }
        value = value.replace("${user.home}", System.getProperty("user.home"));
        if (value.startsWith("~/")) {
            value = System.getProperty("user.home") + value.substring(1);
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    private Path resolveDirectorySafely(String rawValue) {
        try {
            return resolveDirectory(rawValue);
        } catch (Exception ignored) {
            return config.clientRoot();
        }
    }

    private String normalizeMemoryValue(String rawValue, String label) {
        String value = rawValue == null ? "" : rawValue.trim().toUpperCase();
        if (!value.matches("[1-9]\\d*[MG]")) {
            throw new IllegalArgumentException(label + " должна быть положительной, например 1024M или 2G.");
        }
        return value;
    }

    private long memoryToMegabytes(String value) {
        try {
            long amount = Long.parseLong(value.substring(0, value.length() - 1));
            return value.endsWith("G") ? Math.multiplyExact(amount, 1024L) : amount;
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException("Слишком большой объём памяти.", e);
        }
    }

    private String errorDetails(Throwable throwable) {
        if (throwable == null) {
            return "Неизвестная ошибка";
        }
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            return throwable.getClass().getSimpleName();
        }
        return throwable.getClass().getSimpleName() + ": " + message;
    }

    private String stackTrace(Throwable throwable) {
        StringWriter writer = new StringWriter();
        PrintWriter printWriter = new PrintWriter(writer);
        throwable.printStackTrace(printWriter);
        printWriter.flush();
        return writer.toString();
    }
}

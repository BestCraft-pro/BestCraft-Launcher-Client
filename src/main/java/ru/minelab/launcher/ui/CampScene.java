package ru.minelab.launcher.ui;

import ru.minelab.launcher.config.LauncherConfig.HomeBackground;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowEvent;
import java.awt.font.TextAttribute;
import java.awt.geom.Area;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;

import static ru.minelab.launcher.ui.GameButton.Kind.*;
import static ru.minelab.launcher.ui.GameStyle.*;
import static ru.minelab.launcher.ui.LauncherTheme.px;

/** Home surface. All actions are normal Swing buttons, including the ones over the scene. */
final class CampScene extends JPanel {
    private static final Map<HomeBackground, BufferedImage> ART = Map.of(
            HomeBackground.CABIN, scene("cabin.png", HomeBackground.CABIN),
            HomeBackground.WINTER_LAKE, scene("winter-lake.png", HomeBackground.WINTER_LAKE),
            HomeBackground.CAMPFIRE, scene("campfire.png", HomeBackground.CAMPFIRE),
            HomeBackground.FIREPLACE, scene("fireplace.png", HomeBackground.FIREPLACE));

    private static BufferedImage scene(String name, HomeBackground background) {
        return LauncherTheme.artwork(name).orElseGet(() -> DefaultArtwork.background(background));
    }

    private final LauncherPanel ui;
    private final BufferedImage logo;
    final GameButton home, friends, servers, profile, builds, catalog, active, selected;
    final GameButton performance, transfer, time, download, folder, minimize, close;
    private final List<JButton> navigation, tools;
    private final Rectangle scene = new Rectangle();
    private final Timer timer = new Timer(80, e -> sparks());
    private BufferedImage backdrop;
    private HomeBackground background;
    private int gutter, side, inset, headingSize;

    private float shade;

    static int sidebarWidth(int width) {
        return Math.clamp(width / 5, px(202), px(248));
    }

    static void preload() { /* Initialise the images on the startup thread. */ }

    CampScene(LauncherPanel ui, Image logo) {
        super(null);
        this.ui = ui;
        this.logo = brandMark(logo);
        setBackground(CANVAS);
        home = new GameButton(MENU, "Главная", LauncherIcon.HOME, ui::showHome);
        home.setSelected(true);
        builds = new GameButton(MENU, "Сборки", LauncherIcon.LAYERS, ui::showBuilds);
        catalog = new GameButton(MENU, "Моды", LauncherIcon.MOD, () -> ui.mods.doClick(0));
        servers = new GameButton(MENU, "Серверы", LauncherIcon.SERVERS, ui::showServers);
        friends = new GameButton(MENU, "Играть с другом", LauncherIcon.FRIENDS, null);
        transfer = new GameButton(MENU, "Импорт", LauncherIcon.IMPORT, () -> ui.importBuild.doClick(0));
        transfer.setToolTipText("Перенести миры и сборки");
        performance = new GameButton(MENU, "Настройки FPS", LauncherIcon.MONITOR, () -> ui.fps.doClick(0));
        navigation = List.of(home, builds, catalog, servers, friends, transfer, performance, ui.settings);

        active = new GameButton(BUILD, "", BuildIcons.icon(0, 40), ui::showBuilds);
        active.getAccessibleContext().setAccessibleName("Выбрать сборку");
        profile = new GameButton(ACCOUNT, "", avatar(34), ui::editNickname);
        profile.setToolTipText("Профиль BestCraft и ник в Minecraft");
        selected = new GameButton(RECENT, "Топ серверов BestCraft", null, ui::showServers);
        time = tool(TOOL, "Сменить освещение", LauncherIcon.MOON, ui::toggleNight);
        download = tool(TOOL, "Скачать выбранную версию", LauncherIcon.DOWNLOAD, () -> ui.download.doClick(0));
        folder = tool(TOOL, "Открыть папку игры", LauncherIcon.FOLDER, () -> ui.directory.doClick(0));
        tools = List.of(tool(TOOL, "Сайт BestCraft", LauncherIcon.GLOBE, () -> ui.website.doClick(0)),
                tool(TOOL, "Telegram", LauncherIcon.TELEGRAM, () -> ui.telegram.doClick(0)), download, time, folder);
        minimize = tool(WINDOW, "Свернуть", LauncherIcon.MINUS, () -> {
            if (SwingUtilities.getWindowAncestor(this) instanceof Frame window) window.setState(Frame.ICONIFIED);
        });
        close = tool(WINDOW, "Закрыть", LauncherIcon.CLOSE, () -> {
            var window = SwingUtilities.getWindowAncestor(this);
            if (window != null) window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
        });
        navigation.forEach(this::add);
        tools.forEach(this::add);
        add(profile);
        add(minimize);
        add(close);
        add(selected);
        add(ui.play);
        add(active);
        addHierarchyListener(event -> updateAnimation());
        refresh();
    }

    /** Use the light part of the existing BestCraft badge without its circular app-icon backing. */
    private static BufferedImage brandMark(Image logo) {
        var mark = new BufferedImage(96, 96, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = mark.createGraphics();
        smooth(g);
        g.drawImage(logo, -20, -25, 136, 136, null);
        g.dispose();
        for (int y = 0; y < mark.getHeight(); y++) {
            for (int x = 0; x < mark.getWidth(); x++) {
                int pixel = mark.getRGB(x, y);
                int coverage = Math.clamp(((pixel >>> 8 & 255) - 42) * 255 / 205, 0, 255);
                mark.setRGB(x, y, (coverage * (pixel >>> 24) / 255 << 24) | 0xffffff);
            }
        }
        return mark;
    }

    private static GameButton tool(GameButton.Kind kind, String title, Icon icon, Runnable onClick) {
        var tool = new GameButton(kind, "", icon, onClick);
        tool.setToolTipText(title);
        tool.getAccessibleContext().setAccessibleName(title);
        return tool;
    }

    void refresh() {
        if (background != ui.config.homeBackground) {
            background = ui.config.homeBackground;
            backdrop = null;
        }
        time.setIcon(ui.config.nightCamp ? LauncherIcon.SUN : LauncherIcon.MOON);
        if (!ui.config.animations || !isShowing()) shade = ui.config.nightCamp ? 1 : 0;
        updateAnimation();
        revalidate();
        repaint();
    }

    void updateAnimation() {
        Window window = SwingUtilities.getWindowAncestor(this);
        if (isShowing() && !ui.servers.isVisible() && ui.config.animations && window != null && window.isActive()
                && (!(window instanceof Frame f) || (f.getExtendedState() & Frame.ICONIFIED) == 0)) {
            if (!timer.isRunning()) timer.start();
        } else {
            timer.stop();
            shade = ui.config.nightCamp ? 1 : 0;
        }
    }

    private void sparks() {
        float target = ui.config.nightCamp ? 1 : 0;
        if (target != shade) {
            shade += Math.clamp(target - shade, -.15f, .15f);
            repaint(scene);
        } else {
            repaint(scene.x + scene.width * 2 / 3, scene.y + scene.height * 2 / 3, scene.width / 3, scene.height / 3);
        }
    }

    @Override public void doLayout() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        gutter = px(12);
        side = sidebarWidth(w);
        scene.setBounds(gutter * 2 + side, gutter, w - side - 3 * gutter, h - 2 * gutter);
        boolean compact = side < px(222);
        int row = Math.min(px(50), (h - px(214)) / navigation.size());
        int menuX = gutter + px(compact ? 10 : 14);
        int y = gutter + px(82);
        for (var item : navigation) {
            item.setBounds(menuX, y, side - 2 * (menuX - gutter), row - px(4));
            item.setFont(ui.config.pixelFont ? heading(14) : body(compact ? 14 : 15, item.isSelected()));
            y += row;
        }
        int toolX = gutter + px(16);
        int gap = px(5);
        int tool = Math.min(px(37), (side - px(32) - gap * 4) / 5);
        for (int i = 0; i < tools.size(); i++) {
            int x = toolX + (side - px(32) - tool) * i / 4;
            tools.get(i).setBounds(x, h - gutter - px(74) - tool, tool, tool);
        }
        int right = w - gutter - px(16), top = gutter + px(16);
        close.setBounds(right - px(38), top + px(4), px(38), px(38));
        minimize.setBounds(right - px(84), top + px(4), px(38), px(38));
        int nameWidth = profile.getFontMetrics(body(14, true)).stringWidth(profile.getText());
        int account = Math.clamp(nameWidth + px(90), px(151), px(250));
        profile.setBounds(right - px(92) - account, top, account, px(46));
        boolean ranking = ui.servers.isVisible();
        int max = ranking ? GameDeck.rankingLeft(w) - scene.x - gutter : scene.width;
        int button = ranking && max < px(310) ? px(54) : px(66);
        int space = px(10);
        int playWidth = Math.min(px(292), max - button - space);
        ui.play.setBounds(scene.x, h - gutter - button, playWidth, button);
        active.setBounds(scene.x + playWidth + space, h - gutter - button, button, button);
        inset = Math.clamp(scene.width * 48 / 1000, px(30), px(52));
        headingSize = Math.clamp(Math.min(scene.width / px(20), scene.height / px(15)), 34, 50);
        int tag = selected.getFontMetrics(body(12, true)).stringWidth(selected.getText()) + px(30);
        int textTop = switch (background) {
            case WINTER_LAKE -> scene.height / 3;
            case CABIN, FIREPLACE -> scene.width < px(810) ? scene.height / 7 : scene.height / 3;
            case CAMPFIRE -> Math.max(px(18), scene.height / 3 - px(198));
        };
        if (background == HomeBackground.CAMPFIRE) {
            headingSize = Math.min(headingSize, 36);
            tag = Math.min(tag, profile.getX() - scene.x - inset - gutter);
        }
        selected.setBounds(scene.x + inset, scene.y + textTop, Math.min(tag, scene.width / 2), px(30));
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        if (scene.width <= 0 || scene.height <= 0) return;
        Graphics2D g = (Graphics2D) graphics.create();
        smooth(g);
        sidebar(g);
        // Cache at device resolution so that HiDPI screens only resample the source once.
        var transform = g.getTransform();
        int pixelWidth = Math.max(1, (int) Math.round(scene.width * transform.getScaleX()));
        int pixelHeight = Math.max(1, (int) Math.round(scene.height * transform.getScaleY()));
        if (backdrop == null || backdrop.getWidth() != pixelWidth || backdrop.getHeight() != pixelHeight)
            backdrop = background(pixelWidth, pixelHeight);
        g.translate(scene.x, scene.y);
        g.clip(new RoundRectangle2D.Float(0, 0, scene.width, scene.height, px(48), px(48)));
        g.drawImage(backdrop, 0, 0, scene.width, scene.height, this);
        if (shade > 0) {
            g.setColor(new Color(7, 9, 33, (int) (90 * shade)));
            g.fillRect(0, 0, scene.width, scene.height);
        }
        if (timer.isRunning()) drawSparks(g);
        if (!ui.servers.isVisible() && g.hitClip(0, selected.getY() - scene.y, scene.width * 2 / 3, scene.height / 2))
            heroText(g);
        g.dispose();
        if (graphics.hitClip(scene.x - gutter, ui.play.getY() - px(40),
                active.getX() + active.getWidth() + px(40) - scene.x, ui.play.getHeight() + px(56)))
            paintDock((Graphics2D) graphics);
    }

    static Icon preview(HomeBackground background) {
        var art = ART.get(background);
        int width = px(84), height = px(48);
        var preview = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = preview.createGraphics();
        smooth(g);
        int scaledHeight = width * art.getHeight() / art.getWidth();
        g.drawImage(art, 0, (height - scaledHeight) * 4 / 5, width, scaledHeight, null);
        g.dispose();
        return new ImageIcon(preview);
    }

    private void drawArtwork(Graphics2D g, int width, int height) {
        var art = ART.get(background);
        if (background == HomeBackground.CAMPFIRE) {
            // The close-up is square. Fade its left edge on wide windows instead of cropping the fox.
            int size = Math.clamp(width, height, height * 6 / 5);
            int left = size > width ? (width - size) / 2 : width - size;
            int top = Math.clamp(height - (int) (size * .85) - px(86), height - size, 0);
            g.drawImage(art, left, top, size, size, null);
            if (left > 0) {
                g.setPaint(new GradientPaint(left, 0, new Color(9, 17, 33),
                        left + size * .29f, 0, new Color(9, 17, 33, 0)));
                g.fillRect(0, 0, width, height);
            }
            return;
        }
        double scale = Math.max(width / (double) art.getWidth(), height / (double) art.getHeight());
        int sw = (int) Math.ceil(art.getWidth() * scale), sh = (int) Math.ceil(art.getHeight() * scale);
        // Keep the fire to the right of the title and leave room for the tip of the tail.
        double tail = background == HomeBackground.WINTER_LAKE ? .725 : .765;
        int x = Math.clamp((int) Math.min(width * .615 - sw * .49, width * .98 - sw * tail), width - sw, 0);
        int y = (int) ((height - sh) * .9);
        g.drawImage(art, x, y, sw, sh, null);
    }

    private BufferedImage background(int pixelWidth, int pixelHeight) {
        int width = scene.width, height = scene.height;
        BufferedImage image = new BufferedImage(pixelWidth, pixelHeight, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.scale(pixelWidth / (double) width, pixelHeight / (double) height);
        smooth(g);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        drawArtwork(g, width, height);
        boolean closeUp = background == HomeBackground.CAMPFIRE;
        var shadow = new Color(6, 11, 26, 218);
        var clear = new Color(6, 11, 26, 0);
        g.setPaint(new LinearGradientPaint(0, 0, width * (closeUp ? .27f : .72f), height * (closeUp ? .68f : .05f),
                new float[]{0, .60f, 1}, new Color[]{shadow, new Color(6, 11, 26, 176), clear}));
        g.fillRect(0, 0, width, height);
        g.setPaint(new GradientPaint(0, height * .82f, clear, 0, height, new Color(6, 11, 26, 104)));
        g.fillRect(0, 0, width, height);
        g.dispose();
        return image;
    }

    private void sidebar(Graphics2D g) {
        int bottom = getHeight() - gutter;
        g.setColor(PANEL);
        g.fillRoundRect(gutter, gutter, side, bottom - gutter, px(48), px(48));
        boolean compact = side < px(222);
        int x = gutter + px(compact ? 14 : 20);
        int mark = px(compact ? 32 : 36);
        g.drawImage(logo, x, gutter + px(40) - mark / 2, mark, mark, this);
        x += mark + px(compact ? 10 : 14);
        Font brand = body(compact ? 14 : 16, true).deriveFont(Map.of(TextAttribute.TRACKING, -.035f));
        int available = gutter + side - px(14) - x;
        int wordWidth = g.getFontMetrics(brand).stringWidth("BestCraftLauncher");
        if (wordWidth > available) brand = brand.deriveFont(brand.getSize2D() * available / wordWidth);
        g.setFont(brand);
        g.setColor(TEXT);
        g.drawString("BestCraft", x, gutter + px(35));
        g.setColor(VIOLET);
        g.drawString("Launcher", x + g.getFontMetrics().stringWidth("BestCraft") + px(1), gutter + px(35));
        g.setFont(body(compact ? 11 : 12, false));
        g.setColor(new Color(0x9ca0ae));
        g.drawString("Лаунчер для Minecraft", x, gutter + px(55));
        x = gutter + px(18);
        g.setFont(body(compact ? 10 : 11, false));
        drawText(g, "BestCraft Launcher " + ui.config.launcherVersion, x, bottom - px(55), side - px(30));
        drawText(g, "Не связан с Mojang AB.", x, bottom - px(40), side - px(30));
        drawText(g, "Minecraft — товарный знак Mojang.", x, bottom - px(25), side - px(30));
    }

    private void heroText(Graphics2D g) {
        int y = selected.getY() - scene.y + selected.getHeight() + px(15);
        Font font = heading(headingSize);
        g.setFont(font);
        g.setColor(Color.WHITE);
        int line = Math.round(font.getSize2D() * 1.12f);
        int ascent = g.getFontMetrics().getAscent();
        g.drawString("Играй красиво.", inset, y + ascent);
        g.drawString("Играй с BestCraft.", inset, y + line + ascent);
        y += line * 2;
        g.setFont(body(headingSize <= 36 ? 14 : 15, false));
        g.setColor(new Color(0xf0f0f7));
        String name = ui.login != null && ui.login.accountName() != null
                ? ui.login.accountName() : ui.nickname.getText().strip();
        if (name.length() > 24) name = "";
        String intro = name.isEmpty() ? "Выбирай" : name + ", выбирай";
        String message = intro + " версию Minecraft, ставь моды из каталога и заходи вместе с друзьями на серверы BestCraft.";
        int width = Math.min(px(headingSize <= 36 ? 312 : 365), scene.width * 43 / 100);
        int baseline = y + px(35);
        var metrics = g.getFontMetrics();
        String part = "";
        for (var word : message.split(" ")) {
            String next = part.isEmpty() ? word : part + " " + word;
            if (metrics.stringWidth(next) > width) {
                g.drawString(part, inset, baseline);
                baseline += px(22);
                part = word;
            } else part = next;
        }
        g.drawString(part, inset, baseline);
    }

    private void paintDock(Graphics2D graphics) {
        var g = (Graphics2D) graphics.create();
        smooth(g);
        int pad = px(12), radius = px(24);
        int x = scene.x, y = active.getY() - pad;
        int width = active.getX() + active.getWidth() + pad - x;
        int height = getHeight() - gutter - y;
        var cutout = new Area(new RoundRectangle2D.Float(x - radius, y, width + radius,
                height + radius, 2 * radius, 2 * radius));
        cutout.add(new Area(new Rectangle(x, y - radius, radius, radius)));
        cutout.subtract(new Area(new java.awt.geom.Ellipse2D.Float(x, y - radius * 2, radius * 2, radius * 2)));
        cutout.add(new Area(new Rectangle(x + width, y + height - radius, radius, radius)));
        cutout.subtract(new Area(new java.awt.geom.Ellipse2D.Float(x + width, y + height - 2 * radius,
                radius * 2, radius * 2)));
        g.clipRect(x - gutter, 0, scene.width + gutter, getHeight());
        g.setColor(CANVAS);
        g.fill(cutout);
        for (int i = 9; i > 0; i--) {
            g.setColor(new Color(139, 80, 254, 4));
            g.fillRoundRect(x - i, ui.play.getY() - i, ui.play.getWidth() + 2 * i,
                    ui.play.getHeight() + 2 * i, px(36) + i * 2, px(36) + i * 2);
        }
        g.dispose();
    }

    private void drawSparks(Graphics2D g) {
        boolean snow = background == HomeBackground.WINTER_LAKE || background == HomeBackground.CAMPFIRE;
        double seconds = System.nanoTime() / 1e9;
        for (int i = 0; i < 9; i++) {
            double phase = (seconds * .105 + i * .373) % 1;
            int x = (int) (scene.width * (.70 + (i * .17) % .27) + 5 * Math.sin(i + phase * 6));
            int y = (int) (scene.height * (snow ? .68 + phase * .29 : .97 - phase * .29));
            int size = px(2 + i % 3);
            int alpha = (int) (170 * Math.sin(phase * Math.PI));
            g.setColor(snow ? new Color(255, 255, 255, alpha) : new Color(255, 142, 56, alpha));
            g.fillRect(x, y, size, size);
        }
    }
}

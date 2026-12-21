package ru.minelab.launcher.ui;

import com.formdev.flatlaf.FlatClientProperties;
import ru.minelab.launcher.minecraft.*;
import ru.minelab.launcher.minecraft.ModCatalog.Project;
import ru.minelab.launcher.minecraft.ModCatalog.Source;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

import static ru.minelab.launcher.ui.LauncherPanel.transparent;
import static ru.minelab.launcher.ui.LauncherTheme.*;

final class ModBrowser extends GameDialog {
    private static final String[] CATEGORIES = {"", "optimization", "adventure", "technology", "magic", "worldgen", "utility"};
    private final LauncherPanel ui;
    private final ModCatalog catalog;
    private final ModInstaller installer;
    private final BiConsumer<String,String> browse;
    final JTextField search = new JTextField();
    private final JComboBox<String> source = new JComboBox<>(new String[]{"Все источники", "Modrinth", "CurseForge"});
    private final JComboBox<String> category = new JComboBox<>(new String[]{"Все категории", "Оптимизация", "Приключения", "Технологии", "Магия", "Генерация", "Утилиты"});
    private final JComboBox<LoaderType> loader = new JComboBox<>(new LoaderType[]{LoaderType.FABRIC, LoaderType.FORGE, LoaderType.FORGE_OPTIFINE});
    private final JComboBox<MinecraftVersion> version;
    final JList<Project> results = new JList<>();
    private final JLabel title = text("", 18, true);
    private final JLabel byline = text("", 13, false);
    private final JTextArea summary = paragraph("");
    private final JLabel image = new JLabel("", SwingConstants.CENTER);
    private final JLabel number = text("1", 13, true);
    private final JButton website = action("На сайте", false, this::visit);
    private final JButton install = action("Установить", true, () -> resolve(results.getSelectedValue(), null));
    private final JButton byId = action("По ID", false, this::byId);
    private final JButton previous = action("Назад", false, () -> load(this.page - 1));
    private final JButton next = action("Дальше", false, () -> load(this.page + 1));
    private final JButton refresh = action("Найти", false, () -> load(0));
    private final JPanel gallery = transparent(new BorderLayout());
    private final javax.swing.Timer timer = new javax.swing.Timer(430, e -> load(0));
    private final ExecutorService pictures = Executors.newFixedThreadPool(3, Thread.ofVirtual().factory());
    private final List<Future<?>> requests = new ArrayList<>();
    private final Map<String, Icon> icons = new HashMap<>();
    private final Set<String> updates;
    private final JPanel footer = transparent(new BorderLayout(px(10), 0));
    private JButton showUpdates;
    private Set<String> installed = Set.of();
    private boolean indexed;
    private int page, revision, slide;
    private List<String> slides = List.of();
    private Future<?> preview;
    private boolean more;

    ModBrowser(Window owner, LauncherPanel ui, ModCatalog catalog, ModInstaller installer,
               MinecraftVersion current, BiConsumer<String,String> browse, Set<String> updates) {
        super(owner, "Моды · " + ui.instances.getSelectedItem(), 866, 556);
        this.ui = ui;
        this.catalog = catalog;
        this.installer = installer;
        this.browse = browse;
        this.updates = updates;
        setMinimumSize(scaledSize(790, 500));
        if (!catalog.hasCurseKey()) source.setSelectedIndex(1);
        version = new JComboBox<>(ui.availableVersions().toArray(MinecraftVersion[]::new));
        version.setSelectedItem(current);
        version.setPrototypeDisplayValue(current);
        if (ui.loaders.getSelectedItem() instanceof LoaderType l && l.supportsMods()) loader.setSelectedItem(l);
        JPanel root = new JPanel(new BorderLayout(px(16), px(12)));
        root.setBorder(padding(16, 20, 12, 20));
        setContentPane(root);
        JPanel header = transparent(new BorderLayout(px(16), 0));
        JLabel caption = text("Каталог модов", 20, true);
        caption.setFont(GameStyle.heading(21));
        header.add(caption);
        JPanel filters = transparent(new GridLayout(1, 4, px(5), 0));
        for (var c : List.of(source, category, version, loader)) {
            c.setPreferredSize(scaledSize(142, 38));
            filters.add(c);
            c.addActionListener(e -> load(0));
        }
        version.getAccessibleContext().setAccessibleName("Версия Minecraft");
        loader.getAccessibleContext().setAccessibleName("Загрузчик");
        category.getAccessibleContext().setAccessibleName("Категория");
        source.getAccessibleContext().setAccessibleName("Источник");
        header.add(filters, BorderLayout.EAST);
        root.add(header, BorderLayout.NORTH);
        JPanel left = transparent(new BorderLayout(0, px(8)));
        JPanel controls = transparent(new BorderLayout(px(5), 0));
        search.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "Поиск модов");
        search.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        search.getAccessibleContext().setAccessibleName("Поиск модов");
        controls.add(search);
        JPanel tools = transparent(new GridLayout(1, 2, px(5), 0));
        tools.add(refresh);
        tools.add(byId);
        controls.add(tools, BorderLayout.EAST);
        left.add(controls, BorderLayout.NORTH);
        results.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        results.setFixedCellHeight(px(62));
        results.setCellRenderer(new Row());
        results.getAccessibleContext().setAccessibleName("Результаты поиска");
        results.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) details(); });
        left.add(scroll(results));
        JPanel pager = transparent(new BorderLayout());
        number.setHorizontalAlignment(SwingConstants.CENTER);
        pager.add(previous, BorderLayout.WEST);
        pager.add(number);
        pager.add(next, BorderLayout.EAST);
        left.add(pager, BorderLayout.SOUTH);
        root.add(left);
        JPanel right = new JPanel(new BorderLayout(0, px(10)));
        right.setBackground(UIManager.getColor("BC.page"));
        right.setPreferredSize(scaledSize(345, 0));
        right.setBorder(padding(14, 14, 14, 14));
        JPanel info = transparent(new BorderLayout(0, px(5)));
        var heading = transparent(new GridLayout(2, 1));
        heading.add(title);
        heading.add(byline);
        info.add(heading, BorderLayout.NORTH);
        image.setPreferredSize(scaledSize(200, 125));
        gallery.add(image);
        gallery.add(action("‹", false, () -> slide(-1)), BorderLayout.WEST);
        gallery.add(action("›", false, () -> slide(1)), BorderLayout.EAST);
        info.add(gallery);
        right.add(info, BorderLayout.NORTH);
        right.add(scroll(summary));
        JPanel actions = transparent(new GridLayout(1, 2, px(8), 0));
        actions.add(website);
        actions.add(install);
        right.add(actions, BorderLayout.SOUTH);
        root.add(right, BorderLayout.EAST);
        footer.add(status);
        root.add(footer, BorderLayout.SOUTH);
        timer.setRepeats(false);
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void changedUpdate(DocumentEvent e) { queryChanged(); }
            public void removeUpdate(DocumentEvent e) { queryChanged(); }
            public void insertUpdate(DocumentEvent e) { queryChanged(); }
        });
        search.addActionListener(e -> load(0));
        load(0);
    }

    void showOptimization() { category.setSelectedIndex(1); }

    void onUpdates(Runnable open) {
        String caption = updates.isEmpty() ? "Обновления" : "Обновления (" + updates.size() + ")";
        showUpdates = action(caption, !updates.isEmpty(), () -> {
            dispose();
            open.run();
        });
        footer.add(showUpdates, BorderLayout.EAST);
    }

    private record Result(ModCatalog.Page page, Set<String> installed) {}

    private void queryChanged() {
        revision++;
        results.setListData(new Project[0]);
        details();
        previous.setEnabled(false);
        next.setEnabled(false);
        timer.restart();
    }

    private void load(int index) {
        timer.stop();
        int id = ++revision;
        requests.forEach(f -> f.cancel(true));
        requests.clear();
        icons.clear();
        results.setListData(new Project[0]);
        details();
        previous.setEnabled(false);
        next.setEnabled(false);
        String query = search.getText().strip();
        String selectedCategory = CATEGORIES[category.getSelectedIndex()];
        Source selectedSource = Source.values()[source.getSelectedIndex()];
        MinecraftVersion mc = (MinecraftVersion) version.getSelectedItem();
        LoaderType type = (LoaderType) loader.getSelectedItem();
        var game = ui.config.gameDirectory();
        Set<String> known = indexed ? installed : null;
        run(false, "Ищем совместимые моды…", () -> new Result(catalog.search(selectedSource, query, selectedCategory,
                mc.id(), type, index), known == null ? ModUpdates.installed(game) : known), data -> {
            if (id != revision) return;
            indexed = true;
            page = index;
            installed = data.installed();
            more = data.page().more();
            previous.setEnabled(page > 0);
            next.setEnabled(more);
            number.setText("Страница " + (page + 1));
            String warnings = String.join("  ", data.page().warnings());
            note(warnings.isEmpty() ? "Фильтры применяются к выбранной версии и загрузчику." : warnings, false);
            var items = data.page().projects();
            results.setListData(items.toArray(Project[]::new));
            if (items.isEmpty()) {
                title.setText("Нет результатов");
                summary.setText(warnings.isBlank() ? "Измените запрос или фильтры." : warnings);
                return;
            }
            results.setSelectedIndex(0);
            results.ensureIndexIsVisible(0);
            for (var item : items) if (!item.icon().isBlank()) {
                requests.add(pictures.submit(() -> {
                    Icon icon = picture(item.icon(), 44, 44);
                    if (icon != null) SwingUtilities.invokeLater(() -> {
                        if (id == revision) { icons.put(item.key(), icon); results.repaint(); }
                    });
                }));
            }
        });
    }

    private Icon picture(String url, int width, int height) {
        try {
            var pic = catalog.image(url);
            if (pic == null) return null;
            double scale = Math.min(px(width) / (double) pic.getWidth(), px(height) / (double) pic.getHeight());
            return new ImageIcon(pic.getScaledInstance(Math.max(1, (int) (pic.getWidth() * scale)),
                    Math.max(1, (int) (pic.getHeight() * scale)), Image.SCALE_SMOOTH));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            // Search and installation remain available without project artwork.
        }
        return null;
    }

    private void details() {
        if (preview != null) preview.cancel(true);
        var item = results.getSelectedValue();
        title.setText(item == null ? "Выберите мод" : item.title());
        byline.setText(item == null ? "" : platform(item) + "  ·  " + item.author());
        summary.setText(item == null ? "" : item.description());
        summary.setCaretPosition(0);
        gallery.setVisible(false);
        image.setIcon(null);
        install.setEnabled(item != null && !installed.contains(item.key()));
        install.setText(item != null && installed.contains(item.key()) ? "Установлен" : "Установить");
        if (item == null) return;
        preview = pictures.submit(() -> {
            Project full;
            try { full = catalog.details(item); }
            catch (Exception unavailable) { full = item; }
            var urls = full.gallery().isEmpty() && !item.icon().isBlank() ? List.of(item.icon()) : full.gallery();
            SwingUtilities.invokeLater(() -> {
                if (!isDisplayable() || item != results.getSelectedValue()) return;
                slides = urls;
                slide = 0;
                if (!slides.isEmpty()) slide(0);
            });
        });
    }

    private void slide(int step) {
        slide = Math.floorMod(slide + step, slides.size());
        var url = slides.get(slide);
        if (preview != null) preview.cancel(true);
        var item = results.getSelectedValue();
        preview = pictures.submit(() -> {
            var icon = picture(url, 208, 122);
            SwingUtilities.invokeLater(() -> {
                if (item != results.getSelectedValue() || !slides.get(slide).equals(url)) return;
                image.setIcon(icon);
                for (Component b : gallery.getComponents()) if (b instanceof JButton) b.setVisible(slides.size() > 1);
                gallery.setVisible(icon != null);
            });
        });
    }

    private void visit() {
        var item = results.getSelectedValue();
        if (item != null) browse.accept(item.url(), platform(item));
        else if (source.getSelectedIndex() == 2) browse.accept("https://www.curseforge.com/minecraft/mc-mods", "CurseForge");
        else browse.accept("https://modrinth.com/mods", "Modrinth");
    }

    private void byId() {
        String slug = JOptionPane.showInputDialog(this, "ID или короткое имя проекта Modrinth", search.getText());
        if (slug != null && !slug.isBlank()) resolve(null, slug.strip());
    }

    private void resolve(Project project, String slug) {
        if (project == null && slug == null) return;
        timer.stop();
        MinecraftVersion mc = (MinecraftVersion) version.getSelectedItem();
        LoaderType type = (LoaderType) loader.getSelectedItem();
        run(true, "Проверяем версии и зависимости…", () -> installer.preview(project == null
                ? installer.resolve(slug, mc.id(), type) : catalog.resolve(project, mc.id(), type)), plan -> {
            String changes = "Сборка «" + ui.instances.getSelectedItem() + "» будет использовать Minecraft "
                    + mc.id() + " · " + type + ".\n" + plan.projectName() + "  ·  " + plan.version()
                    + "  ·  " + String.format(Locale.ROOT, "%.2f МБ", plan.size() / 1048576d)
                    + "\n\nФайлы и обязательные зависимости\n" + String.join("\n", plan.filenames())
                    + "\n\nУстанавливайте моды только из доверенных источников.";
            var pane = scroll(paragraph(changes));
            pane.setPreferredSize(scaledSize(410, 210));
            if (JOptionPane.showConfirmDialog(this, pane, "Установить в выбранную сборку?",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
                note("Установка отменена", false);
                return;
            }
            run(true, "Загружаем и проверяем файлы…", () -> {
                GameSession.exclusive(ui.config.gameDirectory(), () -> { installer.install(plan, null); return null; });
                return ModUpdates.installed(ui.config.gameDirectory());
            }, keys -> {
                installed = keys;
                ui.restoreVersion(mc.id());
                ui.loaders.setSelectedItem(type);
                results.repaint();
                details();
                note("Установлено · " + plan.projectName(), false);
            });
        });
    }

    @Override void lockActions(boolean locked) {
        for (var c : List.of(results, search, source, category, loader, version, refresh, byId, install)) c.setEnabled(!locked);
        var selected = results.getSelectedValue();
        install.setEnabled(!locked && selected != null && !installed.contains(selected.key()));
        if (showUpdates != null) showUpdates.setEnabled(!locked);
        previous.setEnabled(!locked && page > 0);
        next.setEnabled(!locked && more);
    }

    @Override public void dispose() {
        timer.stop();
        revision++;
        pictures.shutdownNow();
        super.dispose();
    }

    private static String platform(Project item) {
        return item.source() == Source.CURSEFORGE ? "CurseForge" : "Modrinth";
    }

    private final class Row extends JPanel implements ListCellRenderer<Project> {
        final JLabel icon = new JLabel();
        final JLabel name = text("", 14, true);
        final JLabel subtitle = text("", 12, false);
        Row() {
            super(new BorderLayout(px(12), 0));
            setBorder(padding(6, 9, 6, 9));
            icon.setPreferredSize(scaledSize(46, 46));
            icon.setHorizontalAlignment(SwingConstants.CENTER);
            add(icon, BorderLayout.WEST);
            var copy = transparent(new GridLayout(2, 1));
            copy.add(name);
            copy.add(subtitle);
            add(copy);
        }
        @Override public Component getListCellRendererComponent(JList<? extends Project> list, Project item,
                                                                int index, boolean selected, boolean focus) {
            setBackground(selected ? UIManager.getColor("BC.selected") : list.getBackground());
            name.setText(item.title());
            String state = updates.contains(item.key()) ? "Доступно обновление" :
                    installed.contains(item.key()) ? "Установлен" : item.author();
            subtitle.setText(platform(item) + "  ·  " + state);
            subtitle.setForeground(UIManager.getColor("BC.muted"));
            icon.setIcon(icons.getOrDefault(item.key(), LauncherIcon.BLOCK));
            return this;
        }
    }
}

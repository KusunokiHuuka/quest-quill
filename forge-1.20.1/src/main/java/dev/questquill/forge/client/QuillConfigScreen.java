package dev.questquill.forge.client;

import com.google.common.collect.ImmutableList;
import dev.questquill.core.prompt.LanguageCodes;
import dev.questquill.core.prompt.Languages;
import dev.questquill.core.runtime.ModelCatalog;
import dev.questquill.forge.TranslateConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraftforge.common.ForgeConfigSpec;
import org.jetbrains.annotations.Nullable;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The mod's settings screen (Forge 1.20.1 has no generic one). The first screen has a button per
 * section of the config file and one that deletes the saved translations; a section screen lists
 * its settings with choices where a value has a fixed set: the target language (a list of the
 * languages PLaMo supports, by name), the model size, the GPU layers and every enum
 * ({@code questquill.configuration.<key>.<VALUE>}). Like the game's own options, changes are kept
 * when the section is closed: the file is saved and the mod applies them (Forge does not reload a
 * file the game itself wrote).
 */
public final class QuillConfigScreen extends Screen {
    static final String AUTO = "auto";
    private static final List<Integer> GPU_LAYER_CHOICES = List.of(99, 24, 16, 8, 0);
    private static final int ROW_WIDTH = 310;
    private static final int WIDGET_WIDTH = 150;

    private record Section(String key, List<ForgeConfigSpec.ConfigValue<?>> values) {
    }

    private static List<Section> sections() {
        return List.of(
                new Section("translation", List.of(TranslateConfig.ENABLED, TranslateConfig.TARGET_LANGUAGE,
                        TranslateConfig.AUTO_SHOW_CACHED, TranslateConfig.SHOW_PROGRESS, TranslateConfig.UPDATE_NOTICE,
                        TranslateConfig.FORM,
                        TranslateConfig.TRANSLATE_ITEM_NAMES, TranslateConfig.TRANSLATE_MOD_NAMES)),
                new Section("engine", List.of(TranslateConfig.MODE, TranslateConfig.MODEL, TranslateConfig.ACCELERATOR,
                        TranslateConfig.GPU_LAYERS, TranslateConfig.IDLE_MINUTES, TranslateConfig.MAX_CONCURRENT)),
                new Section("external", List.of(TranslateConfig.SERVER_API, TranslateConfig.SERVER_URL,
                        TranslateConfig.SERVER_MODEL)));
    }

    private final Screen parent;
    /** The section shown; null: the first screen. */
    @Nullable
    private final Section section;
    /** Deletes the saved translations; completes on the render thread with how many there were. First screen only. */
    @Nullable
    private final Supplier<CompletableFuture<Integer>> clearCache;
    /** Runs after changed settings were saved. */
    private final Runnable onSaved;
    /** Values changed on this screen, written when it closes. */
    private final Map<ForgeConfigSpec.ConfigValue<?>, Object> changes = new LinkedHashMap<>();
    /** The clear button's text while it runs or after it ran; null: not pressed yet. */
    @Nullable
    private Component clearStatus;
    private boolean clearing;
    @Nullable
    private Button clearButton;
    private Rows rows;

    /**
     * @param clearCache deletes the saved translations, see {@link #clearCache}
     * @param onSaved    runs after changed settings were saved
     */
    public static Screen create(Screen parent, Supplier<CompletableFuture<Integer>> clearCache, Runnable onSaved) {
        return new QuillConfigScreen(parent, null, clearCache, onSaved);
    }

    private QuillConfigScreen(Screen parent, @Nullable Section section, @Nullable Supplier<CompletableFuture<Integer>> clearCache,
                              Runnable onSaved) {
        super(section == null ? Component.translatable("questquill.configuration.title")
                : Component.translatable("questquill.configuration." + section.key()));
        this.parent = parent;
        this.section = section;
        this.clearCache = clearCache;
        this.onSaved = onSaved;
    }

    @Override
    protected void init() {
        rows = new Rows();
        if (section == null) {
            for (Section s : sections()) {
                rows.add(Component.translatable("questquill.configuration." + s.key()), Button.builder(
                                Component.translatable("questquill.configuration." + s.key() + ".button"),
                                b -> minecraft.setScreen(new QuillConfigScreen(this, s, null, onSaved)))
                        .width(WIDGET_WIDTH)
                        .build());
            }
            if (clearCache != null) {
                rows.add(Component.translatable("questquill.configuration.clearCache"), clearCacheButton());
            }
        } else {
            for (ForgeConfigSpec.ConfigValue<?> v : section.values()) {
                rows.add(label(v), widget(v));
            }
        }
        addWidget(rows);
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(width / 2 - 100, height - 27, 200, 20)
                .build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        rows.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 15, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        save();
        minecraft.setScreen(parent);
    }

    /** Writes the changed values and applies them. */
    private void save() {
        boolean any = false;
        for (Map.Entry<ForgeConfigSpec.ConfigValue<?>, Object> e : changes.entrySet()) {
            if (!Objects.equals(e.getKey().get(), e.getValue())) {
                @SuppressWarnings("unchecked")
                ForgeConfigSpec.ConfigValue<Object> value = (ForgeConfigSpec.ConfigValue<Object>) e.getKey();
                value.set(e.getValue());
                any = true;
            }
        }
        changes.clear();
        if (any) {
            TranslateConfig.SPEC.save();
            onSaved.run();
        }
    }

    // ---- the delete button ----

    /** "Delete all", asking first; then says how many were deleted. */
    private Button clearCacheButton() {
        Button button = Button.builder(clearStatus != null ? clearStatus : Component.translatable("questquill.configuration.clearCache.button"),
                        b -> minecraft.setScreen(new ConfirmScreen(yes -> {
                            if (yes) {
                                clearing = true;
                                clearStatus = Component.translatable("questquill.configuration.clearCache.working");
                                Objects.requireNonNull(clearCache).get().whenComplete((n, err) -> minecraft.execute(() -> {
                                    clearing = false;
                                    clearStatus = err == null
                                            ? Component.translatable("questquill.configuration.clearCache.done", n)
                                            : Component.translatable("questquill.configuration.clearCache.failed");
                                    if (clearButton != null) {
                                        clearButton.setMessage(clearStatus);
                                        clearButton.active = true;
                                    }
                                }));
                            }
                            minecraft.setScreen(this);
                        }, Component.translatable("questquill.clear_cache.title"),
                                Component.translatable("questquill.clear_cache.body"),
                                Component.translatable("questquill.clear_cache.confirm"), CommonComponents.GUI_CANCEL)))
                .tooltip(Tooltip.create(Component.translatable("questquill.configuration.clearCache.tooltip")))
                .width(WIDGET_WIDTH)
                .build();
        button.active = !clearing;
        clearButton = button;
        return button;
    }

    // ---- one setting ----

    private static String key(ForgeConfigSpec.ConfigValue<?> v) {
        List<String> path = v.getPath();
        return path.get(path.size() - 1);
    }

    private static Component label(ForgeConfigSpec.ConfigValue<?> v) {
        return Component.translatable("questquill.configuration." + key(v));
    }

    /** The setting's {@code .tooltip} text, or else its comment in the file. */
    @Nullable
    private static Tooltip tooltip(ForgeConfigSpec.ConfigValue<?> v) {
        String k = "questquill.configuration." + key(v) + ".tooltip";
        if (I18n.exists(k)) {
            return Tooltip.create(Component.translatable(k));
        }
        ForgeConfigSpec.ValueSpec spec = spec(v);
        String comment = spec == null ? null : spec.getComment();
        return comment == null || comment.isBlank() ? null : Tooltip.create(Component.literal(comment));
    }

    @Nullable
    private static ForgeConfigSpec.ValueSpec spec(ForgeConfigSpec.ConfigValue<?> v) {
        Object o = TranslateConfig.SPEC.getSpec().get(v.getPath());
        return o instanceof ForgeConfigSpec.ValueSpec s ? s : null;
    }

    /** The value as it is on this screen (changed or as saved). */
    private Object current(ForgeConfigSpec.ConfigValue<?> v) {
        return changes.containsKey(v) ? changes.get(v) : v.get();
    }

    private AbstractWidget widget(ForgeConfigSpec.ConfigValue<?> v) {
        Object value = current(v);
        if (v == TranslateConfig.TARGET_LANGUAGE) {
            return languageButton(v);
        }
        if (v == TranslateConfig.MODEL) {
            return choice(v, ModelCatalog.SIZES, v2 -> Component.translatable("questquill.configuration.model." + v2));
        }
        if (v == TranslateConfig.GPU_LAYERS) {
            List<Integer> choices = new ArrayList<>(GPU_LAYER_CHOICES);
            int set = (Integer) value;
            if (set > 0 && set < 99 && !choices.contains(set)) {
                choices.add(1, set); // a value set in the file stays selectable (99 and above: "all")
            }
            return choice(v, choices, n -> n >= 99
                    ? Component.translatable("questquill.configuration.gpuLayers.all")
                    : n == 0 ? Component.translatable("questquill.configuration.gpuLayers.cpu")
                    : Component.translatable("questquill.configuration.gpuLayers.some", n));
        }
        if (value instanceof Boolean) {
            return choice(v, List.of(true, false), b -> b ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF);
        }
        if (value instanceof Enum<?> e) {
            List<Object> values = new ArrayList<>(Arrays.asList(e.getDeclaringClass().getEnumConstants()));
            return choice(v, values, o -> {
                String k = "questquill.configuration." + key(v) + "." + ((Enum<?>) o).name();
                return I18n.exists(k) ? Component.translatable(k) : Component.literal(((Enum<?>) o).name());
            });
        }
        if (value instanceof Integer) {
            return intBox(v);
        }
        return textBox(v);
    }

    /** A button cycling through {@code values} (shift-click goes back), showing only the value. */
    private <T> CycleButton<T> choice(ForgeConfigSpec.ConfigValue<?> v, List<T> values, Function<T, Component> label) {
        @SuppressWarnings("unchecked")
        T set = (T) current(v);
        T initial = values.contains(set) ? set : values.get(0);
        Tooltip tooltip = tooltip(v);
        return CycleButton.<T>builder(label)
                .withValues(values)
                .withInitialValue(initial)
                .displayOnlyValue()
                .withTooltip(x -> tooltip)
                .create(0, 0, WIDGET_WIDTH, 20, label(v), (b, chosen) -> changes.put(v, chosen));
    }

    /** Opens a list of the languages PLaMo supports. */
    private Button languageButton(ForgeConfigSpec.ConfigValue<?> v) {
        String set = (String) current(v);
        return Button.builder(Component.translatable("questquill.configuration.targetLanguage.value", languageLabel(set)),
                        b -> minecraft.setScreen(new LanguagePickScreen(this, set, chosen -> changes.put(v, chosen))))
                .tooltip(tooltip(v))
                .width(WIDGET_WIDTH)
                .build();
    }

    /** A number in the setting's range; red while it is not one, and then not kept. */
    private EditBox intBox(ForgeConfigSpec.ConfigValue<?> v) {
        ForgeConfigSpec.ValueSpec spec = spec(v);
        ForgeConfigSpec.Range<Integer> range = spec == null ? null : spec.getRange();
        // its border is drawn around it: one less on each side lines it up with the buttons
        EditBox box = new EditBox(font, 0, 0, WIDGET_WIDTH - 2, 18, label(v));
        box.setMaxLength(6);
        box.setValue(String.valueOf(current(v)));
        box.setTooltip(tooltip(v));
        box.setResponder(text -> {
            Integer n = null;
            try {
                n = Integer.parseInt(text.strip());
            } catch (NumberFormatException ignored) {
                // left null
            }
            boolean ok = n != null && (range == null || range.test(n));
            box.setTextColor(ok ? 0xE0E0E0 : 0xFF5555);
            if (ok) {
                changes.put(v, n);
            } else {
                changes.remove(v);
            }
        });
        return box;
    }

    private EditBox textBox(ForgeConfigSpec.ConfigValue<?> v) {
        // its border is drawn around it: one less on each side lines it up with the buttons
        EditBox box = new EditBox(font, 0, 0, WIDGET_WIDTH - 2, 18, label(v));
        box.setMaxLength(512);
        box.setValue(String.valueOf(current(v)));
        box.moveCursorToStart();
        box.setTooltip(tooltip(v));
        box.setResponder(text -> changes.put(v, text.strip()));
        return box;
    }

    // ---- the language names, shared with LanguagePickScreen ----

    /** "日本語 (日本)", or "自動: 日本語 (日本)" for auto. */
    static Component languageLabel(String setting) {
        String s = setting == null ? AUTO : setting.strip().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.equals(AUTO)) {
            return Component.translatable("questquill.configuration.targetLanguage.auto", localeName(gameLocale()));
        }
        return localeName(s);
    }

    static Component localeName(String locale) {
        LanguageInfo info = Minecraft.getInstance().getLanguageManager().getLanguage(locale);
        return info != null ? info.toComponent() : Component.literal(locale);
    }

    static String gameLocale() {
        return Minecraft.getInstance().options.languageCode;
    }

    /**
     * Joke and historical languages the model would read as a living one: Pirate and upside-down
     * English as English, Classical Chinese as Traditional Chinese.
     */
    private static final Set<String> NOT_REAL = Set.of("en_pt", "en_ud", "lzh");

    /**
     * Minecraft locales PLaMo 3 Translate can translate into, by name as the game shows them
     * (Deutsch next to Deutsch, not sorted by code), the game's own language first.
     */
    static List<String> supportedLocales() {
        Map<String, LanguageInfo> all = Minecraft.getInstance().getLanguageManager().getLanguages();
        List<String> out = new ArrayList<>();
        for (String code : all.keySet()) {
            if (!NOT_REAL.contains(code) && Languages.isSupported(LanguageCodes.fromMinecraft(code))) {
                out.add(code);
            }
        }
        Collator collator = Collator.getInstance(Locale.ROOT);
        out.sort(Comparator.<String, String>comparing(c -> all.get(c).name(), collator)
                .thenComparing(c -> all.get(c).region(), collator));
        String game = gameLocale();
        if (out.remove(game)) {
            out.add(0, game);
        }
        return out;
    }

    // ---- the list ----

    private final class Rows extends ContainerObjectSelectionList<Rows.Row> {
        Rows() {
            super(QuillConfigScreen.this.minecraft, QuillConfigScreen.this.width, QuillConfigScreen.this.height,
                    32, QuillConfigScreen.this.height - 32, 24);
        }

        void add(Component label, AbstractWidget widget) {
            addEntry(new Row(label, widget));
        }

        @Override
        public int getRowWidth() {
            return ROW_WIDTH;
        }

        @Override
        protected int getScrollbarPosition() {
            return width / 2 + ROW_WIDTH / 2 + 10;
        }

        final class Row extends ContainerObjectSelectionList.Entry<Row> {
            private final Component label;
            private final AbstractWidget widget;

            Row(Component label, AbstractWidget widget) {
                this.label = label;
                this.widget = widget;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight, int mouseX, int mouseY,
                               boolean hovered, float partialTick) {
                int labelWidth = rowWidth - WIDGET_WIDTH - 8;
                g.drawString(font, font.substrByWidth(label, labelWidth).getString(), left, top + 6, 0xFFFFFF);
                if (hovered && mouseX < left + labelWidth) {
                    labelTooltip(labelWidth);
                }
                int inset = widget instanceof EditBox ? 1 : 0;
                widget.setX(left + rowWidth - WIDGET_WIDTH + inset);
                widget.setY(top + inset);
                widget.render(g, mouseX, mouseY, partialTick);
            }

            /** The label explains the setting too: its widget's tooltip, after the whole label if it was cut. */
            private void labelTooltip(int labelWidth) {
                Minecraft mc = QuillConfigScreen.this.minecraft;
                List<FormattedCharSequence> lines = new ArrayList<>();
                if (font.width(label) > labelWidth) {
                    lines.addAll(Tooltip.splitTooltip(mc, label));
                }
                Tooltip tip = widget.getTooltip();
                if (tip != null) {
                    lines.addAll(tip.toCharSequence(mc));
                }
                if (!lines.isEmpty()) {
                    setTooltipForNextRenderPass(lines);
                }
            }

            @Override
            public List<? extends GuiEventListener> children() {
                return ImmutableList.of(widget);
            }

            @Override
            public List<? extends NarratableEntry> narratables() {
                return ImmutableList.of(widget);
            }
        }
    }
}

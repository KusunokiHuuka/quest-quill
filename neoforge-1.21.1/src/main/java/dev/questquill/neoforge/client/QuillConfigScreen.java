package dev.questquill.neoforge.client;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import dev.questquill.core.prompt.LanguageCodes;
import dev.questquill.core.prompt.Languages;
import dev.questquill.core.runtime.ModelCatalog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * NeoForge's config screen with choices instead of text boxes where a value has a fixed set:
 * the target language (a list of the languages PLaMo supports, by name), the model size and the
 * GPU layers; enum values show a readable name ({@code questquill.configuration.<key>.<VALUE>}).
 * The first screen also has a button that deletes the saved translations.
 */
public final class QuillConfigScreen extends ConfigurationScreen.ConfigurationSectionScreen {
    /** Same as NeoForge's private constants. */
    private static final String SECTION = "neoforge.configuration.uitext.section";
    private static final String SECTION_TEXT = "neoforge.configuration.uitext.sectiontext";
    static final String AUTO = "auto";
    private static final List<Integer> GPU_LAYER_CHOICES = List.of(99, 24, 16, 8, 0);

    /** Deletes the saved translations; completes on the render thread with how many there were. Only on the first screen. */
    @Nullable
    private final Supplier<CompletableFuture<Integer>> clearCache;
    /** The clear button's text while it runs or after it ran; null: not pressed yet. */
    @Nullable
    private Component clearStatus;
    private boolean clearing;

    /** @param clearCache deletes the saved translations, see {@link #clearCache} */
    public static Screen create(ModContainer mod, Screen parent, Supplier<CompletableFuture<Integer>> clearCache) {
        return new ConfigurationScreen(mod, parent,
                (screen, type, config, title) -> new QuillConfigScreen(screen, type, config, title, clearCache));
    }

    private QuillConfigScreen(Screen parent, ModConfig.Type type, ModConfig config, Component title,
                              Supplier<CompletableFuture<Integer>> clearCache) {
        super(parent, type, config, title);
        this.clearCache = clearCache;
    }

    private QuillConfigScreen(Context parentContext, Screen parent, Map<String, Object> valueSpecs, String key,
                              Set<? extends UnmodifiableConfig.Entry> entries, Component title) {
        super(parentContext, parent, valueSpecs, key, entries, title);
        this.clearCache = null;
    }

    @Override
    protected Collection<? extends Element> createSyntheticValues() {
        return clearCache == null ? List.of() : List.of(clearCacheButton());
    }

    /** "Delete all", asking first; then says how many were deleted. */
    private Element clearCacheButton() {
        Component tooltip = Component.translatable("questquill.configuration.clearCache.tooltip");
        Button button = Button.builder(clearStatus != null ? clearStatus : Component.translatable("questquill.configuration.clearCache.button"),
                        b -> minecraft.setScreen(new ConfirmScreen(yes -> {
                            if (yes) {
                                clearing = true;
                                clearStatus = Component.translatable("questquill.configuration.clearCache.working");
                                clearCache.get().whenComplete((n, err) -> minecraft.execute(() -> {
                                    clearing = false;
                                    clearStatus = err == null
                                            ? Component.translatable("questquill.configuration.clearCache.done", n)
                                            : Component.translatable("questquill.configuration.clearCache.failed");
                                    if (minecraft.screen == this) { // not closed while deleting
                                        rebuild();
                                    }
                                }));
                            }
                            minecraft.setScreen(this);
                        }, Component.translatable("questquill.clear_cache.title"),
                                Component.translatable("questquill.clear_cache.body"),
                                Component.translatable("questquill.clear_cache.confirm"), CommonComponents.GUI_CANCEL)))
                .tooltip(Tooltip.create(tooltip))
                .width(Button.DEFAULT_WIDTH)
                .build();
        button.active = !clearing;
        return new Element(Component.translatable("questquill.configuration.clearCache"), tooltip, button, false);
    }

    @Override
    protected Element createSection(String key, UnmodifiableConfig subconfig, UnmodifiableConfig subsection) {
        if (subconfig.isEmpty()) {
            return null;
        }
        // as NeoForge's, but the section screens are this class too
        return new Element(Component.translatable(SECTION, getTranslationComponent(key)), getTooltipComponent(key, null),
                Button.builder(Component.translatable(SECTION, Component.translatable(
                                        I18n.exists(getTranslationKey(key) + ".button") ? getTranslationKey(key) + ".button" : SECTION_TEXT)),
                                button -> minecraft.setScreen(sectionCache.computeIfAbsent(key,
                                        k -> new QuillConfigScreen(context, this, subconfig.valueMap(), key, subsection.entrySet(),
                                                Component.translatable(getTranslationKey(key))).rebuild())))
                        .tooltip(Tooltip.create(getTooltipComponent(key, null)))
                        .width(Button.DEFAULT_WIDTH)
                        .build(),
                false);
    }

    @Override
    protected Element createStringValue(String key, Predicate<String> tester, Supplier<String> source, Consumer<String> target) {
        return switch (key) {
            case "model" -> choice(key, ModelCatalog.SIZES, source, target,
                    v -> Component.translatable("questquill.configuration.model." + v));
            case "targetLanguage" -> languageButton(key, source, target);
            default -> super.createStringValue(key, tester, source, target);
        };
    }

    @Override
    protected Element createIntegerValue(String key, ModConfigSpec.ValueSpec spec, Supplier<Integer> source, Consumer<Integer> target) {
        if (!key.equals("gpuLayers")) {
            return super.createIntegerValue(key, spec, source, target);
        }
        List<Integer> choices = new ArrayList<>(GPU_LAYER_CHOICES);
        int set = source.get();
        if (set > 0 && set < 99 && !choices.contains(set)) {
            choices.add(1, set); // a value set in the file stays selectable (99 and above: "all")
        }
        return choice(key, choices, source, target, v -> v >= 99
                ? Component.translatable("questquill.configuration.gpuLayers.all")
                : v == 0 ? Component.translatable("questquill.configuration.gpuLayers.cpu")
                : Component.translatable("questquill.configuration.gpuLayers.some", v));
    }

    @Override
    protected <T extends Enum<T>> Element createEnumValue(String key, ModConfigSpec.ValueSpec spec, Supplier<T> source, Consumer<T> target) {
        @SuppressWarnings("unchecked")
        Class<T> clazz = (Class<T>) spec.getClazz();
        List<T> values = java.util.Arrays.stream(clazz.getEnumConstants()).filter(spec::test).toList();
        return choice(key, values, source, target, v -> {
            String k = "questquill.configuration." + key + "." + v.name();
            return I18n.exists(k) ? Component.translatable(k) : Component.literal(v.name());
        });
    }

    /** A button cycling through {@code values} (shift-click goes back), showing only the value. */
    private <T> Element choice(String key, List<T> values, Supplier<T> source, Consumer<T> target,
                               java.util.function.Function<T, Component> label) {
        T current = values.contains(source.get()) ? source.get() : values.get(0);
        Component tooltip = getTooltipComponent(key, null);
        CycleButton<T> button = CycleButton.<T>builder(label::apply)
                .withValues(values)
                .withInitialValue(current)
                .displayOnlyValue()
                .withTooltip(v -> Tooltip.create(tooltip))
                .create(0, 0, Button.DEFAULT_WIDTH, Button.DEFAULT_HEIGHT, getTranslationComponent(key), (b, newValue) -> {
                    if (!newValue.equals(source.get())) {
                        undoManager.add(v -> {
                            target.accept(v);
                            onChanged(key);
                        }, newValue, v -> {
                            target.accept(v);
                            onChanged(key);
                        }, source.get());
                    }
                });
        return new Element(getTranslationComponent(key), tooltip, button);
    }

    /** Opens a list of the languages PLaMo supports. */
    private Element languageButton(String key, Supplier<String> source, Consumer<String> target) {
        Button button = Button.builder(Component.translatable("questquill.configuration.targetLanguage.value", languageLabel(source.get())),
                        b -> minecraft.setScreen(new LanguagePickScreen(this, source.get(), chosen -> {
                            if (!chosen.equals(source.get())) {
                                undoManager.add(v -> {
                                    target.accept(v);
                                    onChanged(key);
                                }, chosen, v -> {
                                    target.accept(v);
                                    onChanged(key);
                                }, source.get());
                            }
                        })))
                .tooltip(Tooltip.create(getTooltipComponent(key, null)))
                .width(Button.DEFAULT_WIDTH)
                .build();
        return new Element(getTranslationComponent(key), getTooltipComponent(key, null), button);
    }

    /** "日本語 (日本)", or "自動 (日本語 (日本))" for auto. */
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
        java.text.Collator collator = java.text.Collator.getInstance(Locale.ROOT);
        out.sort(java.util.Comparator.<String, String>comparing(c -> all.get(c).name(), collator)
                .thenComparing(c -> all.get(c).region(), collator));
        String game = gameLocale();
        if (out.remove(game)) {
            out.add(0, game);
        }
        return out;
    }
}

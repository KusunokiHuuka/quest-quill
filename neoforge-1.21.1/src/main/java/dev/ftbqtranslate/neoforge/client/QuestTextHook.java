package dev.ftbqtranslate.neoforge.client;

import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.BaseQuestFile;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import dev.ftb.mods.ftbquests.quest.translation.TranslationKey;
import dev.ftb.mods.ftbquests.quest.translation.TranslationManager;
import dev.ftb.mods.ftbquests.quest.translation.TranslationTable;
import dev.ftbqtranslate.core.LineTranslator;
import dev.ftbqtranslate.core.QuestTextTranslator;
import dev.ftbqtranslate.core.display.DisplayState;
import dev.ftbqtranslate.core.prompt.LanguageCodes;
import dev.ftbqtranslate.core.prompt.Languages;
import dev.ftbqtranslate.neoforge.TranslateConfig;
import dev.ftbqtranslate.neoforge.mixin.TranslationManagerAccessor;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides, for every quest text lookup on the client, what the quest book shows. Called by
 * {@code TranslationManagerMixin} at the head of {@code getStringTranslation} /
 * {@code getStringListTranslation}; {@code null} means "leave it to FTB Quests".
 *
 * <p>Per field (title, subtitle, description, ...):
 * <ol>
 *   <li>The player's own translation ({@link Overrides}) wins, then the pack's own text in the
 *       target language. Both are shown even when the game runs in another language
 *       ({@code targetLanguage}).</li>
 *   <li>Otherwise the cached PLaMo translation of the source text (the quest file's fallback
 *       locale, normally {@code en_us}), line by line; lines not cached yet stay original.</li>
 *   <li>A quest switched to {@link DisplayState#ORIGINAL} shows the source text, also where the
 *       pack has its own translation.</li>
 * </ol>
 * Never active on the server side or in edit mode, so translated text cannot be saved into the
 * quest files. Only reads the in-memory cache; translating is started by the translate key.
 */
public final class QuestTextHook {
    private static final Map<Long, DisplayState> STATES = new ConcurrentHashMap<>();
    private static final Map<String, Memo> MEMO = new ConcurrentHashMap<>();
    private static final Object NONE = new Object();
    private static volatile int generation;
    private static volatile TranslatorService service;

    private QuestTextHook() {
    }

    /** Resolved per lookup; the result for one object field. */
    private record Memo(int generation, Object source, Object result) {
    }

    /** Languages for one quest file. */
    public record Langs(String sourceLocale, String targetLocale, String sourceLang, String targetLang) {
    }

    public static void init(TranslatorService s) {
        service = s;
    }

    // ---- called from the mixin (render thread, also anything else that reads quest text) ----

    @Nullable
    public static Optional<String> string(TranslationManager tm, QuestObjectBase object, String locale, TranslationKey key) {
        Langs langs = activeLangs(object);
        if (langs == null) {
            return null;
        }
        Map<String, TranslationTable> tables = tables(tm);
        String k = key(object, key);
        DisplayState state = state(object);
        boolean auto = TranslateConfig.AUTO_SHOW_CACHED.get();

        if (hasOfficial(tables, langs, k)) {
            if (state == DisplayState.ORIGINAL) {
                Optional<String> src = sourceString(tables, langs, k);
                return src.isPresent() ? src : null;
            }
            if (!state.showsTranslation(auto)) {
                return null;
            }
            Overrides o = overrides();
            if (o != null && o.contains(langs.targetLocale(), k)) {
                return o.string(langs.targetLocale(), k);
            }
            // the pack's table: FTB shows it by itself when the game runs in the target language
            return langs.targetLocale().equals(locale) ? null : tables.get(langs.targetLocale()).getStringTranslation(k);
        }
        if (!state.showsTranslation(auto)) {
            return null;
        }
        Optional<String> source = sourceString(tables, langs, k);
        if (source.isEmpty() || source.get().isBlank()) {
            return null;
        }
        Object r = memo(object, key, source.get(), langs);
        return r instanceof String s ? Optional.of(s) : null;
    }

    @Nullable
    public static Optional<List<String>> list(TranslationManager tm, QuestObjectBase object, String locale, TranslationKey key) {
        Langs langs = activeLangs(object);
        if (langs == null) {
            return null;
        }
        Map<String, TranslationTable> tables = tables(tm);
        String k = key(object, key);
        DisplayState state = state(object);
        boolean auto = TranslateConfig.AUTO_SHOW_CACHED.get();

        if (hasOfficial(tables, langs, k)) {
            if (state == DisplayState.ORIGINAL) {
                Optional<List<String>> src = sourceList(tables, langs, k);
                return src.isPresent() ? src : null;
            }
            if (!state.showsTranslation(auto)) {
                return null;
            }
            Overrides o = overrides();
            if (o != null && o.contains(langs.targetLocale(), k)) {
                return o.list(langs.targetLocale(), k);
            }
            return langs.targetLocale().equals(locale) ? null : tables.get(langs.targetLocale()).getStringListTranslation(k);
        }
        if (!state.showsTranslation(auto)) {
            return null;
        }
        Optional<List<String>> source = sourceList(tables, langs, k);
        if (source.isEmpty() || source.get().isEmpty()) {
            return null;
        }
        Object r = memo(object, key, source.get(), langs);
        @SuppressWarnings("unchecked")
        Optional<List<String>> out = r instanceof List<?> l ? Optional.of((List<String>) l) : null;
        return out;
    }

    // ---- shared with the key handler ----

    /** Source/target languages for this object, or null when the mod has nothing to do. */
    @Nullable
    public static Langs activeLangs(QuestObjectBase object) {
        if (!TranslateConfig.SPEC.isLoaded() || !TranslateConfig.ENABLED.get() || service == null) {
            return null;
        }
        BaseQuestFile file = object.getQuestFile();
        if (!(file instanceof ClientQuestFile) || file.isServerSide() || file.canEdit()) {
            return null;
        }
        return langs(file);
    }

    /**
     * Languages for a quest file, or null when source and target are the same language or one of
     * them is not a language PLaMo 3 Translate supports ({@link #unsupportedLocale}).
     */
    @Nullable
    public static Langs langs(BaseQuestFile file) {
        String target = targetLocale();
        String source = file.getFallbackLocale();
        String tl = LanguageCodes.fromMinecraft(target);
        String sl = LanguageCodes.fromMinecraft(source);
        if (tl.equals(sl) || !Languages.isSupported(tl) || !Languages.isSupported(sl)) {
            return null;
        }
        return new Langs(source, target, sl, tl);
    }

    /** The target or quest-text locale when the model cannot translate it, else null. */
    @Nullable
    public static String unsupportedLocale(BaseQuestFile file) {
        String target = targetLocale();
        if (!Languages.isSupported(LanguageCodes.fromMinecraft(target))) {
            return target;
        }
        String source = file.getFallbackLocale();
        return Languages.isSupported(LanguageCodes.fromMinecraft(source)) ? null : source;
    }

    public static String targetLocale() {
        String explicit = TranslateConfig.explicitTargetLocale();
        return explicit != null ? explicit : Minecraft.getInstance().options.languageCode;
    }

    /** Same as FTB's private {@code TranslationManager.makeKey}. */
    public static String key(QuestObjectBase object, TranslationKey key) {
        return object.getObjectType().getId() + "." + QuestObjectBase.getCodeString(object) + "." + key.getName();
    }

    public static Map<String, TranslationTable> tables(TranslationManager tm) {
        return ((TranslationManagerAccessor) tm).ftbqtranslate$map();
    }

    public static Optional<String> sourceString(Map<String, TranslationTable> tables, Langs langs, String key) {
        TranslationTable t = tables.get(langs.sourceLocale());
        return t == null ? Optional.empty() : t.getStringTranslation(key);
    }

    public static Optional<List<String>> sourceList(Map<String, TranslationTable> tables, Langs langs, String key) {
        TranslationTable t = tables.get(langs.sourceLocale());
        return t == null ? Optional.empty() : t.getStringListTranslation(key);
    }

    /**
     * True when the field has a human translation in the target language: the player's override
     * or the pack's own text. Those are shown as they are and never machine translated.
     */
    public static boolean hasOfficial(Map<String, TranslationTable> tables, Langs langs, String key) {
        Overrides o = overrides();
        if (o != null && o.contains(langs.targetLocale(), key)) {
            return true;
        }
        TranslationTable t = tables.get(langs.targetLocale());
        return t != null && t.contains(key);
    }

    @Nullable
    private static Overrides overrides() {
        TranslatorService s = service;
        return s == null ? null : s.overrides();
    }

    /** Tasks and rewards follow their quest; everything else has its own state. */
    public static long owner(QuestObjectBase object) {
        if (object instanceof Task t) {
            return t.getQuest().id;
        }
        if (object instanceof Reward r) {
            return r.getQuest().id;
        }
        return object.id;
    }

    public static DisplayState state(QuestObjectBase object) {
        return STATES.getOrDefault(owner(object), DisplayState.DEFAULT);
    }

    public static DisplayState state(long owner) {
        return STATES.getOrDefault(owner, DisplayState.DEFAULT);
    }

    public static void setState(long owner, DisplayState state) {
        if (state == DisplayState.DEFAULT) {
            STATES.remove(owner);
        } else {
            STATES.put(owner, state);
        }
        invalidate();
    }

    public static void resetStates() {
        STATES.clear();
        invalidate();
    }

    /** Forget resolved text (after new translations, a state change or a config change). */
    public static void invalidate() {
        generation++;
        MEMO.clear();
    }

    // ---- resolution ----

    private static Object memo(QuestObjectBase object, TranslationKey key, Object source, Langs langs) {
        String mk = object.id + "/" + key.ordinal() + "/" + langs.targetLang();
        int gen = generation;
        Memo m = MEMO.get(mk);
        if (m != null && m.generation == gen && m.source.equals(source)) {
            return m.result;
        }
        Object result = resolve(source, langs);
        // a cache that is still loading resolves to NONE; loading bumps the generation
        MEMO.put(mk, new Memo(gen, source, result));
        return result;
    }

    private static Object resolve(Object source, Langs langs) {
        TranslatorService s = service;
        QuestTextTranslator qt = s == null ? null : s.translator(langs);
        if (qt == null) {
            return NONE;
        }
        LineTranslator lines = qt.lineTranslator();
        if (source instanceof String line) {
            Optional<String> t = lines.cached(line);
            return t.isPresent() && !t.get().equals(line) ? t.get() : NONE;
        }
        @SuppressWarnings("unchecked")
        List<String> src = (List<String>) source;
        List<String> out = new ArrayList<>(src.size());
        boolean any = false;
        for (String line : src) {
            Optional<String> t = lines.cached(line);
            if (t.isPresent() && !Objects.equals(t.get(), line)) {
                any = true;
                out.add(t.get());
            } else {
                out.add(line);
            }
        }
        return any ? List.copyOf(out) : NONE;
    }
}

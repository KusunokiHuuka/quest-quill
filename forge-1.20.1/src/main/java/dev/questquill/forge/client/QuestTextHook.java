package dev.questquill.forge.client;

import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.BaseQuestFile;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import dev.questquill.core.LineTranslator;
import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.display.DisplayState;
import dev.questquill.core.display.InvisibleSpaces;
import dev.questquill.core.service.Langs;
import dev.questquill.core.service.Overrides;
import dev.questquill.core.service.TranslatorService;
import dev.questquill.forge.TranslateConfig;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides, for every quest text FTB Quests turns into components on the client, what the quest
 * book shows. FTB Quests 2001.x keeps the raw text in the quest objects; the mixins hand it here
 * right before it is parsed ({@link #string}, {@link #list}) and parse what comes back.
 *
 * <p>Per line:
 * <ol>
 *   <li>The player's own translation ({@link Overrides}, the whole field) wins.</li>
 *   <li>A line that is one lang key ({@link QuestLang}) with text in the target language is the
 *       pack's own translation: shown as it is (without {@link InvisibleSpaces}), never machine
 *       translated.</li>
 *   <li>Otherwise the cached PLaMo translation of the source text (the line itself, or a key's
 *       {@code en_us} text); lines not cached yet stay as they are.</li>
 *   <li>A quest switched to {@link DisplayState#ORIGINAL} shows the source text, also where the
 *       pack has its own translation.</li>
 * </ol>
 * Never active on the server side or in edit mode, so translated text cannot be saved into the
 * quest files. Only reads the in-memory cache; translating is started by the translate key.
 */
public final class QuestTextHook {
    /** FTB Quests 2001.x does not record the quest text's language. */
    public static final String SOURCE_LOCALE = "en_us";

    private static final Map<Long, DisplayState> STATES = new ConcurrentHashMap<>();
    private static volatile TranslatorService service;

    private QuestTextHook() {
    }

    /** The texts of a quest object; the names are FTB Quests 2101's, used as override keys. */
    public enum TextField {
        TITLE("title"),
        QUEST_SUBTITLE("quest_subtitle"),
        QUEST_DESC("quest_desc"),
        CHAPTER_SUBTITLE("chapter_subtitle");

        private final String key;

        TextField(String key) {
            this.key = key;
        }
    }

    /**
     * One raw line. {@code source}: the text to translate (the line, or a key's source-language
     * text), null when a key has none. {@code official}: the target language's text of a key.
     */
    public record Line(String raw, @Nullable String key, @Nullable String source, @Nullable String official) {
        public boolean translatable() {
            return official == null && source != null && !source.isBlank();
        }
    }

    public static void init(TranslatorService s) {
        service = s;
    }

    // ---- called from the mixins (render thread) ----

    /** The raw text to parse for a single-line field. */
    public static String string(QuestObjectBase object, TextField field, String raw) {
        if (raw.isEmpty()) {
            return raw;
        }
        List<String> out = display(object, field, List.of(raw), false);
        return out == null || out.isEmpty() ? raw : out.get(0);
    }

    /** The raw lines to parse for a multi-line field (also what the description's pages are cut from). */
    public static List<String> list(QuestObjectBase object, TextField field, List<String> raw) {
        if (raw.isEmpty()) {
            return raw;
        }
        List<String> out = display(object, field, raw, true);
        return out == null ? raw : out;
    }

    /** The lines to show instead of {@code raw}, or null for "as FTB Quests would". */
    @Nullable
    private static List<String> display(QuestObjectBase object, TextField field, List<String> raw, boolean isList) {
        Langs langs = activeLangs(object);
        if (langs == null) {
            return null;
        }
        List<Line> lines = resolve(raw, langs);
        if (lines == null) {
            return null; // lang tables still loading: shown again once they are
        }
        DisplayState state = state(object);
        if (state == DisplayState.ORIGINAL) {
            List<String> out = new ArrayList<>(lines.size());
            for (Line l : lines) {
                out.add(l.key != null && l.source != null ? l.source : l.raw);
            }
            return out;
        }
        if (!state.showsTranslation(TranslateConfig.AUTO_SHOW_CACHED.get())) {
            return null;
        }
        Overrides o = overrides();
        String k = key(object, field);
        if (o != null && o.contains(langs.targetLocale(), k)) {
            if (isList) {
                Optional<List<String>> l = o.list(langs.targetLocale(), k);
                return l.orElse(null);
            }
            Optional<String> s = o.string(langs.targetLocale(), k);
            return s.map(List::of).orElse(null);
        }
        LineTranslator lt = lineTranslator(langs);
        List<String> out = new ArrayList<>(lines.size());
        boolean changed = false;
        for (Line l : lines) {
            String shown = l.raw;
            if (l.official != null) {
                shown = InvisibleSpaces.drop(l.official);
            } else if (lt != null && l.translatable()) {
                Optional<String> t = lt.cached(l.source);
                if (t.isPresent() && !t.get().equals(l.source)) {
                    shown = t.get();
                }
            }
            changed |= !shown.equals(l.raw);
            out.add(shown);
        }
        return changed ? out : null;
    }

    // ---- shared with the key handler ----

    /**
     * The raw lines with their source and official texts, or null while a lang table they need
     * is still loading.
     */
    @Nullable
    public static List<Line> resolve(List<String> raw, Langs langs) {
        Map<String, String> sourceTable = null;
        Map<String, String> targetTable = null;
        List<Line> out = new ArrayList<>(raw.size());
        for (String r : raw) {
            String key = QuestLang.keyOf(r);
            if (key == null) {
                out.add(new Line(r, null, r, null));
                continue;
            }
            if (sourceTable == null) {
                sourceTable = QuestLang.table(langs.sourceLocale());
                targetTable = QuestLang.table(langs.targetLocale());
                if (sourceTable == null || targetTable == null) {
                    return null;
                }
            }
            out.add(new Line(r, key, sourceTable.get(key), targetTable.get(key)));
        }
        return out;
    }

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
        return TargetLanguage.langs(SOURCE_LOCALE);
    }

    /** The target or quest-text locale when the model cannot translate it, else null. */
    @Nullable
    public static String unsupportedLocale() {
        return TargetLanguage.unsupportedLocale(SOURCE_LOCALE);
    }

    public static String targetLocale() {
        return TargetLanguage.configured();
    }

    /** The override key, as FTB Quests 2101 names the field ({@code quest.0123456789ABCDEF.title}). */
    public static String key(QuestObjectBase object, TextField field) {
        return object.getObjectType().getId() + "." + QuestObjectBase.getCodeString(object) + "." + field.key;
    }

    /** True when the player's override has this field. */
    public static boolean hasOverride(Langs langs, String key) {
        Overrides o = overrides();
        return o != null && o.contains(langs.targetLocale(), key);
    }

    @Nullable
    private static Overrides overrides() {
        TranslatorService s = service;
        return s == null ? null : s.overrides();
    }

    @Nullable
    private static LineTranslator lineTranslator(Langs langs) {
        TranslatorService s = service;
        QuestTextTranslator qt = s == null ? null : s.translator(langs);
        return qt == null ? null : qt.lineTranslator();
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
    }

    public static void resetStates() {
        STATES.clear();
    }
}

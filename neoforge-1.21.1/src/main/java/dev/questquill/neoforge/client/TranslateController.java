package dev.questquill.neoforge.client;

import com.mojang.logging.LogUtils;
import dev.architectury.networking.NetworkManager;
import dev.ftb.mods.ftblibrary.ui.ScreenWrapper;
import dev.ftb.mods.ftblibrary.ui.TextBox;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import dev.ftb.mods.ftbquests.net.RequestTranslationTableMessage;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import dev.ftb.mods.ftbquests.quest.translation.TranslationKey;
import dev.ftb.mods.ftbquests.quest.translation.TranslationTable;
import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.display.DisplayState;
import dev.questquill.core.markup.Markup;
import dev.questquill.core.markup.TagSyntax;
import dev.questquill.core.schedule.TranslationScheduler.Priority;
import dev.questquill.core.service.Langs;
import dev.questquill.core.service.Overrides;
import dev.questquill.core.service.TranslatorService;
import dev.questquill.neoforge.TranslateConfig;
import dev.questquill.neoforge.mixin.ftbquests.BaseScreenAccessor;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * FTB Quests glue: the translate keys in the quest book and refreshing it when translations
 * arrive. The overlay, engine start and sending are {@link TranslateUi}'s. Everything here runs on
 * the client main thread; only created when FTB Quests is loaded.
 *
 * <ul>
 *   <li>{@code G}: translate the open quest, or switch it between translated and original.</li>
 *   <li>{@code Shift+G}: translate the whole selected chapter in the background; again to stop.</li>
 *   <li>{@code Ctrl+G}: translate the open quest again, replacing its cached translation.</li>
 * </ul>
 */
public final class TranslateController {
    private static final Logger LOG = LogUtils.getLogger();
    public static final KeyMapping TRANSLATE_KEY = TranslateUi.TRANSLATE_KEY;
    public static final KeyMapping CHAPTER_KEY = TranslateUi.BATCH_KEY;
    public static final KeyMapping RETRANSLATE_KEY = TranslateUi.RETRANSLATE_KEY;

    /** Queue group of a chapter batch (a quest's own requests use its id, a {@code Long}). */
    private record ChapterGroup(long chapterId) {
    }

    /** Queue group of the chapters that are left, one after the other. */
    private record BookGroup() {
    }

    private static final BookGroup BOOK = new BookGroup();

    private final TranslateUi ui;
    private final TranslatorService service;
    private final Set<Long> dirtyObjects = new LinkedHashSet<>();
    private final Set<String> requestedTables = new HashSet<>();
    private boolean dirtyAll;
    private boolean tableRequestPending;
    private boolean overridesChecked;

    public TranslateController(TranslateUi ui) {
        this.ui = ui;
        this.service = ui.service();
        ui.addScreen(s -> questScreen(s) != null, s -> {
            Chapter shown = questScreen(s).getSelectedChapter().orElse(null);
            return ui.batchRunning(BOOK) || (shown != null && ui.batchRunning(new ChapterGroup(shown.id)));
        });
        ui.onCacheLoaded(() -> dirtyAll = true);
    }

    /** Translations requested and not finished yet (quests and guides). */
    public boolean busy() {
        return ui.busy();
    }

    // ---- events ----

    public void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        QuestScreen qs = questScreen(event.getScreen());
        if (qs == null) {
            return;
        }
        TranslateUi.Key key = TranslateUi.key(event);
        if (key == null) {
            return;
        }
        Runnable action = switch (key) {
            case BATCH -> () -> onChapterKey(qs);
            case RETRANSLATE -> () -> onQuestKey(qs, true);
            case TRANSLATE -> () -> onQuestKey(qs, false);
        };
        if (((BaseScreenAccessor) qs).questquill$focusedWidget() instanceof TextBox box && box.isFocused()) {
            return;
        }
        event.setCanceled(true);
        action.run();
    }

    public void onScreenOpening(ScreenEvent.Opening event) {
        if (questScreen(event.getNewScreen()) == null || !TranslateConfig.ENABLED.get()) {
            return;
        }
        requestTargetTable();
        refreshOverrides();
        if (TranslateConfig.AUTO_SHOW_CACHED.get() && !service.isLoaded()) {
            ui.loadCache(null);
        }
    }

    /**
     * Ask for the target-language table right after joining, before the quest book is opened:
     * when it arrives FTB Quests rebuilds an open quest book, which would close the viewed quest.
     */
    public void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        tableRequestPending = true;
    }

    public void onClientTick(ClientTickEvent.Post event) {
        if (tableRequestPending && Minecraft.getInstance().player != null && ClientQuestFile.exists()) {
            tableRequestPending = false;
            if (TranslateConfig.ENABLED.get()) {
                requestTargetTable();
            }
        }
        if (!dirtyAll && dirtyObjects.isEmpty()) {
            return;
        }
        QuestTextHook.invalidate();
        if (ClientQuestFile.exists()) {
            ClientQuestFile file = ClientQuestFile.INSTANCE;
            boolean chapters = dirtyAll;
            if (dirtyAll) {
                file.clearCachedData();
            } else {
                for (long id : dirtyObjects) {
                    QuestObjectBase o = file.getBase(id);
                    if (o != null) {
                        o.clearCachedData();
                        chapters |= o instanceof Chapter;
                    }
                }
            }
            boolean refreshChapters = chapters;
            boolean all = dirtyAll;
            Set<Long> dirty = Set.copyOf(dirtyObjects);
            file.getQuestScreen().ifPresent(qs -> {
                // only what changed: refreshing the viewed quest scrolls it back to its top, which a
                // batch working on other quests must not do to the player reading it
                Quest viewed = qs.getViewedQuest();
                if (all || (viewed != null && dirty.contains(viewed.id))) {
                    qs.refreshViewQuestPanel();
                }
                Chapter shown = qs.getSelectedChapter().orElse(null);
                if (all || (shown != null && (dirty.contains(shown.id) || !shown.getQuestLinks().isEmpty()
                        || shown.getQuests().stream().anyMatch(q -> dirty.contains(q.id))))) {
                    qs.refreshQuestPanel();
                }
                if (refreshChapters) {
                    qs.refreshChapterPanel();
                }
            });
        }
        dirtyAll = false;
        dirtyObjects.clear();
    }

    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        requestedTables.clear();
        tableRequestPending = false;
        QuestTextHook.resetStates();
    }

    /** Config saved (file edited or config screen): new settings apply to every quest. Progress was reset. */
    public void onConfigChanged() {
        QuestTextHook.resetStates();
        dirtyAll = true;
        requestedTables.clear();
        if (ClientQuestFile.exists() && questScreen(Minecraft.getInstance().screen) != null) {
            requestTargetTable();
            refreshOverrides();
        }
    }

    // ---- G and Ctrl+G: the open quest ----

    /** @param force Ctrl+G: translate every machine-translated field again, replacing the cache */
    private void onQuestKey(QuestScreen qs, boolean force) {
        Quest quest = qs.getViewedQuest();
        KeyMapping pressed = force ? RETRANSLATE_KEY : TRANSLATE_KEY;
        if (quest == null) {
            notice(Component.translatable("questquill.msg.open_quest", pressed.getTranslatedKeyMessage()));
            return;
        }
        long questId = quest.id;
        Runnable retry = () -> {
            QuestScreen again = questScreen(Minecraft.getInstance().screen);
            if (again != null && again.getViewedQuest() != null && again.getViewedQuest().id == questId) {
                onQuestKey(again, force);
            }
        };
        Langs langs = checkReady(quest, retry);
        if (langs == null) {
            return;
        }
        QuestTextTranslator qt = service.translator(langs);
        if (qt == null) {
            return;
        }
        List<Field> fields = collect(quest, langs);
        if (fields.stream().allMatch(f -> f.official) && (force || fields.isEmpty())) {
            notice(Component.translatable("questquill.msg.nothing"));
            return;
        }
        if (force) {
            if (!ui.engineReady(retry)) {
                return;
            }
            QuestTextHook.setState(questId, DisplayState.TRANSLATED);
            dirtyObjects.add(questId);
            notice(Component.translatable("questquill.msg.retranslating"));
            submitOpen(langs, fields, qt, questId, true);
            return;
        }
        boolean missing = TranslateUi.anyMissing(jobs(fields), qt.lineTranslator());
        DisplayState current = QuestTextHook.state(questId);
        if (current == DisplayState.DEFAULT && fields.stream().allMatch(f -> f.official && !f.override)
                && langs.targetLocale().equals(Minecraft.getInstance().options.languageCode)) {
            // FTB already shows the pack's own translation (the game runs in the target language),
            // whatever autoShowCached says: the first press must show the original.
            // Not so for the player's overrides: FTB does not show them, the first press must
            current = DisplayState.TRANSLATED;
        }
        DisplayState.KeyAction action = current.onKey(TranslateConfig.AUTO_SHOW_CACHED.get(), missing);
        if (action.translateMissing() && !ui.engineReady(retry)) {
            return;
        }
        QuestTextHook.setState(questId, action.next());
        dirtyObjects.add(questId);
        if (action.translateMissing()) {
            submitOpen(langs, fields, qt, questId, false);
        }
    }

    // ---- Shift+G: the selected chapter ----

    private void onChapterKey(QuestScreen qs) {
        if (ui.stopBatch(BOOK)) {
            notice(Component.translatable("questquill.msg.book_cancelled"));
            return;
        }
        Chapter chapter = qs.getSelectedChapter().orElse(null);
        if (chapter == null) {
            notice(Component.translatable("questquill.msg.open_chapter"));
            return;
        }
        long chapterId = chapter.id;
        if (ui.stopBatch(new ChapterGroup(chapterId))) {
            notice(Component.translatable("questquill.msg.chapter_cancelled", chapter.getTitle()));
            return;
        }
        Runnable retry = () -> {
            QuestScreen again = questScreen(Minecraft.getInstance().screen);
            if (again != null && again.getSelectedChapter().map(c -> c.id == chapterId).orElse(false)) {
                onChapterKey(again);
            }
        };
        Langs langs = checkReady(chapter, retry);
        if (langs == null) {
            return;
        }
        QuestTextTranslator qt = service.translator(langs);
        if (qt == null) {
            return;
        }
        List<Field> fields = collectChapter(chapter, langs);
        if (fields.isEmpty()) {
            notice(Component.translatable("questquill.msg.nothing_chapter"));
            return;
        }
        boolean missing = TranslateUi.anyMissing(jobs(fields), qt.lineTranslator());
        if (missing && !ui.engineReady(retry)) {
            return;
        }
        boolean auto = TranslateConfig.AUTO_SHOW_CACHED.get();
        boolean shownBefore = chapter.getQuests().stream().allMatch(q -> QuestTextHook.state(q.id).showsTranslation(auto));
        showTranslated(chapter);
        if (!missing) {
            notice(TranslateUi.withUntranslated(Component.translatable("questquill.msg.chapter_done", chapter.getTitle()),
                    TranslateUi.untranslated(jobs(fields), qt.lineTranslator())));
            if (shownBefore) { // else the key was pressed to see this chapter translated
                offerTheRest(chapter, langs, qt);
            }
            return;
        }
        int run = ui.startBatch(new ChapterGroup(chapterId));
        notice(Component.translatable("questquill.msg.chapter_started", chapter.getTitle(), chapter.getQuests().size(),
                CHAPTER_KEY.getTranslatedKeyMessage()));
        ui.submit(langs, jobs(fields), qt, new ChapterGroup(chapterId), Priority.BATCH, false, this::onLineDone)
                .whenComplete((v, err) -> Minecraft.getInstance().execute(() -> {
                    if (ui.finishBatch(new ChapterGroup(chapterId), run) && err == null) {
                        ui.finished(TranslateUi.withUntranslated(
                                Component.translatable("questquill.msg.chapter_finished", chapter.getTitle()),
                                TranslateUi.untranslated(jobs(fields), qt.lineTranslator())));
                    }
                }));
    }

    /** The chapter reads translated from now on, also with autoShowCached off. */
    private void showTranslated(Chapter chapter) {
        showTranslated(chapter.id);
        chapter.getQuests().forEach(q -> showTranslated(q.id));
    }

    private void showTranslated(long id) {
        if (!QuestTextHook.state(id).showsTranslation(TranslateConfig.AUTO_SHOW_CACHED.get())) {
            dirtyObjects.add(id);
        }
        QuestTextHook.setState(id, DisplayState.TRANSLATED);
    }

    // ---- Shift+G on a chapter that is done: the chapters that are left ----

    /** The chapters the player sees that have something to translate, from the one after {@code from} on. */
    private static List<Chapter> chaptersLeft(Chapter from, Langs langs, QuestTextTranslator qt) {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        List<Chapter> all = new ArrayList<>(file.getVisibleChapters(file.selfTeamData));
        Collections.rotate(all, -all.indexOf(from) - 1);
        return all.stream()
                .filter(c -> TranslateUi.anyMissing(jobs(collectChapter(c, langs)), qt.lineTranslator()))
                .toList();
    }

    private void offerTheRest(Chapter chapter, Langs langs, QuestTextTranslator qt) {
        List<Chapter> left = chaptersLeft(chapter, langs, qt);
        if (left.isEmpty()) {
            notice(Component.translatable("questquill.msg.book_done"));
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Screen book = mc.screen;
        List<Long> ids = left.stream().map(c -> c.id).toList();
        mc.setScreen(new ConfirmScreen(yes -> {
            mc.setScreen(book);
            if (yes) {
                translateChapters(ids);
            }
        }, Component.translatable("questquill.book.title"),
                Component.translatable("questquill.book.body", chapter.getTitle(), left.size(),
                        left.stream().mapToInt(c -> c.getQuests().size()).sum(), CHAPTER_KEY.getTranslatedKeyMessage()),
                Component.translatable("questquill.book.confirm"), CommonComponents.GUI_CANCEL));
    }

    private void translateChapters(List<Long> ids) {
        Chapter first = chapter(ids.get(0));
        Runnable retry = () -> {
            if (questScreen(Minecraft.getInstance().screen) != null) {
                translateChapters(ids);
            }
        };
        Langs langs = first == null ? null : checkReady(first, retry);
        if (langs == null || !ui.engineReady(retry)) {
            return;
        }
        int run = ui.startBatch(BOOK);
        notice(Component.translatable("questquill.msg.book_started", ids.size(), CHAPTER_KEY.getTranslatedKeyMessage()));
        translateNext(ids, 0, 0, langs, run);
    }

    /**
     * Chapter {@code i} of the list, then the ones after it. One at a time: preparing the prompts of
     * a whole book at once would stop the game for a moment. {@code langs}: the languages it started with.
     */
    private void translateNext(List<Long> ids, int i, int untranslated, Langs langs, int run) {
        if (!ui.batchRunning(BOOK, run)) {
            return; // stopped, logged out or the config changed
        }
        if (i == ids.size()) {
            ui.finishBatch(BOOK, run);
            ui.finished(TranslateUi.withUntranslated(Component.translatable("questquill.msg.book_finished"), untranslated));
            return;
        }
        Chapter chapter = chapter(ids.get(i));
        if (chapter == null) { // gone: the quests were edited meanwhile
            translateNext(ids, i + 1, untranslated, langs, run);
            return;
        }
        QuestTextTranslator qt = langs.equals(QuestTextHook.activeLangs(chapter)) ? service.translator(langs) : null;
        if (qt == null) { // edit mode or another language since: the rest is not what was asked for
            ui.finishBatch(BOOK, run);
            ui.finished(Component.translatable("questquill.msg.book_cancelled"));
            return;
        }
        showTranslated(chapter);
        List<TranslateUi.Job> jobs = jobs(collectChapter(chapter, langs));
        ui.batchStep(BOOK, i + 1, ids.size());
        ui.submit(langs, jobs, qt, BOOK, Priority.BATCH, false, this::onLineDone)
                .whenComplete((v, err) -> Minecraft.getInstance().execute(() -> {
                    if (err != null) {
                        ui.finishBatch(BOOK, run); // the overlay says why
                        return;
                    }
                    translateNext(ids, i + 1, untranslated + TranslateUi.untranslated(jobs, qt.lineTranslator()), langs, run);
                }));
    }

    @Nullable
    private static Chapter chapter(long id) {
        return ClientQuestFile.exists() && ClientQuestFile.INSTANCE.getBase(id) instanceof Chapter c ? c : null;
    }

    // ---- shared ----

    /**
     * The languages to translate {@code object} with, or null (with a message) when the mod
     * should not translate now. While the cache loads, runs {@code retry} once it is loaded.
     */
    @Nullable
    private Langs checkReady(QuestObjectBase object, Runnable retry) {
        if (!TranslateConfig.ENABLED.get()) {
            notice(Component.translatable("questquill.msg.disabled"));
            return null;
        }
        if (object.getQuestFile().canEdit()) {
            notice(Component.translatable("questquill.msg.edit_mode"));
            return null;
        }
        Langs langs = QuestTextHook.activeLangs(object);
        if (langs == null) {
            String unsupported = QuestTextHook.unsupportedLocale(object.getQuestFile());
            if (unsupported != null) {
                error(Component.translatable("questquill.error.unsupported_language", languageName(unsupported)));
            } else {
                notice(Component.translatable("questquill.msg.same_language", languageName(QuestTextHook.targetLocale())));
            }
            return null;
        }
        if (!ui.cacheReady(retry)) {
            return null;
        }
        return langs;
    }

    /**
     * One translatable field. {@code official}: a human translation exists, never machine translated;
     * {@code override}: it is the player's own (shown by this mod only, not by FTB Quests).
     */
    private record Field(QuestObjectBase object, List<String> lines, boolean list, boolean official,
                         boolean override, @Nullable String context) {
    }

    private static List<Field> collect(Quest quest, Langs langs) {
        Map<String, TranslationTable> tables = QuestTextHook.tables(quest.getQuestFile().getTranslationManager());
        String questTitle = plain(QuestTextHook.sourceString(tables, langs, QuestTextHook.key(quest, TranslationKey.TITLE)).orElse(""));
        String chapterTitle = plain(QuestTextHook.sourceString(tables, langs,
                QuestTextHook.key(quest.getChapter(), TranslationKey.TITLE)).orElse(""));

        List<Field> out = new ArrayList<>();
        addString(out, tables, langs, quest, TranslationKey.TITLE, chapterTitle);
        addString(out, tables, langs, quest, TranslationKey.QUEST_SUBTITLE, questTitle);
        addList(out, tables, langs, quest, TranslationKey.QUEST_DESC, questTitle);
        for (Task task : quest.getTasks()) {
            addString(out, tables, langs, task, TranslationKey.TITLE, questTitle);
        }
        for (Reward reward : quest.getRewards()) {
            addString(out, tables, langs, reward, TranslationKey.TITLE, questTitle);
        }
        return out;
    }

    /** The chapter's title and subtitle, then every quest in it. */
    private static List<Field> collectChapter(Chapter chapter, Langs langs) {
        Map<String, TranslationTable> tables = QuestTextHook.tables(chapter.getQuestFile().getTranslationManager());
        String chapterTitle = plain(QuestTextHook.sourceString(tables, langs,
                QuestTextHook.key(chapter, TranslationKey.TITLE)).orElse(""));
        List<Field> out = new ArrayList<>();
        addString(out, tables, langs, chapter, TranslationKey.TITLE, null);
        addList(out, tables, langs, chapter, TranslationKey.CHAPTER_SUBTITLE, chapterTitle);
        for (Quest q : chapter.getQuests()) {
            out.addAll(collect(q, langs));
        }
        return out;
    }

    private static void addString(List<Field> out, Map<String, TranslationTable> tables, Langs langs,
                                  QuestObjectBase object, TranslationKey key, @Nullable String context) {
        String k = QuestTextHook.key(object, key);
        Optional<String> src = QuestTextHook.sourceString(tables, langs, k);
        if (src.isPresent() && !src.get().isBlank()) {
            out.add(new Field(object, List.of(src.get()), false, QuestTextHook.hasOfficial(tables, langs, k),
                    QuestTextHook.hasOverride(langs, k), context));
        }
    }

    private static void addList(List<Field> out, Map<String, TranslationTable> tables, Langs langs,
                                QuestObjectBase object, TranslationKey key, @Nullable String context) {
        String k = QuestTextHook.key(object, key);
        QuestTextHook.sourceList(tables, langs, k)
                .filter(l -> l.stream().anyMatch(s -> !s.isBlank()))
                .ifPresent(l -> out.add(new Field(object, l, true, QuestTextHook.hasOfficial(tables, langs, k),
                        QuestTextHook.hasOverride(langs, k), context)));
    }

    @Nullable
    private static String plain(String raw) {
        if (raw.isBlank()) {
            return null;
        }
        String p = Markup.plainTextOf(raw, TagSyntax.ANGLE).strip();
        return p.isEmpty() ? null : p;
    }

    // ---- overrides ----

    /** Re-reads the player's override file if it changed since the book was last opened. */
    private void refreshOverrides() {
        Overrides overrides = service.overrides();
        String locale = QuestTextHook.targetLocale();
        Overrides.Change change = overrides.refresh(locale);
        boolean first = !overridesChecked;
        overridesChecked = true;
        String fileName = overrides.file(locale).getFileName().toString();
        switch (change) {
            case UNCHANGED -> {
                return;
            }
            case LOADED -> {
                if (!first) {
                    notice(Component.translatable("questquill.msg.overrides_loaded", overrides.size(), fileName));
                }
            }
            case FAILED -> error(overrides.errorLine() > 0
                    ? Component.translatable("questquill.error.overrides_line", fileName, overrides.errorLine())
                    : Component.translatable("questquill.error.overrides", fileName, overrides.lastError()));
            case REMOVED -> {
                // nothing to say: the file is gone
            }
        }
        dirtyAll = true;
        QuestTextHook.invalidate();
    }

    // ---- target-language table ----

    /**
     * FTB Quests only syncs the tables for en_us, the fallback and the game language. With an
     * explicit {@code targetLanguage}, ask the server for that table too so the pack's own
     * translations win over machine translation.
     */
    private void requestTargetTable() {
        String target = TranslateConfig.explicitTargetLocale();
        if (target == null || !ClientQuestFile.exists() || !requestedTables.add(target)) {
            return;
        }
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        if (target.equals(Minecraft.getInstance().options.languageCode) || target.equals(file.getFallbackLocale())
                || QuestTextHook.tables(file.getTranslationManager()).containsKey(target)) {
            return;
        }
        try {
            NetworkManager.sendToServer(new RequestTranslationTableMessage(target));
        } catch (RuntimeException e) {
            LOG.warn("Could not request the {} quest translation table", target, e);
        }
    }

    // ---- helpers ----

    @Nullable
    private static QuestScreen questScreen(@Nullable Screen screen) {
        return screen instanceof ScreenWrapper w && w.getGui() instanceof QuestScreen qs ? qs : null;
    }

    private void notice(Component c) {
        ui.notice(c);
    }

    private void error(Component c) {
        ui.error(c);
    }

    private static Component languageName(String locale) {
        return TranslateUi.languageName(locale);
    }

    /** Machine-translated fields as jobs; each job's owner is the quest (or chapter) id to refresh. */
    private static List<TranslateUi.Job> jobs(List<Field> fields) {
        List<TranslateUi.Job> out = new ArrayList<>();
        for (Field f : fields) {
            if (!f.official) {
                out.add(new TranslateUi.Job(f.lines, f.list, f.context, QuestTextHook.owner(f.object)));
            }
        }
        return out;
    }

    private void submitOpen(Langs langs, List<Field> fields, QuestTextTranslator qt, long questId, boolean force) {
        ui.submitOpen(langs, jobs(fields), qt, questId, force, this::onLineDone);
    }

    private void onLineDone(Object owner) {
        dirtyObjects.add((Long) owner);
    }
}

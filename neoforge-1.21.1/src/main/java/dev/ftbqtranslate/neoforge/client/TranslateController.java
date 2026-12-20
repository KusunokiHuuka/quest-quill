package dev.ftbqtranslate.neoforge.client;

import com.mojang.blaze3d.platform.InputConstants;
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
import dev.ftbqtranslate.core.LineTranslator;
import dev.ftbqtranslate.core.QuestTextTranslator;
import dev.ftbqtranslate.core.display.DisplayState;
import dev.ftbqtranslate.core.engine.BackendException;
import dev.ftbqtranslate.core.markup.Markup;
import dev.ftbqtranslate.core.markup.TagSyntax;
import dev.ftbqtranslate.core.runtime.Consent;
import dev.ftbqtranslate.core.runtime.ManagedServerBackend;
import dev.ftbqtranslate.core.runtime.Platform;
import dev.ftbqtranslate.core.schedule.TranslationScheduler.Priority;
import dev.ftbqtranslate.neoforge.TranslateConfig;
import dev.ftbqtranslate.neoforge.mixin.BaseScreenAccessor;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Client glue: the translate keys in the quest book, the progress overlay, and refreshing the
 * quest book when translations arrive. Everything here runs on the client main thread.
 *
 * <ul>
 *   <li>{@code G}: translate the open quest, or switch it between translated and original.</li>
 *   <li>{@code Shift+G}: translate the whole selected chapter in the background; again to stop.</li>
 *   <li>{@code Ctrl+G}: translate the open quest again, replacing its cached translation.</li>
 * </ul>
 */
public final class TranslateController {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long NOTICE_MS = 4000;
    private static final long ERROR_MS = 10000;
    private static final int ANY_MODIFIER = GLFW.GLFW_MOD_SHIFT | GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_ALT | GLFW.GLFW_MOD_SUPER;

    public static final KeyMapping TRANSLATE_KEY = new KeyMapping("key.ftbqtranslate.translate",
            KeyConflictContext.GUI, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.ftbqtranslate");
    public static final KeyMapping CHAPTER_KEY = new KeyMapping("key.ftbqtranslate.translate_chapter",
            KeyConflictContext.GUI, KeyModifier.SHIFT, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.ftbqtranslate");
    public static final KeyMapping RETRANSLATE_KEY = new KeyMapping("key.ftbqtranslate.retranslate",
            KeyConflictContext.GUI, KeyModifier.CONTROL, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.ftbqtranslate");

    /** Queue group of a chapter batch (a quest's own requests use its id, a {@code Long}). */
    private record ChapterGroup(long chapterId) {
    }

    private final TranslatorService service;
    private final Set<Long> dirtyObjects = new LinkedHashSet<>();
    private final Set<String> requestedTables = new HashSet<>();
    private final Set<Long> runningChapters = new HashSet<>();
    private boolean dirtyAll;
    private boolean tableRequestPending;
    private boolean overridesChecked;

    /** Submissions waiting for the glossary. */
    private int preparing;
    private int total;
    private int done;
    /** Groups (a quest id or a chapter) that had a failure: the first one cancels the rest of the group. */
    private final Set<Object> failedGroups = new HashSet<>();
    /**
     * Bumped when logging out or changing the config: callbacks of work started before then no
     * longer touch the counters, which were reset.
     */
    private int epoch;
    private Component notice;
    private long noticeUntil;
    private Component error;
    private long errorUntil;

    public TranslateController(TranslatorService service) {
        this.service = service;
    }

    /** Translations requested and not finished yet. */
    public boolean busy() {
        return preparing > 0 || total > done;
    }

    // ---- events ----

    public void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        QuestScreen qs = questScreen(event.getScreen());
        if (qs == null) {
            return;
        }
        int key = event.getKeyCode();
        int scan = event.getScanCode();
        int mods = event.getModifiers();
        Runnable action;
        if (matches(CHAPTER_KEY, key, scan, mods)) {
            action = () -> onChapterKey(qs);
        } else if (matches(RETRANSLATE_KEY, key, scan, mods)) {
            action = () -> onQuestKey(qs, true);
        } else if (matches(TRANSLATE_KEY, key, scan, mods)) {
            action = () -> onQuestKey(qs, false);
        } else {
            return;
        }
        if (((BaseScreenAccessor) qs).ftbqtranslate$focusedWidget() instanceof TextBox box && box.isFocused()) {
            return;
        }
        event.setCanceled(true);
        action.run();
    }

    /**
     * Like {@link KeyMapping#isActiveAndMatches}, but takes the modifiers from the key event
     * instead of polling the keyboard, so scripted key presses with modifiers work too.
     */
    static boolean matches(KeyMapping mapping, int keyCode, int scanCode, int mods) {
        if (mapping.isUnbound() || !mapping.getKey().equals(InputConstants.getKey(keyCode, scanCode))) {
            return false;
        }
        int ctrl = Minecraft.ON_OSX ? GLFW.GLFW_MOD_SUPER : GLFW.GLFW_MOD_CONTROL;
        return switch (mapping.getKeyModifier()) {
            case SHIFT -> (mods & GLFW.GLFW_MOD_SHIFT) != 0 && (mods & ctrl) == 0;
            case CONTROL -> (mods & ctrl) != 0 && (mods & GLFW.GLFW_MOD_SHIFT) == 0;
            case ALT -> (mods & GLFW.GLFW_MOD_ALT) != 0;
            case NONE -> (mods & ANY_MODIFIER) == 0;
        };
    }

    public void onScreenOpening(ScreenEvent.Opening event) {
        if (questScreen(event.getNewScreen()) == null || !TranslateConfig.ENABLED.get()) {
            return;
        }
        requestTargetTable();
        refreshOverrides();
        if (TranslateConfig.AUTO_SHOW_CACHED.get() && !service.isLoaded()) {
            loadCache(null);
        }
    }

    public void onScreenRender(ScreenEvent.Render.Post event) {
        if (questScreen(event.getScreen()) == null) {
            return;
        }
        long now = Util.getMillis();
        List<Component> lines = new ArrayList<>(4);
        Component engine = engineStatus();
        if (engine != null) {
            lines.add(engine);
        }
        if (preparing > 0 && service.glossaryBuilding()) {
            lines.add(Component.translatable("ftbqtranslate.overlay.glossary"));
        }
        if (total > done) {
            lines.add(runningChapters.isEmpty()
                    ? Component.translatable("ftbqtranslate.overlay.progress", done, total)
                    : Component.translatable("ftbqtranslate.overlay.progress_chapter", done, total,
                    CHAPTER_KEY.getTranslatedKeyMessage()));
        }
        if (notice != null && now < noticeUntil) {
            lines.add(notice);
        }
        if (error != null && now < errorUntil) {
            lines.add(error);
        }
        if (lines.isEmpty()) {
            return;
        }
        GuiGraphics g = event.getGuiGraphics();
        Font font = Minecraft.getInstance().font;
        Screen screen = event.getScreen();
        // long messages (some languages need more room) wrap instead of running off the screen
        List<FormattedCharSequence> rows = new ArrayList<>();
        for (Component line : lines) {
            rows.addAll(font.split(line, Math.max(100, screen.width - 20)));
        }
        g.pose().pushPose();
        // above FTB's quest book (max z 2000) and its tooltips (+100)
        g.pose().translate(0, 0, 2500);
        int y = screen.height - 14 - (rows.size() - 1) * 11;
        for (FormattedCharSequence row : rows) {
            int w = font.width(row);
            int x = (screen.width - w) / 2;
            g.fill(x - 3, y - 2, x + w + 3, y + 9, 0xC0000000);
            g.drawString(font, row, x, y, 0xFFFFFF, false);
            y += 11;
        }
        g.pose().popPose();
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
            file.getQuestScreen().ifPresent(qs -> {
                qs.refreshViewQuestPanel();
                qs.refreshQuestPanel();
                if (refreshChapters) {
                    qs.refreshChapterPanel();
                }
            });
        }
        dirtyAll = false;
        dirtyObjects.clear();
        if (total > 0 && total == done) {
            total = 0;
            done = 0;
            failedGroups.clear();
        }
    }

    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        requestedTables.clear();
        tableRequestPending = false;
        QuestTextHook.resetStates();
        resetProgress();
    }

    /**
     * Cancels running chapters and forgets all progress. Work already sent may still finish (and
     * fill the cache); its callbacks are ignored ({@link #epoch}).
     */
    private void resetProgress() {
        for (long id : runningChapters) {
            service.cancel(new ChapterGroup(id));
        }
        runningChapters.clear();
        epoch++;
        preparing = 0;
        total = 0;
        done = 0;
        failedGroups.clear();
    }

    /** Config saved (file edited or config screen): new settings apply to every quest. */
    public void onConfigChanged() {
        QuestTextHook.resetStates();
        resetProgress();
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
            notice(Component.translatable("ftbqtranslate.msg.open_quest", pressed.getTranslatedKeyMessage()));
            return;
        }
        long questId = quest.id;
        Runnable retry = () -> {
            QuestScreen again = questScreen(Minecraft.getInstance().screen);
            if (again != null && again.getViewedQuest() != null && again.getViewedQuest().id == questId) {
                onQuestKey(again, force);
            }
        };
        QuestTextHook.Langs langs = checkReady(quest, retry);
        if (langs == null) {
            return;
        }
        QuestTextTranslator qt = service.translator(langs);
        if (qt == null) {
            return;
        }
        List<Field> fields = collect(quest, langs);
        if (fields.stream().allMatch(f -> f.official) && (force || fields.isEmpty())) {
            notice(Component.translatable("ftbqtranslate.msg.nothing"));
            return;
        }
        if (force) {
            if (!engineReady(retry)) {
                return;
            }
            QuestTextHook.setState(questId, DisplayState.TRANSLATED);
            dirtyObjects.add(questId);
            notice(Component.translatable("ftbqtranslate.msg.retranslating"));
            submit(langs, fields, qt, questId, Priority.INTERACTIVE, true);
            return;
        }
        boolean missing = anyMissing(fields, qt.lineTranslator());
        DisplayState current = QuestTextHook.state(questId);
        if (current == DisplayState.DEFAULT && fields.stream().allMatch(f -> f.official)
                && langs.targetLocale().equals(Minecraft.getInstance().options.languageCode)) {
            // FTB already shows the pack's own translation (the game runs in the target language),
            // whatever autoShowCached says: the first press must show the original
            current = DisplayState.TRANSLATED;
        }
        DisplayState.KeyAction action = current.onKey(TranslateConfig.AUTO_SHOW_CACHED.get(), missing);
        if (action.translateMissing() && !engineReady(retry)) {
            return;
        }
        QuestTextHook.setState(questId, action.next());
        dirtyObjects.add(questId);
        if (action.translateMissing()) {
            submit(langs, fields, qt, questId, Priority.INTERACTIVE, false);
        }
    }

    // ---- Shift+G: the selected chapter ----

    private void onChapterKey(QuestScreen qs) {
        Chapter chapter = qs.getSelectedChapter().orElse(null);
        if (chapter == null) {
            notice(Component.translatable("ftbqtranslate.msg.open_chapter"));
            return;
        }
        long chapterId = chapter.id;
        if (runningChapters.remove(chapterId)) {
            service.cancel(new ChapterGroup(chapterId));
            notice(Component.translatable("ftbqtranslate.msg.chapter_cancelled", chapter.getTitle()));
            return;
        }
        Runnable retry = () -> {
            QuestScreen again = questScreen(Minecraft.getInstance().screen);
            if (again != null && again.getSelectedChapter().map(c -> c.id == chapterId).orElse(false)) {
                onChapterKey(again);
            }
        };
        QuestTextHook.Langs langs = checkReady(chapter, retry);
        if (langs == null) {
            return;
        }
        QuestTextTranslator qt = service.translator(langs);
        if (qt == null) {
            return;
        }
        List<Field> fields = collectChapter(chapter, langs);
        if (fields.isEmpty()) {
            notice(Component.translatable("ftbqtranslate.msg.nothing_chapter"));
            return;
        }
        boolean missing = anyMissing(fields, qt.lineTranslator());
        if (missing && !engineReady(retry)) {
            return;
        }
        // the chapter reads translated from now on, also with autoShowCached off
        QuestTextHook.setState(chapterId, DisplayState.TRANSLATED);
        for (Quest q : chapter.getQuests()) {
            QuestTextHook.setState(q.id, DisplayState.TRANSLATED);
        }
        dirtyAll = true;
        if (!missing) {
            notice(Component.translatable("ftbqtranslate.msg.chapter_done", chapter.getTitle()));
            return;
        }
        runningChapters.add(chapterId);
        notice(Component.translatable("ftbqtranslate.msg.chapter_started", chapter.getTitle(), chapter.getQuests().size(),
                CHAPTER_KEY.getTranslatedKeyMessage()));
        submit(langs, fields, qt, new ChapterGroup(chapterId), Priority.BATCH, false)
                .whenComplete((v, err) -> Minecraft.getInstance().execute(() -> {
                    if (runningChapters.remove(chapterId) && err == null) {
                        notice(Component.translatable("ftbqtranslate.msg.chapter_finished", chapter.getTitle()));
                    }
                }));
    }

    // ---- shared ----

    /**
     * The languages to translate {@code object} with, or null (with a message) when the mod
     * should not translate now. While the cache loads, runs {@code retry} once it is loaded.
     */
    @Nullable
    private QuestTextHook.Langs checkReady(QuestObjectBase object, Runnable retry) {
        if (!TranslateConfig.ENABLED.get()) {
            notice(Component.translatable("ftbqtranslate.msg.disabled"));
            return null;
        }
        if (object.getQuestFile().canEdit()) {
            notice(Component.translatable("ftbqtranslate.msg.edit_mode"));
            return null;
        }
        QuestTextHook.Langs langs = QuestTextHook.activeLangs(object);
        if (langs == null) {
            String unsupported = QuestTextHook.unsupportedLocale(object.getQuestFile());
            if (unsupported != null) {
                error(Component.translatable("ftbqtranslate.error.unsupported_language", languageName(unsupported)));
            } else {
                notice(Component.translatable("ftbqtranslate.msg.same_language", languageName(QuestTextHook.targetLocale())));
            }
            return null;
        }
        if (!service.isLoaded()) {
            notice(Component.translatable("ftbqtranslate.msg.loading"));
            loadCache(retry);
            return null;
        }
        return langs;
    }

    private static boolean anyMissing(List<Field> fields, LineTranslator lines) {
        return fields.stream()
                .filter(f -> !f.official)
                .anyMatch(f -> f.lines.stream().anyMatch(l -> lines.cached(l).isEmpty()));
    }

    /**
     * MANAGED mode: the engine can run here, and the player agreed to any download it needs. When
     * a download is needed and not agreed yet, asks, and runs {@code retry} after "agree".
     */
    private boolean engineReady(Runnable retry) {
        ManagedServerBackend managed = service.managed();
        if (managed == null) {
            return true;
        }
        if (!managed.isSupported()) {
            error(Component.translatable("ftbqtranslate.error.unsupported", Platform.current().toString()));
            return false;
        }
        long bytes = managed.bytesToDownload();
        if (bytes == 0 || Consent.isGiven(service.home())) {
            return true;
        }
        Minecraft mc = Minecraft.getInstance();
        Screen bookScreen = mc.screen;
        mc.setScreen(new DownloadConsentScreen(bookScreen, TranslateConfig.MODEL.get(), bytes, service.home(), () -> {
            try {
                Consent.give(service.home());
            } catch (IOException e) {
                LOG.error("Could not record the download consent", e);
                error(Component.translatable("ftbqtranslate.error.failed", rootMessage(e)));
                return;
            }
            retry.run();
        }));
        return false;
    }

    /** Loads the cache off-thread; then refreshes the book and runs {@code retry}, if given. */
    private void loadCache(@Nullable Runnable retry) {
        service.load().whenComplete((cache, err) -> Minecraft.getInstance().execute(() -> {
            if (err != null) {
                LOG.error("Could not load the translation cache", err);
                error(Component.translatable("ftbqtranslate.error.cache", rootMessage(err)));
                return;
            }
            dirtyAll = true;
            if (retry != null) {
                retry.run();
            }
        }));
    }

    /** One translatable field. {@code official}: a human translation exists, never machine translated. */
    private record Field(QuestObjectBase object, List<String> lines, boolean list, boolean official,
                         @Nullable String context) {
    }

    private static List<Field> collect(Quest quest, QuestTextHook.Langs langs) {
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
    private static List<Field> collectChapter(Chapter chapter, QuestTextHook.Langs langs) {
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

    private static void addString(List<Field> out, Map<String, TranslationTable> tables, QuestTextHook.Langs langs,
                                  QuestObjectBase object, TranslationKey key, @Nullable String context) {
        String k = QuestTextHook.key(object, key);
        Optional<String> src = QuestTextHook.sourceString(tables, langs, k);
        if (src.isPresent() && !src.get().isBlank()) {
            out.add(new Field(object, List.of(src.get()), false, QuestTextHook.hasOfficial(tables, langs, k), context));
        }
    }

    private static void addList(List<Field> out, Map<String, TranslationTable> tables, QuestTextHook.Langs langs,
                                QuestObjectBase object, TranslationKey key, @Nullable String context) {
        String k = QuestTextHook.key(object, key);
        QuestTextHook.sourceList(tables, langs, k)
                .filter(l -> l.stream().anyMatch(s -> !s.isBlank()))
                .ifPresent(l -> out.add(new Field(object, l, true, QuestTextHook.hasOfficial(tables, langs, k), context)));
    }

    @Nullable
    private static String plain(String raw) {
        if (raw.isBlank()) {
            return null;
        }
        String p = Markup.plainTextOf(raw, TagSyntax.ANGLE).strip();
        return p.isEmpty() ? null : p;
    }

    /**
     * Builds the name glossary if needed (the glossary is not in the cache key, so nothing may be
     * translated before it is ready), then sends every machine-translated line. The returned future
     * completes, on any thread, when all lines are done, failed or cancelled.
     */
    private CompletableFuture<Void> submit(QuestTextHook.Langs langs, List<Field> fields, QuestTextTranslator qt,
                                           Object group, Priority priority, boolean force) {
        CompletableFuture<Void> all = new CompletableFuture<>();
        int myEpoch = epoch;
        preparing++;
        failedGroups.remove(group);
        service.prepareGlossary(langs).whenComplete((g, gErr) -> Minecraft.getInstance().execute(() -> {
            if (myEpoch != epoch) {
                all.complete(null); // logged out or the config changed meanwhile
                return;
            }
            preparing--;
            if (gErr != null) {
                LOG.warn("Translating without the name glossary", gErr);
            }
            if (group instanceof ChapterGroup cg && !runningChapters.contains(cg.chapterId())) {
                all.complete(null); // cancelled while the glossary was being built
                return;
            }
            List<CompletableFuture<?>> pending = send(fields, qt, group, priority, force, myEpoch);
            CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).whenComplete((v, err) -> {
                if (err != null) {
                    all.completeExceptionally(err);
                } else {
                    all.complete(null);
                }
            });
        }));
        return all;
    }

    private List<CompletableFuture<?>> send(List<Field> fields, QuestTextTranslator qt, Object group, Priority priority,
                                            boolean force, int myEpoch) {
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (Field f : fields) {
            if (f.official) {
                continue;
            }
            List<CompletableFuture<LineTranslator.Result>> futures = f.list
                    ? qt.submitLines(f.lines, f.context, priority, group, force)
                    : List.of(qt.lineTranslator().translate(f.lines.get(0), f.context, priority, group, force));
            long owner = QuestTextHook.owner(f.object);
            for (CompletableFuture<LineTranslator.Result> fut : futures) {
                if (fut.isDone()) {
                    continue;
                }
                total++;
                pending.add(fut);
                fut.whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
                    dirtyObjects.add(owner);
                    if (myEpoch != epoch) {
                        return; // counted before a reset
                    }
                    done++;
                    if (err != null) {
                        onFailure(group, err);
                    }
                }));
            }
        }
        return pending;
    }

    private void onFailure(Object group, Throwable err) {
        Throwable e = unwrap(err);
        if (e instanceof CancellationException) {
            return;
        }
        if (failedGroups.add(group)) {
            LOG.warn("Translation failed", e);
            // the server is likely down: drop what is still queued instead of failing one by one
            service.cancel(group);
        }
        if (service.managed() != null) {
            error(Component.translatable("ftbqtranslate.error.engine", rootMessage(e)));
        } else if (isConnectionError(e)) {
            error(Component.translatable("ftbqtranslate.error.connect", TranslateConfig.SERVER_URL.get()));
        } else {
            error(Component.translatable("ftbqtranslate.error.failed", rootMessage(e)));
        }
    }

    /** Download / start progress of the managed server, or null when there is nothing to show. */
    @Nullable
    private Component engineStatus() {
        ManagedServerBackend managed = service.managed();
        if (managed == null) {
            return null;
        }
        ManagedServerBackend.Status st = managed.status();
        int pct = st.total() > 0 ? (int) (st.done() * 100 / st.total()) : 0;
        return switch (st.phase()) {
            case DOWNLOADING -> Component.translatable("ftbqtranslate.overlay.downloading", st.detail(), pct,
                    DownloadConsentScreen.formatBytes(st.done()), DownloadConsentScreen.formatBytes(st.total()));
            case VERIFYING -> Component.translatable("ftbqtranslate.overlay.verifying", st.detail(), pct);
            case EXTRACTING -> Component.translatable("ftbqtranslate.overlay.extracting", st.detail());
            case STARTING -> Component.translatable("ftbqtranslate.overlay.starting");
            default -> null;
        };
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
                    notice(Component.translatable("ftbqtranslate.msg.overrides_loaded", overrides.size(), fileName));
                }
            }
            case FAILED -> error(Component.translatable("ftbqtranslate.error.overrides", fileName, overrides.lastError()));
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

    /** "日本語 (日本)" for {@code ja_jp}, as the language screen shows it; the code if unknown. */
    private static Component languageName(String locale) {
        LanguageInfo info = Minecraft.getInstance().getLanguageManager().getLanguage(locale);
        return info != null ? info.toComponent() : Component.literal(locale);
    }

    @Nullable
    private static QuestScreen questScreen(@Nullable Screen screen) {
        return screen instanceof ScreenWrapper w && w.getGui() instanceof QuestScreen qs ? qs : null;
    }

    private void notice(Component c) {
        notice = c;
        noticeUntil = Util.getMillis() + NOTICE_MS;
    }

    private void error(Component c) {
        error = c.copy().withStyle(ChatFormatting.RED);
        errorUntil = Util.getMillis() + ERROR_MS;
    }

    private static Throwable unwrap(Throwable t) {
        while ((t instanceof CompletionException || t instanceof java.util.concurrent.ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static boolean isConnectionError(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof ConnectException || c instanceof HttpConnectTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static String rootMessage(Throwable t) {
        Throwable e = unwrap(t);
        String m = e instanceof BackendException || e.getMessage() != null ? e.getMessage() : e.toString();
        if (m == null) {
            m = e.getClass().getSimpleName();
        }
        return m.length() > 120 ? m.substring(0, 120) + "..." : m;
    }
}

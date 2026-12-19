package dev.ftbqtranslate.neoforge.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.architectury.networking.NetworkManager;
import dev.ftb.mods.ftblibrary.ui.ScreenWrapper;
import dev.ftb.mods.ftblibrary.ui.TextBox;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import dev.ftb.mods.ftbquests.net.RequestTranslationTableMessage;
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
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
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
 * Client glue: the translate key in the quest book, the progress overlay, and refreshing the
 * quest book when translations arrive. Everything here runs on the client main thread.
 */
public final class TranslateController {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long NOTICE_MS = 4000;
    private static final long ERROR_MS = 10000;

    public static final KeyMapping TRANSLATE_KEY = new KeyMapping("key.ftbqtranslate.translate",
            KeyConflictContext.GUI, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.ftbqtranslate");

    private final TranslatorService service;
    private final Set<Long> dirtyQuests = new LinkedHashSet<>();
    private final Set<String> requestedTables = new HashSet<>();
    private boolean dirtyAll;
    private boolean tableRequestPending;

    private int total;
    private int done;
    private int failed;
    private Component notice;
    private long noticeUntil;
    private Component error;
    private long errorUntil;

    public TranslateController(TranslatorService service) {
        this.service = service;
    }

    /** Translations sent and not finished yet. */
    public boolean busy() {
        return total > done;
    }

    // ---- events ----

    public void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        QuestScreen qs = questScreen(event.getScreen());
        if (qs == null || !TRANSLATE_KEY.isActiveAndMatches(InputConstants.getKey(event.getKeyCode(), event.getScanCode()))) {
            return;
        }
        if (((BaseScreenAccessor) qs).ftbqtranslate$focusedWidget() instanceof TextBox box && box.isFocused()) {
            return;
        }
        event.setCanceled(true);
        onTranslateKey(qs);
    }

    public void onScreenOpening(ScreenEvent.Opening event) {
        if (questScreen(event.getNewScreen()) == null || !TranslateConfig.ENABLED.get()) {
            return;
        }
        requestTargetTable();
        if (TranslateConfig.AUTO_SHOW_CACHED.get() && !service.isLoaded()) {
            loadCache(null);
        }
    }

    public void onScreenRender(ScreenEvent.Render.Post event) {
        if (questScreen(event.getScreen()) == null) {
            return;
        }
        long now = Util.getMillis();
        List<Component> lines = new ArrayList<>(3);
        Component engine = engineStatus();
        if (engine != null) {
            lines.add(engine);
        }
        if (total > done) {
            lines.add(Component.translatable("ftbqtranslate.overlay.progress", done, total));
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
        g.pose().pushPose();
        // above FTB's quest book (max z 2000) and its tooltips (+100)
        g.pose().translate(0, 0, 2500);
        int y = screen.height - 14 - (lines.size() - 1) * 11;
        for (Component line : lines) {
            int w = font.width(line);
            int x = (screen.width - w) / 2;
            g.fill(x - 3, y - 2, x + w + 3, y + 9, 0xC0000000);
            g.drawString(font, line, x, y, 0xFFFFFF, false);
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
        if (!dirtyAll && dirtyQuests.isEmpty()) {
            return;
        }
        QuestTextHook.invalidate();
        if (ClientQuestFile.exists()) {
            ClientQuestFile file = ClientQuestFile.INSTANCE;
            if (dirtyAll) {
                file.clearCachedData();
            } else {
                for (long id : dirtyQuests) {
                    QuestObjectBase o = file.getBase(id);
                    if (o != null) {
                        o.clearCachedData();
                    }
                }
            }
            file.getQuestScreen().ifPresent(qs -> {
                qs.refreshViewQuestPanel();
                qs.refreshQuestPanel();
                if (dirtyAll) {
                    qs.refreshChapterPanel();
                }
            });
        }
        dirtyAll = false;
        dirtyQuests.clear();
        if (total > 0 && total == done) {
            total = 0;
            done = 0;
            failed = 0;
        }
    }

    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        requestedTables.clear();
        tableRequestPending = false;
        QuestTextHook.resetStates();
        total = 0;
        done = 0;
        failed = 0;
    }

    /** Config saved (file edited or config screen): new settings apply to every quest. */
    public void onConfigChanged() {
        QuestTextHook.resetStates();
        dirtyAll = true;
        requestedTables.clear();
        if (ClientQuestFile.exists() && questScreen(Minecraft.getInstance().screen) != null) {
            requestTargetTable();
        }
    }

    // ---- the translate key ----

    private void onTranslateKey(QuestScreen qs) {
        Quest quest = qs.getViewedQuest();
        if (quest == null) {
            notice(Component.translatable("ftbqtranslate.msg.open_quest", TRANSLATE_KEY.getTranslatedKeyMessage()));
            return;
        }
        if (!TranslateConfig.ENABLED.get()) {
            notice(Component.translatable("ftbqtranslate.msg.disabled"));
            return;
        }
        if (quest.getQuestFile().canEdit()) {
            notice(Component.translatable("ftbqtranslate.msg.edit_mode"));
            return;
        }
        QuestTextHook.Langs langs = QuestTextHook.activeLangs(quest);
        if (langs == null) {
            notice(Component.translatable("ftbqtranslate.msg.same_language", QuestTextHook.targetLocale()));
            return;
        }
        if (!service.isLoaded()) {
            notice(Component.translatable("ftbqtranslate.msg.loading"));
            loadCache(quest.id);
            return;
        }
        QuestTextTranslator qt = service.translator(langs.sourceLang(), langs.targetLang());
        if (qt == null) {
            return;
        }
        List<Field> fields = collect(quest, langs);
        if (fields.isEmpty()) {
            notice(Component.translatable("ftbqtranslate.msg.nothing"));
            return;
        }
        LineTranslator lines = qt.lineTranslator();
        boolean missing = fields.stream()
                .filter(f -> !f.official)
                .anyMatch(f -> f.lines.stream().anyMatch(l -> lines.cached(l).isEmpty()));

        DisplayState.KeyAction action = QuestTextHook.state(quest.id)
                .onKey(TranslateConfig.AUTO_SHOW_CACHED.get(), missing);
        if (action.translateMissing() && !engineReady(qs)) {
            return;
        }
        QuestTextHook.setState(quest.id, action.next());
        dirtyQuests.add(quest.id);
        if (action.translateMissing()) {
            submit(quest, fields, qt);
        }
    }

    /**
     * MANAGED mode: the engine can run here, and the player agreed to any download it needs. When
     * a download is needed and not agreed yet, asks, and presses the key again after "agree".
     */
    private boolean engineReady(QuestScreen qs) {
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
            QuestScreen again = questScreen(mc.screen);
            if (again != null) {
                onTranslateKey(again);
            }
        }));
        return false;
    }

    /** Re-runs the key once the cache is loaded, if the same quest is still open. */
    private void loadCache(@Nullable Long questId) {
        service.load().whenComplete((cache, err) -> Minecraft.getInstance().execute(() -> {
            if (err != null) {
                LOG.error("Could not load the translation cache", err);
                error(Component.translatable("ftbqtranslate.error.cache", rootMessage(err)));
                return;
            }
            dirtyAll = true;
            if (questId != null) {
                QuestScreen qs = questScreen(Minecraft.getInstance().screen);
                if (qs != null && qs.getViewedQuest() != null && qs.getViewedQuest().id == questId) {
                    onTranslateKey(qs);
                }
            }
        }));
    }

    /** One translatable field of the open quest. */
    private record Field(QuestObjectBase object, TranslationKey key, List<String> lines, boolean list,
                         boolean official, @Nullable String context) {
    }

    private static List<Field> collect(Quest quest, QuestTextHook.Langs langs) {
        Map<String, TranslationTable> tables = QuestTextHook.tables(quest.getQuestFile().getTranslationManager());
        String questTitle = plain(QuestTextHook.sourceString(tables, langs, QuestTextHook.key(quest, TranslationKey.TITLE)).orElse(""));
        String chapterTitle = plain(QuestTextHook.sourceString(tables, langs,
                QuestTextHook.key(quest.getChapter(), TranslationKey.TITLE)).orElse(""));

        List<Field> out = new ArrayList<>();
        addString(out, tables, langs, quest, TranslationKey.TITLE, chapterTitle);
        addString(out, tables, langs, quest, TranslationKey.QUEST_SUBTITLE, questTitle);
        String descKey = QuestTextHook.key(quest, TranslationKey.QUEST_DESC);
        QuestTextHook.sourceList(tables, langs, descKey)
                .filter(l -> l.stream().anyMatch(s -> !s.isBlank()))
                .ifPresent(l -> out.add(new Field(quest, TranslationKey.QUEST_DESC, l, true,
                        QuestTextHook.hasOfficial(tables, langs, descKey), questTitle)));
        for (Task task : quest.getTasks()) {
            addString(out, tables, langs, task, TranslationKey.TITLE, questTitle);
        }
        for (Reward reward : quest.getRewards()) {
            addString(out, tables, langs, reward, TranslationKey.TITLE, questTitle);
        }
        return out;
    }

    private static void addString(List<Field> out, Map<String, TranslationTable> tables, QuestTextHook.Langs langs,
                                  QuestObjectBase object, TranslationKey key, @Nullable String context) {
        String k = QuestTextHook.key(object, key);
        Optional<String> src = QuestTextHook.sourceString(tables, langs, k);
        if (src.isPresent() && !src.get().isBlank()) {
            out.add(new Field(object, key, List.of(src.get()), false, QuestTextHook.hasOfficial(tables, langs, k), context));
        }
    }

    @Nullable
    private static String plain(String raw) {
        if (raw.isBlank()) {
            return null;
        }
        String p = Markup.plainTextOf(raw, TagSyntax.ANGLE).strip();
        return p.isEmpty() ? null : p;
    }

    private void submit(Quest quest, List<Field> fields, QuestTextTranslator qt) {
        long group = quest.id;
        List<CompletableFuture<LineTranslator.Result>> futures = new ArrayList<>();
        for (Field f : fields) {
            if (f.official) {
                continue;
            }
            if (f.list) {
                futures.addAll(qt.submitLines(f.lines, f.context, Priority.INTERACTIVE, group, false));
            } else {
                futures.add(qt.lineTranslator().translate(f.lines.get(0), f.context, Priority.INTERACTIVE, group, false));
            }
        }
        for (CompletableFuture<LineTranslator.Result> fut : futures) {
            if (fut.isDone()) {
                continue;
            }
            total++;
            fut.whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
                done++;
                dirtyQuests.add(quest.id);
                if (err != null) {
                    onFailure(group, err);
                }
            }));
        }
    }

    private void onFailure(long group, Throwable err) {
        Throwable e = unwrap(err);
        if (e instanceof CancellationException) {
            return;
        }
        failed++;
        if (failed == 1) {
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

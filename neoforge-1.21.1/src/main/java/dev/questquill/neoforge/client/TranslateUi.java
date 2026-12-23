package dev.questquill.neoforge.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.questquill.core.LineTranslator;
import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.engine.BackendException;
import dev.questquill.core.runtime.Consent;
import dev.questquill.core.runtime.ManagedServerBackend;
import dev.questquill.core.runtime.Platform;
import dev.questquill.core.schedule.TranslationScheduler.Priority;
import dev.questquill.core.service.Langs;
import dev.questquill.core.service.TranslatorService;
import dev.questquill.neoforge.TranslateConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * What the quest book and the guide books share: the translate keys, the progress overlay with
 * notices and errors, starting the engine (download consent), loading the cache, and sending
 * lines with progress counting. Everything here runs on the client main thread.
 */
public final class TranslateUi {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long NOTICE_MS = 4000;
    /** Long enough to read what to do about it. */
    private static final long ERROR_MS = 30000;
    private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(10000);
    private static final int ANY_MODIFIER = GLFW.GLFW_MOD_SHIFT | GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_ALT | GLFW.GLFW_MOD_SUPER;

    public static final KeyMapping TRANSLATE_KEY = new KeyMapping("key.questquill.translate",
            KeyConflictContext.GUI, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.questquill");
    public static final KeyMapping BATCH_KEY = new KeyMapping("key.questquill.translate_chapter",
            KeyConflictContext.GUI, KeyModifier.SHIFT, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.questquill");
    public static final KeyMapping RETRANSLATE_KEY = new KeyMapping("key.questquill.retranslate",
            KeyConflictContext.GUI, KeyModifier.CONTROL, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.questquill");

    /** Which key of the three a key event is, if any. */
    public enum Key {
        TRANSLATE,
        BATCH,
        RETRANSLATE
    }

    /**
     * Lines to translate. {@code list}: lines of one text, each translated with its neighbours as
     * context; otherwise each line on its own with {@code context}. {@code owner} is handed to the
     * caller's callback when one of its lines is done.
     */
    public record Job(List<String> lines, boolean list, @Nullable String context, Object owner) {
    }

    private final TranslatorService service;
    private final List<BookScreen> screens = new ArrayList<>();
    private final List<Runnable> cacheListeners = new ArrayList<>();
    /**
     * Batch groups running now (a chapter, a guide) and the run each one is: a group stopped and
     * started again is a new run, which the old run's callbacks must not end. The overlay says how
     * to stop them.
     */
    private final Map<Object, Integer> runningBatches = new HashMap<>();
    private int nextBatchRun;
    /** The parts (chapters) of a batch that goes through several; null: none does. */
    @Nullable
    private Steps steps;
    /** Kept between two parts, when nothing is counted for a moment. */
    @Nullable
    private Component lastProgress;
    /** The engine is being downloaded: say when it is ready. */
    private boolean downloading;

    private record Steps(Object group, int step, int of) {
    }

    private record BookScreen(Predicate<Screen> matches, Predicate<Screen> keyStops) {
    }

    /** Submissions waiting for the glossary. */
    private int preparing;
    private int total;
    private int done;
    /** Groups (a quest, a page, a chapter, ...) that had a failure: the first one cancels the rest of the group. */
    private final Set<Object> failedGroups = new HashSet<>();
    /**
     * Bumped when logging out or changing the config: callbacks of work started before then no
     * longer touch the counters, which were reset.
     */
    private int epoch;
    private Component notice;
    private long noticeUntil;
    private Component error;
    /** Set when the error is first drawn (0 until then), so one that came while no book was open is still seen. */
    private long errorUntil;
    /** The error is about translating: gone when the player tries again. */
    private boolean translatingFailed;

    public TranslateUi(TranslatorService service) {
        this.service = service;
    }

    public TranslatorService service() {
        return service;
    }

    /**
     * The overlay is drawn on screens that match.
     *
     * @param keyStops {@link #BATCH_KEY} pressed on this (matching) screen now would stop a batch
     */
    public void addScreen(Predicate<Screen> isBookScreen, Predicate<Screen> keyStops) {
        screens.add(new BookScreen(isBookScreen, keyStops));
    }

    /** Runs after the cache finished loading (to show cached translations). */
    public void onCacheLoaded(Runnable listener) {
        cacheListeners.add(listener);
    }

    /** Translations requested and not finished yet. */
    public boolean busy() {
        return preparing > 0 || total > done;
    }

    // ---- keys ----

    @Nullable
    public static Key key(ScreenEvent.KeyPressed.Pre event) {
        int key = event.getKeyCode();
        int scan = event.getScanCode();
        int mods = event.getModifiers();
        if (matches(BATCH_KEY, key, scan, mods)) {
            return Key.BATCH;
        }
        if (matches(RETRANSLATE_KEY, key, scan, mods)) {
            return Key.RETRANSLATE;
        }
        if (matches(TRANSLATE_KEY, key, scan, mods)) {
            return Key.TRANSLATE;
        }
        return null;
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

    // ---- overlay ----

    public void onScreenRender(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        BookScreen book = screens.stream().filter(b -> b.matches().test(screen)).findFirst().orElse(null);
        if (book == null) {
            return;
        }
        long now = Util.getMillis();
        List<Component> lines = progressLines(book.keyStops().test(screen));
        if (notice != null && now < noticeUntil) {
            lines.add(notice);
        }
        if (error != null) {
            if (errorUntil == 0) {
                errorUntil = now + ERROR_MS;
            }
            if (now < errorUntil) {
                lines.add(error);
            }
        }
        if (lines.isEmpty()) {
            return;
        }
        GuiGraphics g = event.getGuiGraphics();
        Font font = Minecraft.getInstance().font;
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
     * On the game screen, top left, while no book is open: the progress of what takes long (a
     * chapter, a guide, a download).
     */
    public void onHudRender(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if ((runningBatches.isEmpty() && !installing()) || !TranslateConfig.SHOW_PROGRESS.get() || bookOpen()
                || mc.getDebugOverlay().showDebugScreen()) {
            return;
        }
        int y = 5;
        for (Component line : progressLines(false)) {
            g.fill(2, y - 2, 5 + mc.font.width(line) + 3, y + 9, 0x90000000);
            g.drawString(mc.font, line, 5, y, 0xFFFFFF, false);
            y += 11;
        }
    }

    /** @param keyStops the batch key would stop what is running: say so */
    private List<Component> progressLines(boolean keyStops) {
        List<Component> lines = new ArrayList<>(4);
        Component engine = engineStatus();
        if (engine != null) {
            lines.add(engine);
        }
        if (preparing > 0 && service.glossaryBuilding()) {
            lines.add(Component.translatable("questquill.overlay.glossary"));
        }
        if (total > done) {
            lastProgress = steps == null ? Component.translatable("questquill.overlay.progress", done, total)
                    : Component.translatable("questquill.overlay.progress_steps", steps.step(), steps.of(), done, total);
        }
        if (lastProgress != null && (total > done || steps != null)) {
            lines.add(keyStops
                    ? Component.translatable("questquill.overlay.with_stop", lastProgress, BATCH_KEY.getTranslatedKeyMessage())
                    : lastProgress);
        }
        return lines;
    }

    private boolean bookOpen() {
        Screen screen = Minecraft.getInstance().screen;
        return screen != null && screens.stream().anyMatch(b -> b.matches().test(screen));
    }

    /** The engine's files are being downloaded, checked or unpacked. */
    private boolean installing() {
        ManagedServerBackend managed = service.managed();
        return managed != null && switch (managed.status().phase()) {
            case DOWNLOADING, VERIFYING, EXTRACTING -> true;
            default -> false;
        };
    }

    /** A chapter, a guide or a download finished: in the book's overlay, or while no book is open as a toast. */
    public void finished(Component c) {
        notice(c);
        toast(c);
    }

    /** In the corner of the screen, if no book is open (its overlay says the same) and the player wants it. */
    private void toast(Component c) {
        if (!bookOpen() && TranslateConfig.SHOW_PROGRESS.get()) {
            Minecraft mc = Minecraft.getInstance();
            mc.getToasts().addToast(SystemToast.multiline(mc, TOAST, Component.literal("Quest Quill"), c));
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
            case DOWNLOADING -> Component.translatable("questquill.overlay.downloading", st.detail(), pct,
                    DownloadConsentScreen.formatBytes(st.done()), DownloadConsentScreen.formatBytes(st.total()));
            case VERIFYING -> Component.translatable("questquill.overlay.verifying", st.detail(), pct);
            case EXTRACTING -> Component.translatable("questquill.overlay.extracting", st.detail());
            case STARTING -> Component.translatable("questquill.overlay.starting");
            default -> null;
        };
    }

    public void notice(Component c) {
        notice = c;
        noticeUntil = Util.getMillis() + NOTICE_MS;
    }

    public void error(Component c) {
        error = c.copy().withStyle(ChatFormatting.RED);
        errorUntil = 0;
        translatingFailed = false;
    }

    private void clearTranslatingError() {
        if (translatingFailed) {
            error = null;
            translatingFailed = false;
        }
    }

    // ---- progress ----

    /** Called every client tick: forget the counters once everything is done. */
    public void onTick() {
        ManagedServerBackend managed = service.managed();
        ManagedServerBackend.Phase phase = managed == null ? ManagedServerBackend.Phase.STOPPED : managed.status().phase();
        if (phase == ManagedServerBackend.Phase.DOWNLOADING) {
            downloading = true;
        } else if (downloading && phase == ManagedServerBackend.Phase.READY) {
            downloading = false;
            if (runningBatches.isEmpty()) { // else its own end is told
                toast(Component.translatable("questquill.msg.engine_ready"));
            }
        } else if (phase == ManagedServerBackend.Phase.STOPPED || phase == ManagedServerBackend.Phase.FAILED) {
            downloading = false;
        }
        forgetFinished();
    }

    private void forgetFinished() {
        if (total > 0 && total == done) {
            total = 0;
            done = 0;
            failedGroups.clear();
        }
    }

    /**
     * Cancels running batches and forgets all progress. Work already sent may still finish (and
     * fill the cache); its callbacks are ignored ({@link #epoch}).
     */
    public void resetProgress() {
        for (Object group : runningBatches.keySet()) {
            service.cancel(group);
        }
        runningBatches.clear();
        steps = null;
        epoch++;
        preparing = 0;
        total = 0;
        done = 0;
        failedGroups.clear();
        clearTranslatingError();
    }

    public boolean batchRunning(Object group) {
        return runningBatches.containsKey(group);
    }

    /** This run of the batch is still going: neither stopped nor reset. */
    public boolean batchRunning(Object group, int run) {
        return Integer.valueOf(run).equals(runningBatches.get(group));
    }

    /** The batch goes on with part {@code step} of {@code of} (counted from 1), for the overlay. */
    public void batchStep(Object group, int step, int of) {
        forgetFinished(); // counted per part
        if (steps == null) {
            lastProgress = null; // of something else
        }
        steps = new Steps(group, step, of);
    }

    private void endSteps(Object group) {
        if (steps != null && steps.group().equals(group)) {
            steps = null;
        }
    }

    /** Marks a batch as running (the overlay shows how to stop it); returns this run, for {@link #finishBatch}. */
    public int startBatch(Object group) {
        int run = ++nextBatchRun;
        runningBatches.put(group, run);
        return run;
    }

    /** Stops a batch: drops its queued requests. False if it was not running. */
    public boolean stopBatch(Object group) {
        if (runningBatches.remove(group) == null) {
            return false;
        }
        endSteps(group);
        service.cancel(group);
        return true;
    }

    /**
     * Run {@code run} of the batch finished; false if it had been stopped or reset before, or a
     * newer run of the same group is going (which stays).
     */
    public boolean finishBatch(Object group, int run) {
        if (!runningBatches.remove(group, run)) {
            return false;
        }
        endSteps(group);
        return true;
    }

    // ---- readiness ----

    /**
     * True when the cache is loaded. Otherwise starts loading it, says so, and runs {@code retry}
     * once it is loaded.
     */
    public boolean cacheReady(Runnable retry) {
        if (service.isLoaded()) {
            return true;
        }
        notice(Component.translatable("questquill.msg.loading"));
        loadCache(retry);
        return false;
    }

    /** Loads the cache off-thread; then tells the listeners and runs {@code retry}, if given. */
    public void loadCache(@Nullable Runnable retry) {
        service.load().whenComplete((cache, err) -> Minecraft.getInstance().execute(() -> {
            if (err != null) {
                LOG.error("Could not load the translation cache", err);
                error(Component.translatable("questquill.error.cache", rootMessage(err)));
                return;
            }
            cacheListeners.forEach(Runnable::run);
            if (retry != null) {
                retry.run();
            }
        }));
    }

    /**
     * MANAGED mode: the engine can run here, and the player agreed to any download it needs. When
     * a download is needed and not agreed yet, asks, and runs {@code retry} after "agree".
     */
    public boolean engineReady(Runnable retry) {
        ManagedServerBackend managed = service.managed();
        if (managed == null) {
            return true;
        }
        if (!managed.isSupported()) {
            error(Component.translatable("questquill.error.unsupported", Platform.current().toString()));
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
                error(Component.translatable("questquill.error.failed", rootMessage(e)));
                return;
            }
            retry.run();
        }));
        return false;
    }

    public static boolean anyMissing(List<Job> jobs, LineTranslator lines) {
        return jobs.stream().anyMatch(j -> j.lines().stream().anyMatch(lines::missing));
    }

    /** How many lines the model could not translate: they are shown in the original. */
    public static int untranslated(List<Job> jobs, LineTranslator lines) {
        return (int) jobs.stream().flatMap(j -> j.lines().stream()).filter(lines::failed).count();
    }

    /** {@code done}, plus how many lines stayed in the original, if any. */
    public static Component withUntranslated(Component done, int untranslated) {
        return untranslated == 0 ? done : Component.translatable("questquill.msg.with_untranslated", done, untranslated);
    }

    // ---- sending ----

    /**
     * {@link #submit} for the open quest or page (G; {@code force}: Ctrl+G). Afterwards says when
     * something stayed in the original, or when translating again gave nothing new.
     */
    public void submitOpen(Langs langs, List<Job> jobs, QuestTextTranslator qt, Object group, boolean force,
                           Consumer<Object> onLineDone) {
        LineTranslator lines = qt.lineTranslator();
        List<Optional<String>> before = force ? cached(jobs, lines) : List.of();
        int myEpoch = epoch;
        submit(langs, jobs, qt, group, Priority.INTERACTIVE, force, onLineDone)
                .whenComplete((v, err) -> Minecraft.getInstance().execute(() -> {
                    if (err != null || myEpoch != epoch) {
                        return;
                    }
                    int untranslated = untranslated(jobs, lines);
                    if (untranslated > 0) {
                        notice(Component.translatable("questquill.msg.untranslated", untranslated,
                                RETRANSLATE_KEY.getTranslatedKeyMessage()));
                    } else if (force && before.equals(cached(jobs, lines))) {
                        notice(Component.translatable("questquill.msg.retranslated_same"));
                    }
                }));
    }

    private static List<Optional<String>> cached(List<Job> jobs, LineTranslator lines) {
        return jobs.stream().flatMap(j -> j.lines().stream()).map(lines::cached).toList();
    }

    /**
     * Builds the name glossary if needed (the glossary is not in the cache key, so nothing may be
     * translated before it is ready), then sends every line. {@code onLineDone} gets a job's owner
     * on the main thread each time one of its lines finishes (also when it failed). The returned
     * future completes, on any thread, when all lines are done, failed or cancelled. A batch group
     * ({@link #startBatch}) stopped while the glossary was built sends nothing.
     */
    public CompletableFuture<Void> submit(Langs langs, List<Job> jobs, QuestTextTranslator qt, Object group,
                                          Priority priority, boolean force, Consumer<Object> onLineDone) {
        CompletableFuture<Void> all = new CompletableFuture<>();
        int myEpoch = epoch;
        Integer batchRun = runningBatches.get(group);
        preparing++;
        failedGroups.remove(group);
        clearTranslatingError();
        service.prepareGlossary(langs).whenComplete((g, gErr) -> Minecraft.getInstance().execute(() -> {
            if (myEpoch != epoch) {
                all.complete(null); // logged out or the config changed meanwhile
                return;
            }
            preparing--;
            if (gErr != null) {
                LOG.warn("Translating without the name glossary", gErr);
            }
            if (batchRun != null && !batchRun.equals(runningBatches.get(group))) {
                all.complete(null); // stopped while the glossary was being built
                return;
            }
            List<CompletableFuture<?>> pending = send(jobs, qt, group, priority, force, myEpoch, onLineDone);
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

    private List<CompletableFuture<?>> send(List<Job> jobs, QuestTextTranslator qt, Object group, Priority priority,
                                            boolean force, int myEpoch, Consumer<Object> onLineDone) {
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (Job job : jobs) {
            List<CompletableFuture<LineTranslator.Result>> futures = job.list()
                    ? qt.submitLines(job.lines(), job.context(), priority, group, force)
                    : job.lines().stream()
                    .map(l -> qt.lineTranslator().translate(l, job.context(), priority, group, force))
                    .toList();
            for (CompletableFuture<LineTranslator.Result> fut : futures) {
                if (fut.isDone() && !fut.isCompletedExceptionally()) { // one that failed at once is told below
                    continue;
                }
                total++;
                pending.add(fut);
                fut.whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
                    onLineDone.accept(job.owner());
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
        if (!failedGroups.add(group)) {
            return; // the first one says why
        }
        LOG.warn("Translation failed", e);
        // the server is likely down: drop what is still queued instead of failing one by one
        service.cancel(group);
        Component why = BackendException.known(e)
                .map(b -> Component.translatable(b.problem().translationKey(), b.args()))
                .orElseGet(() -> Component.translatable("questquill.error.failed", rootMessage(e)));
        error(why);
        toast(why);
        translatingFailed = true;
        notice = null; // "Retranslating..." no longer holds
    }

    // ---- helpers ----

    /** "日本語 (日本)" for {@code ja_jp}, as the language screen shows it; the code if unknown. */
    public static Component languageName(String locale) {
        LanguageInfo info = Minecraft.getInstance().getLanguageManager().getLanguage(locale);
        return info != null ? info.toComponent() : Component.literal(locale);
    }

    private static Throwable unwrap(Throwable t) {
        while ((t instanceof CompletionException || t instanceof java.util.concurrent.ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    public static String rootMessage(Throwable t) {
        Throwable e = unwrap(t);
        String m = e instanceof BackendException || e.getMessage() != null ? e.getMessage() : e.toString();
        if (m == null) {
            m = e.getClass().getSimpleName();
        }
        return m.length() > 120 ? m.substring(0, 120) + "..." : m;
    }
}

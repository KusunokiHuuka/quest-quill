package dev.questquill.neoforge.client.guide;

import com.mojang.logging.LogUtils;
import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.display.DisplayState;
import dev.questquill.core.schedule.TranslationScheduler.Priority;
import dev.questquill.core.service.Langs;
import dev.questquill.core.service.TranslatorService;
import dev.questquill.neoforge.TranslateConfig;
import dev.questquill.neoforge.client.TargetLanguage;
import dev.questquill.neoforge.client.TranslateUi;
import dev.questquill.neoforge.mixin.guideme.MutableGuideAccessor;
import guideme.compiler.ParsedGuidePage;
import guideme.internal.MutableGuide;
import guideme.internal.screen.GuideScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * GuideME glue: the translate keys in a guide and refreshing it when translations arrive.
 *
 * <ul>
 *   <li>{@code G}: translate the open page (and its title in the navigation), or switch it between
 *       translated and original.</li>
 *   <li>{@code Shift+G}: translate the whole guide in the background; again to stop.</li>
 *   <li>{@code Ctrl+G}: translate the open page again, replacing its cached translation.</li>
 * </ul>
 */
public final class GuideController {
    private static final Logger LOG = LogUtils.getLogger();

    /** Queue group of a whole-guide batch (a page's own requests use its page key). */
    private record GuideGroup(ResourceLocation guideId) {
    }

    /** Owner of a translated body line: the page to refresh. */
    private record PageRef(ResourceLocation guideId, ResourceLocation pageId) {
    }

    /** Owner of a translated navigation title: the guide's sidebar to rebuild. */
    private record TitleRef(ResourceLocation guideId) {
    }

    private final TranslateUi ui;
    private final TranslatorService service;
    private final Set<PageRef> dirtyPages = new HashSet<>();
    private final Set<ResourceLocation> dirtyNavigation = new HashSet<>();
    private boolean dirtyAll;

    GuideController(TranslateUi ui) {
        this.ui = ui;
        this.service = ui.service();
        ui.addScreen(s -> guideScreen(s) != null, s -> ui.batchRunning(new GuideGroup(((MutableGuide) guideScreen(s).getGuide()).getId())));
        ui.onCacheLoaded(() -> dirtyAll = true);
    }

    // ---- events ----

    void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        GuideScreen gs = guideScreen(event.getScreen());
        if (gs == null || !(gs.getGuide() instanceof MutableGuide)) {
            return;
        }
        TranslateUi.Key key = TranslateUi.key(event);
        if (key == null) {
            return;
        }
        event.setCanceled(true);
        switch (key) {
            case BATCH -> onGuideKey(gs);
            case RETRANSLATE -> onPageKey(gs, true);
            case TRANSLATE -> onPageKey(gs, false);
        }
    }

    void onScreenOpening(ScreenEvent.Opening event) {
        if (guideScreen(event.getNewScreen()) == null || !TranslateConfig.ENABLED.get()) {
            return;
        }
        if (TranslateConfig.AUTO_SHOW_CACHED.get() && !service.isLoaded()) {
            ui.loadCache(null);
        }
    }

    void onClientTick(ClientTickEvent.Post event) {
        if (!dirtyAll && dirtyPages.isEmpty() && dirtyNavigation.isEmpty()) {
            return;
        }
        GuideHook.invalidate();
        // each sidebar once
        Iterable<MutableGuide> guides = dirtyAll ? guideme.internal.GuideRegistry.getAll()
                : dirtyNavigation.stream().map(guideme.internal.GuideRegistry::getById)
                .filter(java.util.Objects::nonNull).toList();
        for (MutableGuide guide : guides) {
            refreshNavigation(guide);
        }
        // the open page only when its own text changed, or it lists titles that did; reloading
        // drops GuideME's textures and scene meshes, so not on every line of a whole-guide batch
        GuideScreen gs = guideScreen(Minecraft.getInstance().screen);
        if (gs != null && gs.getGuide() instanceof MutableGuide guide) {
            ResourceLocation pageId = gs.getCurrentPageId();
            if (dirtyAll || dirtyPages.contains(new PageRef(guide.getId(), pageId))
                    || (dirtyNavigation.contains(guide.getId()) && listsTitles(guide, pageId))) {
                gs.reloadPage();
            }
        }
        dirtyAll = false;
        dirtyPages.clear();
        dirtyNavigation.clear();
    }

    /** Resource packs or the game language changed: pages were loaded again. */
    void onResourcesReloaded() {
        GuideHook.invalidate();
    }

    /** Config saved: new settings apply to every page. Progress was reset. */
    void onConfigChanged() {
        GuideHook.resetStates();
        dirtyAll = true;
    }

    // ---- G and Ctrl+G: the open page ----

    private void onPageKey(GuideScreen gs, boolean force) {
        MutableGuide guide = (MutableGuide) gs.getGuide();
        ResourceLocation guideId = guide.getId();
        ResourceLocation pageId = gs.getCurrentPageId();
        Runnable retry = () -> {
            GuideScreen again = guideScreen(Minecraft.getInstance().screen);
            if (again != null && again.getGuide() == guide && pageId.equals(again.getCurrentPageId())) {
                onPageKey(again, force);
            }
        };
        ParsedGuidePage page = GuideHook.original(() -> guide.getParsedPage(pageId));
        if (page == null) {
            ui.notice(Component.translatable("questquill.msg.nothing_page"));
            return;
        }
        Langs langs = checkReady(page.getLanguage(), retry);
        if (langs == null) {
            return;
        }
        QuestTextTranslator qt = service.translator(langs);
        if (qt == null) {
            return;
        }
        List<TranslateUi.Job> jobs = jobs(guideId, page);
        if (jobs.isEmpty()) {
            ui.notice(Component.translatable("questquill.msg.nothing_page"));
            return;
        }
        String key = GuideHook.pageKey(guideId, pageId);
        PageRef ref = new PageRef(guideId, pageId);
        if (force) {
            if (!ui.engineReady(retry)) {
                return;
            }
            GuideHook.setState(key, DisplayState.TRANSLATED);
            GuideHook.setState(guideId.toString(), DisplayState.TRANSLATED);
            dirtyPages.add(ref);
            dirtyNavigation.add(guideId);
            ui.notice(Component.translatable("questquill.msg.retranslating"));
            ui.submitOpen(langs, jobs, qt, key, true, this::onLineDone);
            return;
        }
        boolean missing = TranslateUi.anyMissing(jobs, qt.lineTranslator());
        DisplayState.KeyAction action = GuideHook.state(key).onKey(TranslateConfig.AUTO_SHOW_CACHED.get(), missing);
        if (action.translateMissing() && !ui.engineReady(retry)) {
            return;
        }
        GuideHook.setState(key, action.next());
        if (action.next() == DisplayState.TRANSLATED) {
            // the navigation reads translated from now on, also with autoShowCached off
            GuideHook.setState(guideId.toString(), DisplayState.TRANSLATED);
        }
        // the page's sidebar title follows the page, translated or original
        dirtyNavigation.add(guideId);
        dirtyPages.add(ref);
        if (action.translateMissing()) {
            ui.submitOpen(langs, jobs, qt, key, false, this::onLineDone);
        }
    }

    // ---- Shift+G: the whole guide ----

    private void onGuideKey(GuideScreen gs) {
        MutableGuide guide = (MutableGuide) gs.getGuide();
        ResourceLocation guideId = guide.getId();
        GuideGroup group = new GuideGroup(guideId);
        String name = guideName(guide);
        if (ui.stopBatch(group)) {
            ui.notice(Component.translatable("questquill.msg.guide_cancelled", name));
            return;
        }
        Runnable retry = () -> {
            GuideScreen again = guideScreen(Minecraft.getInstance().screen);
            if (again != null && again.getGuide() == guide) {
                onGuideKey(again);
            }
        };
        // pages in the target language already are left out; the rest are grouped by their
        // language (a pack may translate some pages to the game's language, not all)
        List<ParsedGuidePage> pages = new ArrayList<>();
        Map<Langs, List<ParsedGuidePage>> byLangs = new LinkedHashMap<>();
        // pages in the sidebar first, then the rest, each by id
        List<ParsedGuidePage> all = new ArrayList<>(GuideHook.original(guide::getPages));
        all.sort(Comparator.comparing((ParsedGuidePage p) -> p.getFrontmatter().navigationEntry() == null)
                .thenComparing(p -> p.getId().toString()));
        for (ParsedGuidePage p : all) {
            Langs l = TargetLanguage.langs(p.getLanguage());
            if (l != null) {
                pages.add(p);
                byLangs.computeIfAbsent(l, k -> new ArrayList<>()).add(p);
            }
        }
        if (byLangs.isEmpty()) {
            checkReady(guide.getDefaultLanguage(), retry); // says why
            return;
        }
        List<Part> parts = new ArrayList<>();
        for (Map.Entry<Langs, List<ParsedGuidePage>> e : byLangs.entrySet()) {
            Langs langs = e.getKey();
            if (checkReady(langs.sourceLocale(), retry) == null) {
                return;
            }
            QuestTextTranslator qt = service.translator(langs);
            if (qt == null) {
                return;
            }
            List<TranslateUi.Job> jobs = new ArrayList<>();
            for (ParsedGuidePage p : e.getValue()) {
                jobs.addAll(jobs(guideId, p));
            }
            if (!jobs.isEmpty()) {
                parts.add(new Part(langs, qt, jobs));
            }
        }
        if (parts.isEmpty()) {
            ui.notice(Component.translatable("questquill.msg.nothing_guide"));
            return;
        }
        boolean missing = parts.stream().anyMatch(p -> TranslateUi.anyMissing(p.jobs(), p.qt().lineTranslator()));
        if (missing && !ui.engineReady(retry)) {
            return;
        }
        // the guide reads translated from now on, also with autoShowCached off
        GuideHook.setState(guideId.toString(), DisplayState.TRANSLATED);
        for (ParsedGuidePage p : pages) {
            GuideHook.setState(GuideHook.pageKey(guideId, p.getId()), DisplayState.TRANSLATED);
        }
        dirtyNavigation.add(guideId);
        dirtyPages.add(new PageRef(guideId, gs.getCurrentPageId()));
        if (!missing) {
            ui.notice(TranslateUi.withUntranslated(Component.translatable("questquill.msg.guide_done", name), untranslated(parts)));
            return;
        }
        int run = ui.startBatch(group);
        ui.notice(Component.translatable("questquill.msg.guide_started", name, pages.size(),
                TranslateUi.BATCH_KEY.getTranslatedKeyMessage()));
        CompletableFuture.allOf(parts.stream()
                        .map(p -> ui.submit(p.langs(), p.jobs(), p.qt(), group, Priority.BATCH, false, this::onLineDone))
                        .toArray(CompletableFuture[]::new))
                .whenComplete((v, err) -> Minecraft.getInstance().execute(() -> {
                    if (ui.finishBatch(group, run) && err == null) {
                        ui.finished(TranslateUi.withUntranslated(
                                Component.translatable("questquill.msg.guide_finished", name), untranslated(parts)));
                    }
                }));
    }

    /** The pages of one source language in a whole-guide run. */
    private record Part(Langs langs, QuestTextTranslator qt, List<TranslateUi.Job> jobs) {
    }

    private static int untranslated(List<Part> parts) {
        return parts.stream().mapToInt(p -> TranslateUi.untranslated(p.jobs(), p.qt().lineTranslator())).sum();
    }

    // ---- shared ----

    /**
     * The languages to translate text in {@code sourceLocale} with, or null (with a message) when
     * the mod should not translate now. While the cache loads, runs {@code retry} once it is loaded.
     */
    @Nullable
    private Langs checkReady(String sourceLocale, Runnable retry) {
        if (!TranslateConfig.ENABLED.get()) {
            ui.notice(Component.translatable("questquill.msg.disabled"));
            return null;
        }
        Langs langs = TargetLanguage.langs(sourceLocale);
        if (langs == null) {
            String unsupported = TargetLanguage.unsupportedLocale(sourceLocale);
            if (unsupported != null) {
                ui.error(Component.translatable("questquill.error.unsupported_language", TranslateUi.languageName(unsupported)));
            } else {
                ui.notice(Component.translatable("questquill.msg.same_language_guide",
                        TranslateUi.languageName(TargetLanguage.configured())));
            }
            return null;
        }
        return ui.cacheReady(retry) ? langs : null;
    }

    /** The page's blocks as one job (neighbouring blocks as context), and its navigation title. */
    private static List<TranslateUi.Job> jobs(ResourceLocation guideId, ParsedGuidePage page) {
        PageRef ref = new PageRef(guideId, page.getId());
        List<TranslateUi.Job> out = new ArrayList<>(2);
        String title = GuideHook.title(page);
        List<String> lines = new ArrayList<>();
        try {
            // only reads the tree, so GuideME's own one will do
            for (GuideMarkdown.Block b : GuideMarkdown.blocks(page.getAstRoot())) {
                lines.add(b.line());
            }
        } catch (RuntimeException e) {
            LOG.warn("Could not read guide page {}", page.getId(), e);
        }
        if (!lines.isEmpty()) {
            out.add(new TranslateUi.Job(lines, true, title, ref));
        }
        if (title != null) {
            out.add(new TranslateUi.Job(List.of(GuideMarkdown.titleLine(title)), false, null, new TitleRef(guideId)));
        }
        return out;
    }

    private void onLineDone(Object owner) {
        if (owner instanceof TitleRef t) {
            dirtyNavigation.add(t.guideId());
        } else {
            dirtyPages.add((PageRef) owner);
        }
    }

    /** Rebuilds the guide's navigation tree, so the sidebar shows the titles as they are now. */
    private static void refreshNavigation(MutableGuide guide) {
        MutableGuideAccessor acc = (MutableGuideAccessor) (Object) guide;
        if (acc.questquill$pages() == null) {
            return; // not loaded yet
        }
        try {
            acc.questquill$setNavigationTree(acc.questquill$buildNavigation());
        } catch (RuntimeException e) {
            LOG.warn("Could not rebuild the navigation of guide {}", guide.getId(), e);
        }
    }

    /**
     * True when the page shows other pages' titles (a list of sub-pages or a category), so a
     * translated title changes it.
     */
    private static boolean listsTitles(MutableGuide guide, ResourceLocation pageId) {
        ParsedGuidePage page = GuideHook.original(() -> guide.getParsedPage(pageId));
        if (page == null) {
            return false;
        }
        boolean[] found = {false};
        page.getAstRoot().visit(new guideme.libs.mdast.MdAstVisitor() {
            @Override
            public Result beforeNode(guideme.libs.mdast.model.MdAstNode node) {
                if (node instanceof guideme.libs.mdast.mdx.model.MdxJsxFlowElement e
                        && ("SubPages".equals(e.name()) || "CategoryIndex".equals(e.name()))) {
                    found[0] = true;
                    return Result.STOP;
                }
                return Result.CONTINUE;
            }
        });
        return found[0];
    }

    /** The guide's start page title, or its id. */
    private static String guideName(MutableGuide guide) {
        ParsedGuidePage start = GuideHook.original(() -> guide.getParsedPage(guide.getStartPage()));
        String title = start == null ? null : GuideHook.title(start);
        return title != null ? title : guide.getId().toString();
    }

    @Nullable
    private static GuideScreen guideScreen(@Nullable Screen screen) {
        return screen instanceof GuideScreen gs ? gs : null;
    }
}

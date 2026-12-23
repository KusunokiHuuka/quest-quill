package dev.questquill.neoforge.client.guide;

import com.mojang.logging.LogUtils;
import dev.questquill.core.LineTranslator;
import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.display.DisplayState;
import dev.questquill.core.service.Langs;
import dev.questquill.core.service.TranslatorService;
import dev.questquill.neoforge.TranslateConfig;
import dev.questquill.neoforge.client.TargetLanguage;
import dev.questquill.neoforge.mixin.guideme.ParsedGuidePageAccessor;
import guideme.compiler.Frontmatter;
import guideme.compiler.FrontmatterNavigation;
import guideme.compiler.PageCompiler;
import guideme.compiler.ParsedGuidePage;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides what a GuideME guide shows. Called from {@code MutableGuideMixin}: every page the guide
 * hands out ({@code getParsedPage}) and the pages its navigation is built from go through here.
 *
 * <p>A page shown translated is parsed again from its source and each block whose translation is
 * cached is replaced ({@link GuideMarkdown}); blocks not translated yet stay original. Its
 * navigation title is translated too. Pages in the target language already (the pack's own
 * translation, which GuideME loads for the game language) are never touched. Only reads the
 * in-memory cache; translating is started by the translate key ({@link GuideController}).
 */
public final class GuideHook {
    private static final Logger LOG = LogUtils.getLogger();
    /** Display state per page, and per guide for its navigation titles. */
    private static final Map<String, DisplayState> STATES = new ConcurrentHashMap<>();
    private static final Map<String, Memo> MEMO = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> BYPASS = ThreadLocal.withInitial(() -> false);
    private static volatile int generation;
    private static volatile TranslatorService service;
    /** This GuideME lacks something used here: guides are shown as written until the game restarts. */
    private static volatile boolean broken;

    private GuideHook() {
    }

    private record Memo(int generation, ParsedGuidePage original, ParsedGuidePage result) {
    }

    static void init(TranslatorService s) {
        service = s;
    }

    // ---- called from the mixin ----

    /** The page to show instead of {@code original}: itself, or a translated copy. */
    public static ParsedGuidePage page(ResourceLocation guideId, @Nullable ParsedGuidePage original) {
        if (original == null || BYPASS.get() || !active()) {
            return original;
        }
        if (!state(pageKey(guideId, original.getId())).showsTranslation(TranslateConfig.AUTO_SHOW_CACHED.get())) {
            return original;
        }
        Langs langs = TargetLanguage.langs(original.getLanguage());
        if (langs == null) {
            return original;
        }
        // the languages are part of the key: "auto" follows the game language
        String key = pageKey(guideId, original.getId()) + "|" + langs.sourceLocale() + ">" + langs.targetLocale();
        int gen = generation;
        Memo m = MEMO.get(key);
        if (m != null && m.generation == gen && m.original == original) {
            return m.result;
        }
        ParsedGuidePage result;
        try {
            result = translated(original, langs);
        } catch (LinkageError e) {
            giveUp(e);
            return original;
        }
        MEMO.put(key, new Memo(gen, original, result));
        return result;
    }

    /**
     * The pages the navigation tree is built from, with translated titles where they are cached;
     * a page switched back to the original keeps its own title.
     */
    public static Collection<ParsedGuidePage> navigationPages(ResourceLocation guideId, Collection<ParsedGuidePage> pages) {
        if (BYPASS.get() || !active() || !state(guideId.toString()).showsTranslation(TranslateConfig.AUTO_SHOW_CACHED.get())) {
            return pages;
        }
        List<ParsedGuidePage> out = new ArrayList<>(pages.size());
        boolean any = false;
        try {
            for (ParsedGuidePage p : pages) {
                ParsedGuidePage t = state(pageKey(guideId, p.getId())) == DisplayState.ORIGINAL ? p : withTranslatedTitle(p);
                any |= t != p;
                out.add(t);
            }
        } catch (LinkageError e) {
            giveUp(e);
            return pages;
        }
        return any ? out : pages;
    }

    /** GuideME runs this inside its page loading: a missing method must not take the game down. */
    private static void giveUp(LinkageError e) {
        if (!broken) {
            broken = true;
            LOG.error("This GuideME version does not fit Quest Quill: guides are shown as written", e);
        }
    }

    // ---- shared with the controller ----

    /** Runs {@code action} with every page and title shown as written (to read the originals). */
    static <T> T original(java.util.function.Supplier<T> action) {
        boolean before = BYPASS.get();
        BYPASS.set(true);
        try {
            return action.get();
        } finally {
            BYPASS.set(before);
        }
    }

    static String pageKey(ResourceLocation guideId, ResourceLocation pageId) {
        return guideId + "|" + pageId;
    }

    static DisplayState state(String key) {
        return STATES.getOrDefault(key, DisplayState.DEFAULT);
    }

    static void setState(String key, DisplayState state) {
        if (state == DisplayState.DEFAULT) {
            STATES.remove(key);
        } else {
            STATES.put(key, state);
        }
        invalidate();
    }

    static void resetStates() {
        STATES.clear();
        invalidate();
    }

    /** Forget built pages (after new translations, a state change or a config change). */
    static void invalidate() {
        generation++;
        MEMO.clear();
    }

    /** The page's text, as GuideME read it from the resource. */
    static String source(ParsedGuidePage page) {
        return ((ParsedGuidePageAccessor) page).questquill$source();
    }

    @Nullable
    static String title(ParsedGuidePage page) {
        FrontmatterNavigation nav = page.getFrontmatter().navigationEntry();
        return nav == null || nav.title() == null || nav.title().isBlank() ? null : nav.title();
    }

    // ---- building ----

    private static boolean active() {
        return TranslateConfig.SPEC.isLoaded() && TranslateConfig.ENABLED.get() && service != null && !broken;
    }

    @Nullable
    private static LineTranslator lines(Langs langs) {
        TranslatorService s = service;
        QuestTextTranslator qt = s == null ? null : s.translator(langs);
        return qt == null ? null : qt.lineTranslator();
    }

    private static ParsedGuidePage translated(ParsedGuidePage original, Langs langs) {
        LineTranslator lines = lines(langs);
        if (lines == null) {
            return original;
        }
        // a fresh tree: the original is shared with GuideME (search index, other screens)
        ParsedGuidePage fresh;
        try {
            fresh = PageCompiler.parse(original.getSourcePack(), original.getLanguage(), original.getId(), source(original));
        } catch (RuntimeException e) {
            return original;
        }
        boolean any = false;
        for (GuideMarkdown.Block b : GuideMarkdown.blocks(fresh.getAstRoot())) {
            Optional<String> t = lines.cached(b.line());
            if (t.isPresent() && !t.get().equals(b.line()) && GuideMarkdown.apply(b, t.get())) {
                any = true;
            }
        }
        Frontmatter fm = translatedFrontmatter(fresh.getFrontmatter(), lines);
        any |= fm != fresh.getFrontmatter();
        if (!any) {
            return original;
        }
        return new ParsedGuidePage(original.getSourcePack(), original.getId(), source(original), fresh.getAstRoot(), fm,
                original.getLanguage());
    }

    private static ParsedGuidePage withTranslatedTitle(ParsedGuidePage page) {
        Langs langs = TargetLanguage.langs(page.getLanguage());
        LineTranslator lines = langs == null ? null : lines(langs);
        if (lines == null) {
            return page;
        }
        Frontmatter fm = translatedFrontmatter(page.getFrontmatter(), lines);
        if (fm == page.getFrontmatter()) {
            return page;
        }
        return new ParsedGuidePage(page.getSourcePack(), page.getId(), source(page), page.getAstRoot(), fm, page.getLanguage());
    }

    /** The frontmatter with the cached translation of its navigation title, or itself. */
    private static Frontmatter translatedFrontmatter(Frontmatter fm, LineTranslator lines) {
        FrontmatterNavigation nav = fm.navigationEntry();
        if (nav == null || nav.title() == null || nav.title().isBlank()) {
            return fm;
        }
        String line = GuideMarkdown.titleLine(nav.title());
        Optional<String> t = lines.cached(line);
        if (t.isEmpty() || t.get().equals(line)) {
            return fm;
        }
        String title;
        try {
            title = GuideMarkdown.plainText(t.get());
        } catch (RuntimeException e) {
            return fm;
        }
        if (title.isEmpty()) {
            return fm;
        }
        try {
            return new Frontmatter(withTitle(nav, title), fm.additionalProperties());
        } catch (ReflectiveOperationException e) {
            LOG.warn("Could not translate the guide title {}", nav.title(), e);
            return fm;
        }
    }

    /**
     * {@code nav} with another title. Copies whatever parts the record has in this GuideME: 21.1.21
     * added one ({@code maxDepth}), and naming it would crash on every version before.
     */
    private static FrontmatterNavigation withTitle(FrontmatterNavigation nav, String title) throws ReflectiveOperationException {
        RecordComponent[] parts = FrontmatterNavigation.class.getRecordComponents();
        Class<?>[] types = new Class<?>[parts.length];
        Object[] values = new Object[parts.length];
        for (int i = 0; i < parts.length; i++) {
            types[i] = parts[i].getType();
            values[i] = parts[i].getName().equals("title") ? title : parts[i].getAccessor().invoke(nav);
        }
        return FrontmatterNavigation.class.getConstructor(types).newInstance(values);
    }
}

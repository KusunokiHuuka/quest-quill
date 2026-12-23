package dev.questquill.core;

import dev.questquill.core.cache.CacheKey;
import dev.questquill.core.cache.TranslationCache;
import dev.questquill.core.engine.GenerationOptions;
import dev.questquill.core.engine.OutputTruncatedException;
import dev.questquill.core.engine.TranslationBackend;
import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.markup.CjkSpaces;
import dev.questquill.core.markup.LegacyLine;
import dev.questquill.core.markup.MarkedLine;
import dev.questquill.core.markup.Markup;
import dev.questquill.core.markup.MarkupException;
import dev.questquill.core.markup.NameGuard;
import dev.questquill.core.prompt.GlossaryEntry;
import dev.questquill.core.prompt.Languages;
import dev.questquill.core.prompt.PfmlPrompt;
import dev.questquill.core.schedule.TranslationScheduler;
import dev.questquill.core.schedule.TranslationScheduler.Priority;
import dev.questquill.core.schedule.TranslationScheduler.Tag;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Translates one FTB Quests line: classify, check the cache, build the prompt, call the model,
 * check the tags and rebuild, falling back step by step:
 * <ol>
 *   <li>translate with tags, all tags required; glossary names are wrapped in tags of their own
 *       and put back exactly ({@link NameGuard});</li>
 *   <li>retry once with a little sampling, dropped styled tags tolerated;</li>
 *   <li>translate the text without styled tags; the line loses its inner styling
 *       ({@link Outcome#STRIPPED});</li>
 *   <li>keep the original line ({@link Outcome#ORIGINAL}), not cached, only remembered
 *       as failed: tried again when forced, or after a restart.</li>
 * </ol>
 * A backend failure (server down) fails the future instead: that is not a translation result.
 * Output cut off at the token limit counts as a failed attempt, never as a translation.
 *
 * <p>Works the same for every language PLaMo supports ({@link Languages}): a line already written
 * in the target language's script (and not the source's) is passed through, and a line not
 * written in the declared source language is sent without a source language, so the model
 * detects it (an English quest file with some Chinese lines, say).
 */
public final class LineTranslator {

    public enum Outcome {
        /** Nothing to translate (blank, image, no letters, already in the target language, ...). */
        PASSTHROUGH,
        CACHED,
        TRANSLATED,
        STRIPPED,
        /** Every attempt broke the markup; the original line is returned. */
        ORIGINAL
    }

    public record Result(String text, Outcome outcome) {
    }

    private static final double RETRY_TEMPERATURE = 0.3;
    /** Asked again for another translation: at 0 the model gives the same one nearly every time. */
    private static final double[] VARIED_TEMPERATURES = {0.3, 0.5, 0.7};
    /** Longer lines are translated paragraph by paragraph: the model loses track of their many tags. */
    private static final int LONG_LINE_CHARS = 600;
    private static final int PARAGRAPH_CONTEXT_CHARS = 300;

    private final TranslationBackend backend;
    private final TranslationScheduler scheduler;
    private final TranslationCache cache;
    private final Supplier<GlossaryIndex> glossary;
    private final TranslatorSettings settings;
    private final String fingerprint;
    /** The same settings with other models: their translations are shown until this model has made its own. */
    private final List<String> otherFingerprints;
    private final Map<String, Running> inflight = new ConcurrentHashMap<>();
    /** Translations the player asked to replace this session, by cache key ({@link #another}). */
    private final Map<String, Set<String>> turnedDown = new ConcurrentHashMap<>();

    /** A line being translated, and who wants it. */
    private record Running(CompletableFuture<Result> result, Tag tag) {
    }

    /** @param glossary supplies the current index; return {@link GlossaryIndex#empty()} until it is built */
    public LineTranslator(TranslationBackend backend, TranslationScheduler scheduler, TranslationCache cache,
                          Supplier<GlossaryIndex> glossary, TranslatorSettings settings) {
        this(backend, scheduler, cache, glossary, settings, List.of());
    }

    /**
     * @param glossary    supplies the current index; return {@link GlossaryIndex#empty()} until it is built
     * @param otherModels models whose translations {@link #cached} falls back to, the best first
     */
    public LineTranslator(TranslationBackend backend, TranslationScheduler scheduler, TranslationCache cache,
                          Supplier<GlossaryIndex> glossary, TranslatorSettings settings, List<String> otherModels) {
        this.backend = Objects.requireNonNull(backend);
        this.scheduler = Objects.requireNonNull(scheduler);
        this.cache = Objects.requireNonNull(cache);
        this.glossary = Objects.requireNonNull(glossary);
        this.settings = Objects.requireNonNull(settings);
        this.fingerprint = settings.fingerprint();
        this.otherFingerprints = otherModels.stream().map(m -> settings.withModel(m).fingerprint()).toList();
    }

    public TranslatorSettings settings() {
        return settings;
    }

    /**
     * What to show for {@code line} without calling the model: the cached translation (this model's,
     * or else another's, so changing the model does not turn the book back to the original), or the
     * line itself when there is nothing to translate. Cheap enough for the render thread.
     */
    public Optional<String> cached(String line) {
        Markup.Parsed p = Markup.parse(line, settings.tagSyntax());
        if (!translatable(p)) {
            return Optional.of(line);
        }
        Optional<TranslationCache.Entry> own = cache.get(CacheKey.of(fingerprint, line));
        for (int i = 0; own.isEmpty() && i < otherFingerprints.size(); i++) {
            own = cache.get(CacheKey.of(otherFingerprints.get(i), line));
        }
        return own.map(TranslationCache.Entry::value);
    }

    /**
     * Translating {@code line} would call the model: this model has not translated it, and is not
     * known to fail (a line it cannot do must not make its quest look unfinished forever).
     */
    public boolean missing(String line) {
        if (!translatable(Markup.parse(line, settings.tagSyntax()))) {
            return false;
        }
        String key = CacheKey.of(fingerprint, line);
        return cache.get(key).isEmpty() && !cache.isFailed(key);
    }

    /** The model could not translate {@code line}: it is shown in the original. */
    public boolean failed(String line) {
        return cached(line).isEmpty() && cache.isFailed(CacheKey.of(fingerprint, line));
    }

    /**
     * @param context reference text for the model (quest title, neighbouring lines); may be null
     * @param force   the player wants another translation than the cached one ({@link #another})
     */
    public CompletableFuture<Result> translate(String line, String context, Priority priority, Object group, boolean force) {
        Markup.Parsed p = Markup.parse(line, settings.tagSyntax());
        if (!translatable(p)) {
            return CompletableFuture.completedFuture(new Result(line, Outcome.PASSTHROUGH));
        }
        String key = CacheKey.of(fingerprint, line);
        if (!force) {
            Optional<TranslationCache.Entry> hit = cache.get(key);
            if (hit.isPresent()) {
                return CompletableFuture.completedFuture(new Result(hit.get().value(), Outcome.CACHED));
            }
            if (cache.isFailed(key)) {
                return CompletableFuture.completedFuture(new Result(line, Outcome.ORIGINAL));
            }
        }
        CompletableFuture<Result> mine = new CompletableFuture<>();
        Running entry = new Running(mine, new Tag(priority, group));
        Running running = inflight.putIfAbsent(key, entry);
        if (running != null) {
            // a chapter's line the player now opened: ahead of the rest, and kept if the chapter stops
            scheduler.join(running.tag(), priority, group);
            return running.result();
        }
        if (!force) {
            // the same line may have finished between the cache lookup above and putIfAbsent
            Optional<TranslationCache.Entry> hit = cache.get(key);
            if (hit.isPresent()) {
                inflight.remove(key, entry);
                mine.complete(new Result(hit.get().value(), Outcome.CACHED));
                return mine;
            }
        }
        CompletableFuture<Result> work;
        try {
            Optional<TranslationCache.Entry> old = force ? cache.get(key) : Optional.empty();
            old.ifPresent(o -> turnedDown.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet()).add(o.value()));
            work = old.isPresent() || (force && cache.isFailed(key))
                    ? another(p.marked(), line, context, entry.tag(), key, old.orElse(null), 0, null)
                    : run(p.marked(), line, context, entry.tag(), 0);
        } catch (RuntimeException e) {
            work = CompletableFuture.failedFuture(e);
        }
        work.whenComplete((r, err) -> {
            if (err != null) {
                inflight.remove(key, entry);
                mine.completeExceptionally(err);
                return;
            }
            // cached before it stops being in flight: a request in between finds one or the other
            if (r.outcome() == Outcome.TRANSLATED) {
                cache.put(key, r.text(), TranslationCache.Quality.OK);
            } else if (r.outcome() == Outcome.STRIPPED) {
                cache.put(key, r.text(), TranslationCache.Quality.STRIPPED);
            } else if (r.outcome() == Outcome.ORIGINAL) {
                cache.markFailed(key);
            }
            inflight.remove(key, entry);
            mine.complete(r);
        });
        return mine;
    }

    /** Has letters, and is not already in the target language. */
    private boolean translatable(Markup.Parsed p) {
        return p.translatable() && !Languages.alreadyIn(p.marked().plainText(), settings.sourceLang(), settings.targetLang());
    }

    /** The declared source language, or null (let the model detect it) when the line is not in it. */
    private String promptSourceLang(String plainText) {
        return Languages.get(settings.sourceLang())
                .filter(l -> l.writtenIn(plainText))
                .map(Languages.Language::code)
                .orElse(null);
    }

    /**
     * Names in the line: the glossary's matches, plus every coloured run that is exactly a name
     * ("The &aFurnace&r is ..."), which the word rules alone could miss. When names are kept, a
     * coloured run of two or more capitalised words ending like item names do
     * ("&aCreosote Coated Charcoal Block&r", not "&cRead This First&r") is kept as well, in the
     * glossary or not: the quest's author marked it as a name. All of them are guarded; the
     * prompt's glossary lists at most {@code glossaryLimit} of them.
     */
    private List<GlossaryEntry> terms(MarkedLine marked) {
        if (settings.glossaryLimit() <= 0) {
            return List.of();
        }
        GlossaryIndex index = glossary.get();
        List<GlossaryEntry> terms = new ArrayList<>(index.match(marked.plainText(), settings.glossaryLimit()));
        for (String run : marked.styledTexts()) {
            Optional<GlossaryEntry> e = index.whole(run);
            String name = trimPunctuation(run);
            if (e.isEmpty() && settings.keepNames() && looksLikeName(name, index)) {
                e = Optional.of(new GlossaryEntry(name, name));
            }
            e.filter(x -> terms.stream().noneMatch(t -> t.source().equalsIgnoreCase(x.source())))
                    .ifPresent(terms::add);
        }
        return terms;
    }

    /**
     * Two or more words, each a capital letter or digit followed by letters, digits, ' or -
     * ("Storage Bus", "MK2 Casing"), the last one a word item names end with ({@code index}).
     */
    static boolean looksLikeName(String name, GlossaryIndex index) {
        String[] words = name.split("\\s+");
        if (words.length < 2) {
            return false;
        }
        for (String w : words) {
            if (w.isEmpty() || !(Character.isUpperCase(w.charAt(0)) || Character.isDigit(w.charAt(0)))) {
                return false;
            }
            for (int i = 1; i < w.length(); i++) {
                char c = w.charAt(i);
                if (!Character.isLetterOrDigit(c) && c != '\'' && c != '-') {
                    return false; // "50%", "Here!", "A.B"
                }
            }
        }
        return index.endsAName(words[words.length - 1]);
    }

    /** Without spaces and punctuation around it ("Storage Bus." -> "Storage Bus"). */
    static String trimPunctuation(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && !Character.isLetterOrDigit(s.charAt(a))) {
            a++;
        }
        while (b > a && !Character.isLetterOrDigit(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }

    /**
     * A translation that differs from {@code old} and, if possible, from every one the player
     * turned down before; tries a few times, each one freer. An old one with its styling is not
     * replaced by one without. Nothing new: the old one stays.
     *
     * @param old      the cached translation, or null when the line had failed
     * @param fallback the best one so far that is only second choice, or null
     */
    private CompletableFuture<Result> another(MarkedLine marked, String line, String context, Tag tag, String key,
                                              TranslationCache.Entry old, int attempt, Result fallback) {
        return run(marked, line, context, tag, VARIED_TEMPERATURES[attempt]).thenCompose(r -> {
            boolean styled = r.outcome() == Outcome.TRANSLATED;
            if (styled && !turnedDown.getOrDefault(key, Set.of()).contains(r.text())) {
                return CompletableFuture.completedFuture(r);
            }
            boolean usable = (old == null || !r.text().equals(old.value()))
                    && (styled || (r.outcome() == Outcome.STRIPPED
                    && (old == null || old.quality() == TranslationCache.Quality.STRIPPED)));
            Result best = usable && (fallback == null || (styled && fallback.outcome() != Outcome.TRANSLATED)) ? r : fallback;
            if (attempt + 1 < VARIED_TEMPERATURES.length) {
                return another(marked, line, context, tag, key, old, attempt + 1, best);
            }
            return best != null ? CompletableFuture.completedFuture(best)
                    : old != null ? done(old.value(), Outcome.CACHED) : done(line, Outcome.ORIGINAL);
        });
    }

    /** @param temperature 0, or more for {@link #another} translation */
    private CompletableFuture<Result> run(MarkedLine marked, String line, String context, Tag tag, double temperature) {
        return marked.source().length() > LONG_LINE_CHARS && splits(marked, line)
                ? byParagraph(line, context, tag, temperature)
                : whole(marked, line, context, tag, temperature);
    }

    /** A plain (not JSON) line of several paragraphs. */
    private static boolean splits(MarkedLine marked, String line) {
        return marked instanceof LegacyLine && LegacyLine.paragraphs(line).texts().size() > 1;
    }

    /**
     * Each paragraph on its own, with the one before it as context. One that cannot be translated
     * stays as it is or loses its styling without taking the others along.
     */
    private CompletableFuture<Result> byParagraph(String line, String context, Tag tag, double temperature) {
        LegacyLine.Paragraphs paragraphs = LegacyLine.paragraphs(line);
        List<CompletableFuture<Result>> parts = new ArrayList<>();
        String before = "";
        for (String text : paragraphs.texts()) {
            LegacyLine marked = LegacyLine.parse(text, settings.tagSyntax());
            String plain = marked.plainText().strip();
            if (plain.codePoints().noneMatch(Character::isLetter)
                    || Languages.alreadyIn(plain, settings.sourceLang(), settings.targetLang())) {
                parts.add(done(text, Outcome.PASSTHROUGH));
                continue;
            }
            String around = context == null ? before : before.isEmpty() ? context : context + "\n" + before;
            parts.add(whole(marked, text, around.isEmpty() ? null : around, tag, temperature));
            before = plain.length() > PARAGRAPH_CONTEXT_CHARS ? plain.substring(0, PARAGRAPH_CONTEXT_CHARS) : plain;
        }
        return CompletableFuture.allOf(parts.toArray(CompletableFuture[]::new)).thenApply(v -> {
            List<Result> results = parts.stream().map(CompletableFuture::join).toList();
            if (results.stream().noneMatch(r -> r.outcome() == Outcome.TRANSLATED || r.outcome() == Outcome.STRIPPED)) {
                return new Result(line, Outcome.ORIGINAL);
            }
            boolean all = results.stream().noneMatch(r -> r.outcome() == Outcome.STRIPPED || r.outcome() == Outcome.ORIGINAL);
            return new Result(paragraphs.join(results.stream().map(Result::text).toList()),
                    all ? Outcome.TRANSLATED : Outcome.STRIPPED);
        });
    }

    private CompletableFuture<Result> whole(MarkedLine marked, String line, String context, Tag tag,
                                            double temperature) {
        List<GlossaryEntry> terms = terms(marked);
        String sourceLang = promptSourceLang(marked.plainText());
        // names in their own tags, restored exactly afterwards (kept, or the official target name)
        NameGuard names = NameGuard.wrap(marked.source(), terms, settings.keepNames(), settings.tagSyntax(),
                marked.styledCount() + marked.atomCount() + 1);
        String prompt = prompt(names.source(), sourceLang, context, terms);
        int len = marked.source().length();

        return call(prompt, len, temperature, tag)
                .thenCompose(out -> {
                    Optional<String> ok = names.restore(out, true, cjkTarget()).flatMap(o -> rebuild(marked, o, true));
                    if (ok.isPresent()) {
                        return done(ok.get(), Outcome.TRANSLATED);
                    }
                    return call(prompt, len, Math.max(RETRY_TEMPERATURE, temperature), tag).thenCompose(out2 -> {
                        Optional<String> ok2 = names.restore(out2, false, cjkTarget()).flatMap(o -> rebuild(marked, o, false));
                        if (ok2.isPresent()) {
                            return done(ok2.get(), Outcome.TRANSLATED);
                        }
                        if (!names.addsTags()) {
                            return stripped(marked, line, sourceLang, context, terms, tag, temperature);
                        }
                        // the added name tags may be what got in the way: once more without them,
                        // styling kept (names that fill a whole styled run are still put back)
                        String plain = prompt(marked.source(), sourceLang, context, terms);
                        return call(plain, len, temperature, tag).thenCompose(out3 -> {
                            Optional<String> ok3 = names.restore(out3, false, cjkTarget()).flatMap(o -> rebuild(marked, o, false));
                            return ok3.isPresent()
                                    ? done(ok3.get(), Outcome.TRANSLATED)
                                    : stripped(marked, line, sourceLang, context, terms, tag, temperature);
                        });
                    });
                });
    }

    /**
     * Last resort: paragraph by paragraph if the line has several, else the text without its inner
     * styling; the original line if even that fails.
     */
    private CompletableFuture<Result> stripped(MarkedLine marked, String line, String sourceLang, String context,
                                               List<GlossaryEntry> terms, Tag tag, double temperature) {
        if (splits(marked, line)) {
            return byParagraph(line, context, tag, temperature);
        }
        if (marked.styledCount() == 0) {
            return done(line, Outcome.ORIGINAL);
        }
        String stripped = prompt(marked.strippedSource(), sourceLang, context, terms);
        return call(stripped, marked.strippedSource().length(), temperature, tag)
                .thenApply(out -> rebuildStripped(marked, out)
                        .map(s -> new Result(s, Outcome.STRIPPED))
                        .orElseGet(() -> new Result(line, Outcome.ORIGINAL)));
    }

    private String prompt(String input, String sourceLang, String context, List<GlossaryEntry> terms) {
        List<GlossaryEntry> listed = terms.size() > settings.glossaryLimit() ? terms.subList(0, settings.glossaryLimit()) : terms;
        return PfmlPrompt.build(input, sourceLang, settings.targetLang(), settings.form(), context, listed);
    }

    /** Cut-off output becomes "", which every rebuild rejects, so the next fallback step runs. */
    private CompletableFuture<String> call(String prompt, int sourceChars, double temperature, Tag tag) {
        GenerationOptions opts = GenerationOptions.forSource(sourceChars, Languages.tokensPerChar(settings.targetLang()), temperature);
        return scheduler.submit(tag, () -> backend.complete(prompt, opts))
                .exceptionallyCompose(e -> {
                    Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
                    return cause instanceof OutputTruncatedException
                            ? CompletableFuture.completedFuture("")
                            : CompletableFuture.failedFuture(cause);
                });
    }

    private static CompletableFuture<Result> done(String text, Outcome outcome) {
        return CompletableFuture.completedFuture(new Result(text, outcome));
    }

    private Optional<String> rebuild(MarkedLine marked, String output, boolean strict) {
        String out = clean(output);
        if (!plausible(out, marked.source())) {
            return Optional.empty();
        }
        try {
            return Optional.of(marked.rebuildFromOutput(out, strict));
        } catch (MarkupException e) {
            return Optional.empty();
        }
    }

    private Optional<String> rebuildStripped(MarkedLine marked, String output) {
        String out = clean(cjkTarget() ? CjkSpaces.drop(output, settings.tagSyntax(), List.of()) : output);
        if (!plausible(out, marked.strippedSource())) {
            return Optional.empty();
        }
        try {
            return Optional.of(marked.rebuildStrippedFromOutput(out));
        } catch (MarkupException e) {
            return Optional.empty();
        }
    }

    /** Japanese or Chinese: no spaces between words ({@link CjkSpaces}). */
    private boolean cjkTarget() {
        return Languages.get(settings.targetLang())
                .map(l -> l.noSpaces() && l.scripts().contains(Character.UnicodeScript.HAN))
                .orElse(false);
    }

    /** Lines are single-line: newlines in the output are joined (without a space where words have none). */
    String clean(String output) {
        String s = output.strip();
        int junk = s.indexOf("<|plamo:");
        if (junk >= 0) {
            s = s.substring(0, junk).strip();
        }
        String joiner = Languages.noSpaces(settings.targetLang()) ? "" : " ";
        return s.replaceAll("\\s*\\R\\s*", joiner);
    }

    /** Rejects empty output and runaway generations. */
    static boolean plausible(String output, String source) {
        return !output.isBlank() && output.length() <= source.length() * 6 + 40;
    }
}

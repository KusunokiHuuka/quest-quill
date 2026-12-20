package dev.ftbqtranslate.core;

import dev.ftbqtranslate.core.cache.CacheKey;
import dev.ftbqtranslate.core.cache.TranslationCache;
import dev.ftbqtranslate.core.engine.GenerationOptions;
import dev.ftbqtranslate.core.engine.OutputTruncatedException;
import dev.ftbqtranslate.core.engine.TranslationBackend;
import dev.ftbqtranslate.core.glossary.GlossaryIndex;
import dev.ftbqtranslate.core.markup.MarkedLine;
import dev.ftbqtranslate.core.markup.Markup;
import dev.ftbqtranslate.core.markup.MarkupException;
import dev.ftbqtranslate.core.markup.NameGuard;
import dev.ftbqtranslate.core.prompt.GlossaryEntry;
import dev.ftbqtranslate.core.prompt.Languages;
import dev.ftbqtranslate.core.prompt.PfmlPrompt;
import dev.ftbqtranslate.core.schedule.TranslationScheduler;
import dev.ftbqtranslate.core.schedule.TranslationScheduler.Priority;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
 *   <li>keep the original line ({@link Outcome#ORIGINAL}), not cached, so it is retried next time.</li>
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

    private final TranslationBackend backend;
    private final TranslationScheduler scheduler;
    private final TranslationCache cache;
    private final Supplier<GlossaryIndex> glossary;
    private final TranslatorSettings settings;
    private final String fingerprint;
    private final Map<String, CompletableFuture<Result>> inflight = new ConcurrentHashMap<>();

    /** @param glossary supplies the current index; return {@link GlossaryIndex#empty()} until it is built */
    public LineTranslator(TranslationBackend backend, TranslationScheduler scheduler, TranslationCache cache,
                          Supplier<GlossaryIndex> glossary, TranslatorSettings settings) {
        this.backend = Objects.requireNonNull(backend);
        this.scheduler = Objects.requireNonNull(scheduler);
        this.cache = Objects.requireNonNull(cache);
        this.glossary = Objects.requireNonNull(glossary);
        this.settings = Objects.requireNonNull(settings);
        this.fingerprint = settings.fingerprint();
    }

    public TranslatorSettings settings() {
        return settings;
    }

    /**
     * The translation if it is known without calling the model: the cached text, or the line itself
     * when there is nothing to translate. Cheap enough for the render thread.
     */
    public Optional<String> cached(String line) {
        Markup.Parsed p = Markup.parse(line, settings.tagSyntax());
        if (!translatable(p)) {
            return Optional.of(line);
        }
        return cache.get(CacheKey.of(fingerprint, line)).map(TranslationCache.Entry::value);
    }

    /**
     * @param context reference text for the model (quest title, neighbouring lines); may be null
     * @param force   ignore the cache and overwrite it with a new translation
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
        }
        CompletableFuture<Result> mine = new CompletableFuture<>();
        CompletableFuture<Result> running = inflight.putIfAbsent(key, mine);
        if (running != null) {
            return running;
        }
        CompletableFuture<Result> work;
        try {
            work = run(p.marked(), line, context, priority, group);
        } catch (RuntimeException e) {
            work = CompletableFuture.failedFuture(e);
        }
        work.whenComplete((r, err) -> {
            inflight.remove(key, mine);
            if (err != null) {
                mine.completeExceptionally(err);
                return;
            }
            if (r.outcome() == Outcome.TRANSLATED) {
                cache.put(key, r.text(), TranslationCache.Quality.OK);
            } else if (r.outcome() == Outcome.STRIPPED) {
                cache.put(key, r.text(), TranslationCache.Quality.STRIPPED);
            }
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

    private CompletableFuture<Result> run(MarkedLine marked, String line, String context, Priority priority, Object group) {
        List<GlossaryEntry> terms = settings.glossaryLimit() > 0
                ? glossary.get().match(marked.plainText(), settings.glossaryLimit())
                : List.of();
        String sourceLang = promptSourceLang(marked.plainText());
        // names in their own tags, restored exactly afterwards (kept, or the official target name)
        NameGuard names = NameGuard.wrap(marked.source(), terms, settings.keepNames(), settings.tagSyntax(),
                marked.styledCount() + marked.atomCount() + 1);
        String prompt = prompt(names.source(), sourceLang, context, terms);
        int len = marked.source().length();

        return call(prompt, len, 0, priority, group)
                .thenCompose(out -> {
                    Optional<String> ok = names.restore(out, true).flatMap(o -> rebuild(marked, o, true));
                    if (ok.isPresent()) {
                        return done(ok.get(), Outcome.TRANSLATED);
                    }
                    return call(prompt, len, RETRY_TEMPERATURE, priority, group).thenCompose(out2 -> {
                        Optional<String> ok2 = names.restore(out2, false).flatMap(o -> rebuild(marked, o, false));
                        if (ok2.isPresent()) {
                            return done(ok2.get(), Outcome.TRANSLATED);
                        }
                        if (names.count() == 0) {
                            return stripped(marked, line, sourceLang, context, terms, priority, group);
                        }
                        // the name tags may be what got in the way: once more without them, styling kept
                        String plain = prompt(marked.source(), sourceLang, context, terms);
                        return call(plain, len, 0, priority, group).thenCompose(out3 -> {
                            Optional<String> ok3 = rebuild(marked, out3, false);
                            return ok3.isPresent()
                                    ? done(ok3.get(), Outcome.TRANSLATED)
                                    : stripped(marked, line, sourceLang, context, terms, priority, group);
                        });
                    });
                });
    }

    /** Last resort: the text without its inner styling; the original line if even that fails. */
    private CompletableFuture<Result> stripped(MarkedLine marked, String line, String sourceLang, String context,
                                               List<GlossaryEntry> terms, Priority priority, Object group) {
        if (marked.styledCount() == 0) {
            return done(line, Outcome.ORIGINAL);
        }
        String stripped = prompt(marked.strippedSource(), sourceLang, context, terms);
        return call(stripped, marked.strippedSource().length(), 0, priority, group)
                .thenApply(out -> rebuildStripped(marked, out)
                        .map(s -> new Result(s, Outcome.STRIPPED))
                        .orElseGet(() -> new Result(line, Outcome.ORIGINAL)));
    }

    private String prompt(String input, String sourceLang, String context, List<GlossaryEntry> terms) {
        return PfmlPrompt.build(input, sourceLang, settings.targetLang(), settings.form(), context, terms);
    }

    /** Cut-off output becomes "", which every rebuild rejects, so the next fallback step runs. */
    private CompletableFuture<String> call(String prompt, int sourceChars, double temperature, Priority priority, Object group) {
        GenerationOptions opts = GenerationOptions.forSource(sourceChars, Languages.tokensPerChar(settings.targetLang()), temperature);
        return scheduler.submit(priority, group, () -> backend.complete(prompt, opts))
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
        String out = clean(output);
        if (!plausible(out, marked.strippedSource())) {
            return Optional.empty();
        }
        try {
            return Optional.of(marked.rebuildStrippedFromOutput(out));
        } catch (MarkupException e) {
            return Optional.empty();
        }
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

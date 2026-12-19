package dev.ftbqtranslate.core;

import dev.ftbqtranslate.core.markup.Markup;
import dev.ftbqtranslate.core.schedule.TranslationScheduler.Priority;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Translates quest fields (title, subtitle, description) line by line.
 *
 * <p>Each line is translated on its own, so the line count and the place of images and page
 * breaks never change. To keep the text natural, the model gets the quest title and the
 * neighbouring lines as reference context.
 */
public final class QuestTextTranslator {
    private static final int CONTEXT_BEFORE = 2;
    private static final int CONTEXT_AFTER = 1;
    private static final int CONTEXT_LINE_CHARS = 300;

    private final LineTranslator lines;

    public QuestTextTranslator(LineTranslator lines) {
        this.lines = lines;
    }

    public LineTranslator lineTranslator() {
        return lines;
    }

    /** All lines translated, if every line is cached or needs no translation; otherwise empty. */
    public Optional<List<String>> cachedLines(List<String> source) {
        List<String> out = new ArrayList<>(source.size());
        for (String line : source) {
            Optional<String> t = lines.cached(line);
            if (t.isEmpty()) {
                return Optional.empty();
            }
            out.add(t.get());
        }
        return Optional.of(out);
    }

    /**
     * Starts translating every line. The futures complete independently, so a caller can show
     * progress per line.
     *
     * @param title quest (or chapter) title used as context; may be null
     */
    public List<CompletableFuture<LineTranslator.Result>> submitLines(List<String> source, String title,
                                                                      Priority priority, Object group, boolean force) {
        List<String> plain = source.stream()
                .map(l -> Markup.plainTextOf(l, lines.settings().tagSyntax()))
                .toList();
        List<CompletableFuture<LineTranslator.Result>> out = new ArrayList<>(source.size());
        for (int i = 0; i < source.size(); i++) {
            out.add(lines.translate(source.get(i), contextFor(plain, i, title), priority, group, force));
        }
        return out;
    }

    /** Translates all lines; fails if any line fails (for example, the server is down). */
    public CompletableFuture<List<String>> translateLines(List<String> source, String title,
                                                          Priority priority, Object group, boolean force) {
        List<CompletableFuture<LineTranslator.Result>> futures = submitLines(source, title, priority, group, force);
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(v -> futures.stream().map(f -> f.join().text()).toList());
    }

    /** Translates a single-line field such as a title, with optional context (e.g. the chapter title). */
    public CompletableFuture<String> translateText(String text, String context,
                                                   Priority priority, Object group, boolean force) {
        return lines.translate(text, context, priority, group, force).thenApply(LineTranslator.Result::text);
    }

    /**
     * Context for line {@code index}: the title, then up to two lines before and one after.
     * Blank and non-text lines are skipped.
     */
    static String contextFor(List<String> plainLines, int index, String title) {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isBlank()) {
            sb.append(title.strip());
        }
        int from = Math.max(0, index - CONTEXT_BEFORE);
        int to = Math.min(plainLines.size() - 1, index + CONTEXT_AFTER);
        for (int i = from; i <= to; i++) {
            if (i == index) {
                continue;
            }
            String p = plainLines.get(i).strip();
            if (p.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(p.length() > CONTEXT_LINE_CHARS ? p.substring(0, CONTEXT_LINE_CHARS) : p);
        }
        return sb.isEmpty() ? null : sb.toString();
    }
}

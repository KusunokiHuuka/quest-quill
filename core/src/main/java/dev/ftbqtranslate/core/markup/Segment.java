package dev.ftbqtranslate.core.markup;

import java.util.List;

/**
 * One run of translated output: plain text ({@code styleId == 0}) or the content of one styled tag.
 * Content is text interleaved with atoms.
 */
public record Segment(int styleId, List<Inline> content) {

    public Segment {
        content = List.copyOf(content);
    }

    public boolean isPlain() {
        return styleId == 0;
    }

    public sealed interface Inline permits Text, Atom {
    }

    public record Text(String text) implements Inline {
    }

    public record Atom(int id) implements Inline {
    }
}

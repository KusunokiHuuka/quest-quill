package dev.ftbqtranslate.core.markup;

import java.util.List;

/**
 * One translatable FTB Quests line split into text the model sees and the styling it must not see.
 *
 * <p>The model gets {@link #source()}: the line's text, with each styled run wrapped in a numbered
 * tag and each atom (escape, substitution, non-text component) replaced by a numbered placeholder.
 * Its output is parsed with {@link TaggedText} and handed to {@link #rebuild}, which puts the
 * original styling back. If the tags do not survive, {@link #strippedSource()} and
 * {@link #rebuildStripped} translate the text alone and drop the inner styling.
 */
public abstract sealed class MarkedLine permits LegacyLine, JsonLine {
    protected final TagSyntax syntax;

    protected MarkedLine(TagSyntax syntax) {
        this.syntax = syntax;
    }

    public final TagSyntax syntax() {
        return syntax;
    }

    /** Text for the model, with tags. */
    public abstract String source();

    /** Source with styled tags removed (atoms kept). Equal to {@link #source()} when there are no styled tags. */
    public abstract String strippedSource();

    /** Readable text with no tags, for context and glossary matching. */
    public abstract String plainText();

    public abstract int styledCount();

    public abstract int atomCount();

    /** True when the source carries any tag the model must preserve. */
    public final boolean hasTags() {
        return styledCount() + atomCount() > 0;
    }

    /** Rebuilds the line in its original format from parsed model output. */
    public abstract String rebuild(List<Segment> segments);

    /** Rebuilds from output of {@link #strippedSource()}: segments contain only text and atoms. */
    public abstract String rebuildStripped(List<Segment> segments);

    /** Parses model output for {@link #source()} and rebuilds it. */
    public final String rebuildFromOutput(String output, boolean requireAllStyled) throws MarkupException {
        return rebuild(TaggedText.parse(output, syntax, styledCount(), atomCount(), requireAllStyled));
    }

    /** Parses model output for {@link #strippedSource()} and rebuilds it. */
    public final String rebuildStrippedFromOutput(String output) throws MarkupException {
        // In the stripped source atoms keep their ids, which start after the styled ids.
        return rebuildStripped(TaggedText.parse(output, syntax, styledCount(), atomCount(), false));
    }
}

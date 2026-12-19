package dev.ftbqtranslate.core.markup;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.regex.Matcher;

/** Parses tagged text (model output) back into {@link Segment}s, checking the tag structure. */
public final class TaggedText {
    private TaggedText() {
    }

    /**
     * @param styledCount     styled tags use ids {@code 1..styledCount}
     * @param atomCount       atoms use ids {@code styledCount+1..styledCount+atomCount}
     * @param requireAllStyled when false, a styled tag the model dropped entirely is accepted (its
     *                         text usually survives untagged). Atoms are always required, because
     *                         dropping one loses content.
     */
    public static List<Segment> parse(String text, TagSyntax syntax, int styledCount, int atomCount,
                                      boolean requireAllStyled) throws MarkupException {
        List<Segment> out = new ArrayList<>();
        List<Segment.Inline> content = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        BitSet seen = new BitSet();
        int open = 0;
        int pos = 0;

        Matcher m = syntax.pattern().matcher(text);
        while (m.find()) {
            buf.append(text, pos, m.start());
            pos = m.end();
            boolean closing = !m.group(1).isEmpty();
            boolean atom = !m.group(3).isEmpty();
            int id = parseId(m.group(2));
            if (closing && atom) {
                throw new MarkupException("malformed tag: " + m.group());
            }

            if (atom) {
                if (id <= styledCount || id > styledCount + atomCount) {
                    throw new MarkupException("unknown atom " + id);
                }
                if (seen.get(id)) {
                    throw new MarkupException("duplicate atom " + id);
                }
                seen.set(id);
                flushText(buf, content);
                content.add(new Segment.Atom(id));
            } else if (!closing) {
                if (id < 1 || id > styledCount) {
                    throw new MarkupException("unknown tag " + id);
                }
                if (open != 0) {
                    throw new MarkupException("nested tag " + id + " inside " + open);
                }
                if (seen.get(id)) {
                    throw new MarkupException("duplicate tag " + id);
                }
                seen.set(id);
                flushText(buf, content);
                flushSegment(0, content, out);
                open = id;
            } else {
                if (id != open) {
                    throw new MarkupException("unexpected close " + id + " (open: " + open + ")");
                }
                flushText(buf, content);
                // An empty styled segment is kept so the structure still maps back to the source.
                out.add(new Segment(open, content));
                content = new ArrayList<>();
                open = 0;
            }
        }
        if (open != 0) {
            throw new MarkupException("unclosed tag " + open);
        }
        buf.append(text, pos, text.length());
        flushText(buf, content);
        flushSegment(0, content, out);

        for (int id = 1; id <= styledCount + atomCount; id++) {
            boolean isAtom = id > styledCount;
            if (!seen.get(id) && (isAtom || requireAllStyled)) {
                throw new MarkupException("missing " + (isAtom ? "atom " : "tag ") + id);
            }
        }
        return out;
    }

    private static int parseId(String digits) throws MarkupException {
        int v = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = Character.digit(digits.charAt(i), 10); // also maps full-width digits
            if (d < 0) {
                throw new MarkupException("bad id " + digits);
            }
            v = v * 10 + d;
        }
        return v;
    }

    private static void flushText(StringBuilder buf, List<Segment.Inline> content) {
        if (!buf.isEmpty()) {
            content.add(new Segment.Text(buf.toString()));
            buf.setLength(0);
        }
    }

    private static void flushSegment(int styleId, List<Segment.Inline> content, List<Segment> out) {
        if (!content.isEmpty()) {
            out.add(new Segment(styleId, content));
            content.clear();
        }
    }
}

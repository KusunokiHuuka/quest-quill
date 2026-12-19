package dev.ftbqtranslate.core.markup;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TaggedTextTest {
    private static final TagSyntax S = TagSyntax.ANGLE;

    @Test
    void parsesSegments() throws MarkupException {
        List<Segment> segs = TaggedText.parse("a<1>b<3/>c</1>d<2>e</2>", S, 2, 1, true);
        assertEquals(List.of(
                new Segment(0, List.of(new Segment.Text("a"))),
                new Segment(1, List.of(new Segment.Text("b"), new Segment.Atom(3), new Segment.Text("c"))),
                new Segment(0, List.of(new Segment.Text("d"))),
                new Segment(2, List.of(new Segment.Text("e")))), segs);
    }

    @Test
    void acceptsFullWidthAndSpacedTags() throws MarkupException {
        List<Segment> segs = TaggedText.parse("＜１＞鉄＜／１＞と< 2 >鋼</ 2 >と<３／>", S, 2, 1, true);
        assertEquals(4, segs.size());
        assertEquals(1, segs.get(0).styleId());
        assertEquals(new Segment.Atom(3), segs.get(3).content().get(1));
    }

    @Test
    void squareSyntax() throws MarkupException {
        List<Segment> segs = TaggedText.parse("x[1]y[/1][2/]", TagSyntax.SQUARE, 1, 1, true);
        assertEquals(3, segs.size());
    }

    @Test
    void rejectsBrokenStructure() {
        assertThrows(MarkupException.class, () -> TaggedText.parse("<1>a<2>b</2></1>", S, 2, 0, true), "nested");
        assertThrows(MarkupException.class, () -> TaggedText.parse("<1>a", S, 1, 0, true), "unclosed");
        assertThrows(MarkupException.class, () -> TaggedText.parse("<1>a</1><1>b</1>", S, 1, 0, true), "duplicate");
        assertThrows(MarkupException.class, () -> TaggedText.parse("<5>a</5>", S, 1, 0, false), "unknown");
        assertThrows(MarkupException.class, () -> TaggedText.parse("a</1>", S, 1, 0, false), "stray close");
        assertThrows(MarkupException.class, () -> TaggedText.parse("a", S, 1, 0, true), "missing tag");
        assertThrows(MarkupException.class, () -> TaggedText.parse("a", S, 0, 1, false), "missing atom");
    }

    @Test
    void lenientModeToleratesDroppedStyledTag() throws MarkupException {
        List<Segment> segs = TaggedText.parse("鉄と<2>鋼</2>", S, 2, 0, false);
        assertEquals(2, segs.size());
    }
}

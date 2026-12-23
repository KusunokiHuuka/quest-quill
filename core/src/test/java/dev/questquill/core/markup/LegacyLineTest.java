package dev.questquill.core.markup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LegacyLineTest {
    private static final TagSyntax S = TagSyntax.ANGLE;

    @ParameterizedTest
    @ValueSource(strings = {
            "Plain text with no codes.",
            "A raw &3Resonite Crystal&r has no use until you &6analyze it and grade it&r, &2Common&r to &zLegendary&r, and one &bEffect.&r",
            "The &n&bpassive effects don't stack&r&r, you'll receive the benefits from the strongest one.",
            "&aGreen &lbold green&r and plain",
            "&aA&r&bB&r&r&cC",
            "&#FF8800Hex coloured&r text",
            "Medium \\&\\ High Voltage",
            "Escapes: R\\&D and \\{braces\\} and a\\nnewline and \\u00e9",
            "Press {key.jump} to jump, see {open_url:https://example.com}",
            "&r&rLeading resets",
            "Trailing codes&a&l",
            "§6Section sign&r works too",
            "&6Whole line one colour",
    })
    void identityRoundTripIsExact(String line) throws MarkupException {
        LegacyLine l = LegacyLine.parse(line, S);
        assertEquals(line, l.rebuildFromOutput(l.source(), true));
    }

    @Test
    void sourceTagsStyledRunsAndAtoms() {
        LegacyLine l = LegacyLine.parse("Use &3Resonite&r on {item.x} now", S);
        assertEquals("Use <1>Resonite</1> on <2/> now", l.source());
        assertEquals("Use Resonite on  now", l.plainText());
        assertEquals(1, l.styledCount());
        assertEquals(1, l.atomCount());
    }

    @Test
    void singleStyledRunNeedsNoTags() throws MarkupException {
        LegacyLine l = LegacyLine.parse("&6Whole line one colour&r", S);
        assertEquals("Whole line one colour", l.source());
        assertEquals("&6行全体が一色&r", l.rebuildFromOutput("行全体が一色", true));
    }

    @Test
    void reorderedTranslationKeepsStyles() throws MarkupException {
        LegacyLine l = LegacyLine.parse("Turn &airon&r into &bsteel&r quickly", S);
        assertEquals("Turn <1>iron</1> into <2>steel</2> quickly", l.source());
        // Japanese moves the runs around.
        String out = l.rebuildFromOutput("<1>鉄</1>を素早く<2>鋼</2>に変える", true);
        assertEquals("&a鉄&rを素早く&b鋼&rに変える", out);
    }

    @Test
    void swappedRunsGetTheirOwnCodes() throws MarkupException {
        LegacyLine l = LegacyLine.parse("&aA&r and &bB&r", S);
        String out = l.rebuildFromOutput("<2>B</2>と<1>A</1>", true);
        assertEquals("&bB&rと&aA", out);
    }

    @Test
    void nestedCumulativeStyleIsRecomputedWhenReordered() throws MarkupException {
        LegacyLine l = LegacyLine.parse("&aGreen &lbold&r end", S);
        // <2> is green+bold; emitted first it needs the full cumulative codes.
        String out = l.rebuildFromOutput("<2>太字</2><1>緑</1>終わり", true);
        assertEquals("&a&l太字&r&a緑&r終わり", out);
    }

    @Test
    void translatedTextIsEscaped() throws MarkupException {
        LegacyLine l = LegacyLine.parse("Research and development", S);
        assertEquals("R\\&D と \\{x\\} と \\\\ と \\&\\ ", l.rebuildFromOutput("R&D と {x} と \\ と & ", true));
    }

    @Test
    void punctuationEscapesAreTextNotAtoms() throws MarkupException {
        LegacyLine l = LegacyLine.parse("plains \\& savannas", S);
        assertEquals("plains & savannas", l.source());
        assertEquals(0, l.atomCount());
        assertEquals("平原\\&サバンナ", l.rebuildFromOutput("平原&サバンナ", true));
    }

    @Test
    void bareAmpersandIsEscapedOnRebuild() throws MarkupException {
        // FTB rejects "& " and may read "&x" as a code; the rebuilt line escapes both.
        LegacyLine l = LegacyLine.parse("Ampersand & alone and &x not a code", S);
        assertEquals("Ampersand & alone and &x not a code", l.source());
        assertEquals("Ampersand \\&\\ alone and \\&x not a code", l.rebuildFromOutput(l.source(), true));
    }

    @Test
    void atomsAreCopiedVerbatim() throws MarkupException {
        LegacyLine l = LegacyLine.parse("Press {key.jump} twice", S);
        assertEquals("{key.jump}を2回押す", l.rebuildFromOutput("<1/>を2回押す", true));
    }

    @Test
    void missingAtomIsRejected() {
        LegacyLine l = LegacyLine.parse("Press {key.jump} twice", S);
        assertThrows(MarkupException.class, () -> l.rebuildFromOutput("2回押す", true));
    }

    @Test
    void strippedRebuildDropsStyling() throws MarkupException {
        LegacyLine l = LegacyLine.parse("Turn &airon&r into {x}", S);
        assertEquals("Turn iron into <2/>", l.strippedSource());
        assertEquals("鉄を{x}に", l.rebuildStrippedFromOutput("鉄を<2/>に"));
    }

    @Test
    void lineBreaksAreKept() throws MarkupException {
        LegacyLine l = LegacyLine.parse("First &apart&r.\n\nSecond part.", S);
        assertEquals("First <1>part</1>.<2/>Second part.", l.source());
        assertEquals("最初の&a部分&r。\n\n次の部分。", l.rebuildFromOutput("最初の<1>部分</1>。<2/>次の部分。", true));
    }

    @Test
    void paragraphsCarryTheirStyleAndJoinAgain() {
        String line = "&aOne &lbold\\n\\n  Two&r three\n{a\\nb} \\\\n four\\n&bFive";
        LegacyLine.Paragraphs p = LegacyLine.paragraphs(line);
        assertEquals(List.of("&aOne &lbold", "&a&lTwo&r three", "{a\\nb} \\\\n four", "&bFive"), p.texts());
        assertEquals(List.of("\\n\\n  ", "\n", "\\n"), p.breaks());
        assertEquals("&aOne &lbold&r\\n\\n  &a&lTwo&r three\n{a\\nb} \\\\n four\\n&bFive", p.join(p.texts()));
        // a coloured run the translation moved to the end does not colour the next paragraph
        assertEquals("最初 &a太字&r\\n\\n  二\n三\\n四", p.join(List.of("最初 &a太字", "二", "三", "四")));
    }

    @Test
    void oneParagraphStaysAsItIs() {
        assertEquals(List.of("&aOne&r line"), LegacyLine.paragraphs("&aOne&r line").texts());
        assertEquals(List.of(""), LegacyLine.paragraphs("").texts());
        assertEquals(List.of("a", ""), LegacyLine.paragraphs("a\\n").texts());
    }
}

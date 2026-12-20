package dev.questquill.core.display;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wraps text the way Minecraft's StringSplitter does (a line ends at the break the finder
 * reports when a character overflows, a space at the break is dropped), with CJK characters 2
 * wide and the rest 1.
 */
class LineBreaksTest {

    private static float width(int cp) {
        return LineBreaks.isWide(cp) ? 2 : 1;
    }

    /** Minecraft 1.21.1 StringSplitter.LineBreakFinder, unchanged. */
    private static int vanillaBreak(String s, int start, float max) {
        float w = 0;
        boolean had = false;
        int lastSpace = -1;
        for (int i = start; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (cp == '\n') {
                return i;
            }
            if (cp == ' ') {
                lastSpace = i;
            }
            float f = width(cp);
            w += f;
            if (had && w > max) {
                return lastSpace != -1 ? lastSpace : i;
            }
            had |= f != 0;
            i += Character.charCount(cp);
        }
        return -1;
    }

    /** The same finder with the break chosen by {@link LineBreaks.Finder}. */
    private static int quillBreak(String s, int start, float max) {
        LineBreaks.Finder<Object> finder = new LineBreaks.Finder<>();
        float w = 0;
        boolean had = false;
        for (int i = start; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (cp == '\n') {
                return i;
            }
            finder.accept(i, cp, null);
            float f = width(cp);
            w += f;
            if (had && w > max) {
                return finder.breakAt() != -1 ? finder.breakAt() : i;
            }
            had |= f != 0;
            i += Character.charCount(cp);
        }
        return -1;
    }

    private interface Breaker {
        int find(String s, int start, float max);
    }

    private static List<String> wrap(String s, float max, Breaker breaker) {
        List<String> lines = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            int k = breaker.find(s, i, max);
            if (k == -1) {
                lines.add(s.substring(i));
                break;
            }
            lines.add(s.substring(i, k));
            char c = s.charAt(k);
            i = c == ' ' || c == '\n' ? k + 1 : k;
        }
        return lines;
    }

    private static List<String> wrap(String s, float max) {
        return wrap(s, max, LineBreaksTest::quillBreak);
    }

    @Test
    void textWithoutCjkWrapsExactlyAsBefore() {
        String[] texts = {
                "Place a Furnace next to your base and feed it coal or charcoal.",
                "Smelting raw iron gives you an Iron Ingot every ten seconds. (Really!)",
                "Une ligne en français, avec « guillemets » et des accents : éèà.",
                "noSpacesAtAllInThisVeryLongWordThatMustBeCut",
                "  leading spaces and  double  spaces\nand a newline",
        };
        for (String text : texts) {
            for (int max = 3; max <= 40; max++) {
                assertEquals(wrap(text, max, LineBreaksTest::vanillaBreak), wrap(text, max), text + " @" + max);
            }
        }
    }

    @Test
    void namesInJapaneseTextStayWhole() {
        String text = "鉄の原石を精錬すると Iron Ingot が手に入ります";
        for (int max = 12; max <= 40; max++) {
            for (String line : wrap(text, max)) {
                assertFalse(line.endsWith("Iron"), "split inside the name @" + max + ": " + wrap(text, max));
                assertFalse(line.startsWith("Ingot"), "split inside the name @" + max + ": " + wrap(text, max));
            }
        }
    }

    @Test
    void japaneseLinesAreFilledInsteadOfEndingAtTheLastSpace() {
        // vanilla ends the first line at the space before "Iron", leaving it half empty
        String text = "Iron Ingot が手に入ります。かまどの隣に置いてください。";
        List<String> vanilla = wrap(text, 20, LineBreaksTest::vanillaBreak);
        List<String> lines = wrap(text, 20);
        assertEquals("Iron Ingot", vanilla.get(0)); // half of the width
        assertEquals("Iron Ingot が手に入", lines.get(0));
        assertTrue(lines.size() <= vanilla.size(), lines + " vs " + vanilla);
    }

    @Test
    void punctuationAndSmallKanaDoNotStartALine() {
        // narrower than three characters there is no room to move a break
        for (int max = 6; max <= 30; max++) {
            for (String line : wrap("これはテストです。ちょっと待って、「かまど」を見てください。", max)) {
                int first = line.codePointAt(0);
                assertFalse(LineBreaks.noLineStart(first), "line starts with " + line + " @" + max);
            }
        }
    }

    @Test
    void openingBracketsDoNotEndALine() {
        for (int max = 6; max <= 30; max++) {
            List<String> lines = wrap("まず「かまど」と（作業台）を用意します", max);
            for (int i = 0; i < lines.size() - 1; i++) {
                String line = lines.get(i);
                assertFalse(LineBreaks.noLineEnd(line.codePointBefore(line.length())), lines + " @" + max);
            }
        }
    }

    @Test
    void aNameLongerThanTheLineIsSplitAtItsSpaceNotMidWord() {
        // nothing breakable before the name: 「 may not end a line
        List<String> lines = wrap("「Creosote Coated Charcoal」", 20);
        assertEquals("「Creosote Coated", lines.get(0));
        assertEquals("Charcoal」", lines.get(1));
    }

    @Test
    void pureJapaneseStillBreaksAtTheOverflowingCharacter() {
        assertEquals(List.of("あいうえお", "かきくけこ", "さしす"), wrap("あいうえおかきくけこさしす", 10));
        assertEquals(wrap("あいうえおかきくけこさしす", 10, LineBreaksTest::vanillaBreak),
                wrap("あいうえおかきくけこさしす", 10));
    }

    @Test
    void wideCharacters() {
        assertTrue(LineBreaks.isWide('あ'));
        assertTrue(LineBreaks.isWide('鉄'));
        assertTrue(LineBreaks.isWide('。'));
        assertTrue(LineBreaks.isWide('Ａ'));
        assertFalse(LineBreaks.isWide('A'));
        assertFalse(LineBreaks.isWide('한'));
        assertTrue(LineBreaks.isWordChar('A'));
        assertTrue(LineBreaks.isWordChar('é'));
        assertFalse(LineBreaks.isWordChar('鉄'));
    }
}

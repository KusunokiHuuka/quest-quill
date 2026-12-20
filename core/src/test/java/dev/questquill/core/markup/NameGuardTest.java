package dev.questquill.core.markup;

import dev.questquill.core.prompt.GlossaryEntry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameGuardTest {
    private static final List<GlossaryEntry> TERMS = List.of(
            new GlossaryEntry("Furnace", "かまど"),
            new GlossaryEntry("Bronze Furnace", "ブロンズかまど"));

    @Test
    void wrapsCapitalisedMentionsLongestFirst() {
        NameGuard g = NameGuard.wrap("Build a <1>Bronze Furnace</1>, then 2 Furnaces. Any furnace works.", TERMS, true,
                TagSyntax.ANGLE, 2);
        // the styled run holds exactly the name: its own tag is the name tag, nothing nested
        assertEquals("Build a <1>Bronze Furnace</1>, then 2 <2>Furnaces</2>. Any furnace works.", g.source());
        assertEquals(2, g.count());
        assertTrue(g.addsTags());
    }

    @Test
    void keepModeRestoresTheOriginalWhateverTheModelWrote() {
        NameGuard g = NameGuard.wrap("Smelt it in a Furnace.", TERMS, true, TagSyntax.ANGLE, 1);
        assertEquals(Optional.of("Furnaceで製錬します。"), g.restore("<1>炉</1>で製錬します。", true));
    }

    @Test
    void translateModeUsesTheOfficialName() {
        NameGuard g = NameGuard.wrap("Smelt it in a Furnace.", TERMS, false, TagSyntax.ANGLE, 1);
        assertEquals(Optional.of("かまどで製錬します。"), g.restore("<1>炉</1>で製錬します。", true));
        // full-width tags and a collapsed atom still count
        assertEquals(Optional.of("かまどで製錬します。"), g.restore("＜１＞炉＜／１＞で製錬します。", true));
        assertEquals(Optional.of("かまどで製錬します。"), g.restore("<1/>で製錬します。", true));
    }

    @Test
    void aStyledRunThatIsTheNameGetsTheNameKeepingItsTag() {
        // "The &aFurnace&r is ...": the model used to drop a nested tag here and write 炉
        NameGuard g = NameGuard.wrap("The <1>Furnace</1> is the most basic start.", TERMS, false, TagSyntax.ANGLE, 2);
        assertEquals("The <1>Furnace</1> is the most basic start.", g.source());
        assertEquals(1, g.count());
        assertTrue(!g.addsTags());
        assertEquals(Optional.of("<1>かまど</1>は最も基本的な出発点です。"), g.restore("<1>炉</1>は最も基本的な出発点です。", true));
        assertEquals(Optional.of("<1>かまど</1>は出発点"), g.restore("<1/>は出発点", true));
        // the line's tag lost: strict fails, lenient leaves it to the line's own rebuild
        assertTrue(g.restore("炉は出発点", true).isEmpty());
        assertEquals(Optional.of("炉は出発点"), g.restore("炉は出発点", false));
    }

    @Test
    void punctuationAroundTheNameInItsRunStays() {
        NameGuard g = NameGuard.wrap("<1>Furnace:</1> smelts.", TERMS, false, TagSyntax.ANGLE, 2);
        assertEquals("<1>Furnace:</1> smelts.", g.source());
        assertEquals(Optional.of("<1>かまど:</1>製錬する"), g.restore("<1>炉：</1>製錬する", true));
    }

    @Test
    void aNameInsideALongerStyledRunGetsItsOwnTag() {
        NameGuard g = NameGuard.wrap("<1>a Bronze Furnace</1>", TERMS, true, TagSyntax.ANGLE, 2);
        assertEquals("<1>a <2>Bronze Furnace</2></1>", g.source());
        assertEquals(Optional.of("<1>Bronze Furnace</1>を作る"), g.restore("<1><2>ブロンズ炉</2></1>を作る", true));
    }

    @Test
    void missingNameTagFailsStrictButNotLenient() {
        NameGuard g = NameGuard.wrap("Smelt it in a Furnace.", TERMS, true, TagSyntax.ANGLE, 1);
        assertTrue(g.restore("炉で製錬します。", true).isEmpty());
        assertEquals(Optional.of("炉で製錬します。"), g.restore("炉で製錬します。", false));
        assertEquals(Optional.of("炉で製錬します。"), g.restore("炉</1>で製錬します。", false));
    }

    @Test
    void swappedNestingNeverDeletesTheLineTags() {
        NameGuard g = NameGuard.wrap("<1>a Bronze Furnace</1>", TERMS, false, TagSyntax.ANGLE, 2);
        String swapped = "<2><1>ブロンズ炉</1></2>を作る";
        assertTrue(g.restore(swapped, true).isEmpty());
        // lenient: the name tag is dropped, the line's own tags and the model's words stay
        assertEquals(Optional.of("<1>ブロンズ炉</1>を作る"), g.restore(swapped, false));
    }

    @Test
    void possessiveStaysOutsideTheTag() {
        NameGuard g = NameGuard.wrap("The Furnace's fuel slot.", TERMS, true, TagSyntax.ANGLE, 1);
        assertEquals("The <1>Furnace</1>'s fuel slot.", g.source());
        assertEquals(Optional.of("Furnaceの燃料スロット"), g.restore("<1>炉</1>の燃料スロット", true));
    }

    @Test
    void pluralsMatchLikeTheGlossary() {
        List<GlossaryEntry> terms = List.of(new GlossaryEntry("Battery", "バッテリー"), new GlossaryEntry("Box", "箱"));
        NameGuard g = NameGuard.wrap("Craft 4 Batteries, a Battery and 2 Boxes.", terms, true, TagSyntax.ANGLE, 1);
        assertEquals("Craft 4 <1>Batteries</1>, a <2>Battery</2> and 2 <3>Boxes</3>.", g.source());
    }

    @Test
    void nothingToWrap() {
        NameGuard g = NameGuard.wrap("Nothing here.", TERMS, true, TagSyntax.ANGLE, 1);
        assertEquals("Nothing here.", g.source());
        assertEquals(Optional.of("x"), g.restore("x", true));
    }
}

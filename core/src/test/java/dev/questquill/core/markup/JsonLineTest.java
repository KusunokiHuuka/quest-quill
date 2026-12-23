package dev.questquill.core.markup;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonLineTest {
    private static final TagSyntax S = TagSyntax.ANGLE;

    /** Same rendering: equal flattened runs. */
    static void assertSameRendering(String expected, String actual) {
        assertEquals(JsonLine.mergeRuns(JsonLine.flatten(JsonParser.parseString(expected))),
                JsonLine.mergeRuns(JsonLine.flatten(JsonParser.parseString(actual))),
                () -> "expected " + expected + "\n but got " + actual);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[\"The \", {\"text\": \"Fusion Reactor\", \"color\": \"green\"}, \" fuses \", {\"text\": \"deuterium\", \"hoverEvent\": {\"contents\": {\"translate\": \"block.x.deuterium\"}, \"action\": \"show_text\"}, \"clickEvent\": {\"action\": \"open_url\", \"value\": \"recipe:id=x:deuterium&type=fluid\"}}, \".\"]",
            "[\"\", {\"text\": \"See the \", \"color\": \"gray\", \"italic\": true}, {\"text\": \"guide page\", \"color\": \"aqua\", \"underlined\": true, \"italic\": true, \"clickEvent\": {\"action\": \"open_url\", \"value\": \"docs:x\"}}, {\"text\": \" for details.\", \"color\": \"gray\", \"italic\": true}]",
            "{\"text\": \"Root \", \"color\": \"red\", \"extra\": [\"inherits red \", {\"text\": \"and bold\", \"bold\": true}]}",
            "[{\"text\": \"Parent \", \"color\": \"blue\"}, \"child inherits blue\", {\"text\": \" own\", \"color\": \"gold\"}]",
            "[\"Press \", {\"keybind\": \"key.jump\", \"color\": \"yellow\"}, \" to jump over \", {\"translate\": \"block.minecraft.stone\"}]",
            "{\"text\": \"Single styled run\", \"color\": \"green\"}",
            "[\"Just plain text in JSON\"]",
    })
    void identityRoundTripRendersTheSame(String line) throws MarkupException {
        JsonLine l = JsonLine.parse(JsonParser.parseString(line), S);
        assertSameRendering(line, l.rebuildFromOutput(l.source(), true));
    }

    @Test
    void wholeLineIsOneSentenceWithTags() {
        JsonLine l = JsonLine.parse(JsonParser.parseString(
                "[\"See \", {\"text\": \"GuideMe\", \"clickEvent\": {\"action\": \"open_url\", \"value\": \"docs:x\"}}, \" for the build.\"]"), S);
        assertEquals("See <1>GuideMe</1> for the build.", l.source());
    }

    @Test
    void reorderedTranslationKeepsClickEvents() throws MarkupException {
        String src = "[\"See \", {\"text\": \"GuideMe\", \"color\": \"aqua\", \"clickEvent\": {\"action\": \"open_url\", \"value\": \"docs:x\"}}, \" for the build.\"]";
        JsonLine l = JsonLine.parse(JsonParser.parseString(src), S);
        String out = l.rebuildFromOutput("組み立て方は<1>GuideMe</1>を参照", true);
        assertSameRendering("[\"組み立て方は\", {\"text\": \"GuideMe\", \"color\": \"aqua\", \"clickEvent\": {\"action\": \"open_url\", \"value\": \"docs:x\"}}, \"を参照\"]", out);
        assertTrue(out.startsWith("[\"\""));
    }

    @Test
    void dominantStyleBecomesTheUntaggedBase() throws MarkupException {
        String src = "[\"\", {\"text\": \"The build is shown in the \", \"color\": \"gray\", \"italic\": true},"
                + " {\"text\": \"NuclearCraft guide\", \"color\": \"aqua\", \"italic\": true, \"clickEvent\": {\"action\": \"open_url\", \"value\": \"docs:nc\"}},"
                + " {\"text\": \".\", \"color\": \"gray\", \"italic\": true}]";
        JsonLine l = JsonLine.parse(JsonParser.parseString(src), S);
        assertEquals("The build is shown in the <1>NuclearCraft guide</1>.", l.source());
        assertSameRendering("[\"\", {\"text\": \"組み立ては\", \"color\": \"gray\", \"italic\": true},"
                        + " {\"text\": \"NuclearCraftガイド\", \"color\": \"aqua\", \"italic\": true, \"clickEvent\": {\"action\": \"open_url\", \"value\": \"docs:nc\"}},"
                        + " {\"text\": \"で確認できます。\", \"color\": \"gray\", \"italic\": true}]",
                l.rebuildFromOutput("組み立ては<1>NuclearCraftガイド</1>で確認できます。", true));
        // Stripped output keeps the base style instead of turning plain.
        assertSameRendering("{\"text\": \"全部\", \"color\": \"gray\", \"italic\": true}", l.rebuildStrippedFromOutput("全部"));
    }

    @Test
    void atomsKeepTheirStyle() throws MarkupException {
        JsonLine l = JsonLine.parse(JsonParser.parseString(
                "[\"Press \", {\"keybind\": \"key.jump\", \"color\": \"yellow\"}, \" now\"]"), S);
        assertEquals("Press <1/> now", l.source());
        assertSameRendering("[\"\", {\"keybind\": \"key.jump\", \"color\": \"yellow\"}, \"を押す\"]",
                l.rebuildFromOutput("<1/>を押す", true));
    }

    @Test
    void outputIsNotHtmlEscaped() throws MarkupException {
        JsonLine l = JsonLine.parse(JsonParser.parseString("[\"a\", {\"text\": \"b\", \"color\": \"red\"}]"), S);
        String out = l.rebuildFromOutput("<x> & <1>y</1>", true);
        assertTrue(out.contains("<x> & "), out);
    }

    @Test
    void lineBreaksAreKept() throws MarkupException {
        JsonLine l = JsonLine.parse(JsonParser.parseString("[\"First part.\\n\\nSecond part.\"]"), S);
        assertEquals("First part.<1/>Second part.", l.source());
        assertSameRendering("[\"最初。\\n\\n次。\"]", l.rebuildFromOutput("最初。<1/>次。", true));
    }
}

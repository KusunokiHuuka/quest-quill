package dev.ftbqtranslate.core.glossary;

import dev.ftbqtranslate.core.prompt.GlossaryEntry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlossaryIndexTest {
    private static final Map<String, String> EN = Map.of(
            "block.mi.fusion_reactor", "Fusion Reactor",
            "block.mi.fusion_chamber", "Fusion Chamber",
            "item.mi.reactor_core", "Reactor",
            "block.minecraft.light", "Light",
            "item.mod.untranslated", "Widget",
            "item.mod.thing.tooltip", "Very useful thing",
            "gui.mod.button", "Fusion Reactor",
            "item.mod.copper_ingot", "Copper Ingot",
            "item.minecraft.copper_ingot", "Copper Ingot");
    private static final Map<String, String> JA = Map.of(
            "block.mi.fusion_reactor", "核融合炉",
            "block.mi.fusion_chamber", "核融合チャンバー",
            "item.mi.reactor_core", "リアクター",
            "block.minecraft.light", "ライト",
            "item.mod.untranslated", "Widget",
            "item.mod.thing.tooltip", "とても便利",
            "gui.mod.button", "ボタン",
            "item.mod.copper_ingot", "銅のインゴット",
            "item.minecraft.copper_ingot", "銅インゴット");

    private final GlossaryIndex index = GlossaryIndex.build(EN, JA, GlossaryIndex::isNameKey, "ja");

    @Test
    void buildsOnlyUsableNameEntries() {
        // fusion reactor, fusion chamber, reactor, light, copper ingot
        assertEquals(5, index.size());
    }

    @Test
    void longestMatchWins() {
        assertEquals(List.of(new GlossaryEntry("Fusion Reactor", "核融合炉")),
                index.match("Build the Fusion Reactor first.", 16));
    }

    @Test
    void pluralsAndPossessivesMatch() {
        List<GlossaryEntry> m = index.match("It needs 40 Fusion Chambers and the Fusion Reactor's hatches.", 16);
        assertEquals(List.of(new GlossaryEntry("Fusion Chamber", "核融合チャンバー"), new GlossaryEntry("Fusion Reactor", "核融合炉")), m);
    }

    @Test
    void singleWordsNeedCapitalisationAndNotFirstPosition() {
        assertTrue(index.match("Light the way.", 16).isEmpty());
        assertTrue(index.match("a light source", 16).isEmpty());
        assertEquals(List.of(new GlossaryEntry("Light", "ライト")), index.match("Place a Light block.", 16));
        assertEquals(List.of(new GlossaryEntry("Light", "ライト")), index.match("Light", 16), "a title that is just the term");
        assertTrue(index.match("Read about Light Engineering here.", 16).isEmpty(), "part of a longer name");
    }

    @Test
    void vanillaWinsTies() {
        assertEquals(List.of(new GlossaryEntry("Copper Ingot", "銅インゴット")), index.match("Smelt copper ingots.", 16));
    }

    @Test
    void respectsLimit() {
        assertEquals(1, index.match("A Fusion Reactor and a Fusion Chamber.", 1).size());
        assertFalse(index.match("A Fusion Reactor and a Fusion Chamber.", 2).isEmpty());
    }

    @Test
    void identityKeepsNamesIncludingUntranslatedOnes() {
        GlossaryIndex id = GlossaryIndex.buildIdentity(EN, GlossaryIndex::isNameKey);
        // fusion reactor, fusion chamber, reactor, light, widget, copper ingot (no tooltip, no gui key)
        assertEquals(6, id.size());
        assertEquals(List.of(new GlossaryEntry("Fusion Reactor", "Fusion Reactor"), new GlossaryEntry("Copper Ingot", "Copper Ingot")),
                id.match("Feed the Fusion Reactor with copper ingots.", 16));
    }

    @Test
    void latinTargetsKeepAsciiNamesButNonLatinTargetsDropUntranslatedOnes() {
        Map<String, String> en = Map.of("block.x.iron_block", "Block of Iron", "item.x.anvil", "Anvil",
                "item.x.widget", "Widget");
        Map<String, String> fr = Map.of("block.x.iron_block", "Bloc de fer", "item.x.anvil", "Enclume",
                "item.x.widget", "Widget");
        GlossaryIndex french = GlossaryIndex.build(en, fr, GlossaryIndex::isNameKey, "fr");
        assertEquals(2, french.size()); // the untranslated "Widget" is out
        Map<String, String> ko = Map.of("block.x.iron_block", "철 블록", "item.x.anvil", "Anvil",
                "item.x.widget", "위젯");
        GlossaryIndex korean = GlossaryIndex.build(en, ko, GlossaryIndex::isNameKey, "ko");
        assertEquals(2, korean.size()); // "Anvil" left in English in the Korean file is out
        Map<String, String> ja = Map.of("block.x.iron_block", "鉄ブロック", "item.x.anvil", "金床",
                "item.x.widget", "Widget");
        assertEquals(2, GlossaryIndex.build(en, ja, GlossaryIndex::isNameKey, "ja").size()); // kanji-only 金床 stays
    }
}

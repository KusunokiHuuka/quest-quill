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

    private final GlossaryIndex index = GlossaryIndex.build(EN, JA, GlossaryIndex::isNameKey);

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
}

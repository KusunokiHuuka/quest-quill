package dev.questquill.core.markup;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CjkSpacesTest {

    private static String drop(String s) {
        return CjkSpaces.drop(s, TagSyntax.ANGLE, List.of());
    }

    @Test
    void betweenJapaneseWords() {
        assertEquals("ウランは電気溶鉱炉金属です。", drop("ウランは電気 溶鉱炉 金属です。"));
        assertEquals("&aアイテムゴミ箱&rは", drop("&aアイテム ゴミ箱&rは"));
        assertEquals("电高炉金属", drop("电 高炉  金属"));
    }

    @Test
    void throughTags() {
        assertEquals("電気<1>溶鉱炉</1>金属", drop("電気 <1>溶鉱炉</1> 金属"));
        assertEquals("<1>電気</1><2>溶鉱炉</2>", drop("<1>電気</1> <2>溶鉱炉</2>"));
        assertEquals("電気[1]溶鉱炉[/1]", CjkSpaces.drop("電気 [1]溶鉱炉[/1]", TagSyntax.SQUARE, List.of()));
    }

    @Test
    void nextToLatinDigitsOrFullWidthSpacesTheyStay() {
        for (String kept : List.of("ME ドライブを 2 個入れる", "Iron Ingot を", "鉄を <1>Iron Ingot</1> に",
                "第一章　 はじめに", "Hello world", "電気 ", " 電気")) {
            assertEquals(kept, drop(kept));
        }
    }

    @Test
    void keptSpansAreLeftAlone() {
        String s = "ゴミ 箱 に捨てる";
        assertEquals("ゴミ 箱に捨てる", CjkSpaces.drop(s, TagSyntax.ANGLE, List.<int[]>of(new int[]{0, 4})));
    }
}

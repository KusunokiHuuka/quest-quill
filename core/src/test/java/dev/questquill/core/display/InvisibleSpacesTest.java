package dev.questquill.core.display;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class InvisibleSpacesTest {

    @Test
    void dropsThemInsideAWord() {
        // as in Project Infinity's ja_jp.json
        assertEquals("(Extended Crafting: Expanded Reforked) に至るまで",
                InvisibleSpaces.drop("(Extended Crafting: E\u200B\u200Bxpanded Reforked) に至るまで"));
        assertEquals("&9スピード コア&7 を使用します。", InvisibleSpaces.drop("\uFEFF&9スピード コア&7 を使用\u2060します。\u200B"));
        assertEquals("", InvisibleSpaces.drop("\u200B"));
    }

    @Test
    void keepsEverythingElse() {
        // ordinary, no-break and full-width spaces, joiners
        String text = "a b\u00A0c\u3000d می\u200Cخواهم क्\u200Dष";
        assertSame(text, InvisibleSpaces.drop(text));
        assertSame("", InvisibleSpaces.drop(""));
    }

    @Test
    void everyLine() {
        assertEquals(List.of("使用します", "", "b"), InvisibleSpaces.drop(List.of("使用\u200B\u200Bします", "", "b")));
    }
}

package dev.ftbqtranslate.core.display;

import org.junit.jupiter.api.Test;

import static dev.ftbqtranslate.core.display.DisplayState.DEFAULT;
import static dev.ftbqtranslate.core.display.DisplayState.ORIGINAL;
import static dev.ftbqtranslate.core.display.DisplayState.TRANSLATED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DisplayStateTest {

    @Test
    void defaultFollowsTheSetting() {
        assertTrue(DEFAULT.showsTranslation(true));
        assertFalse(DEFAULT.showsTranslation(false));
        assertTrue(TRANSLATED.showsTranslation(false));
        assertFalse(ORIGINAL.showsTranslation(true));
    }

    @Test
    void autoShowOn_cachedQuestTogglesToOriginalAndBack() {
        DisplayState.KeyAction a = DEFAULT.onKey(true, false);
        assertEquals(new DisplayState.KeyAction(ORIGINAL, false), a);
        assertEquals(new DisplayState.KeyAction(TRANSLATED, false), a.next().onKey(true, false));
    }

    @Test
    void autoShowOn_missingTextIsTranslatedFirst() {
        assertEquals(new DisplayState.KeyAction(TRANSLATED, true), DEFAULT.onKey(true, true));
        // translated but a line is still missing (e.g. the server was down): translate again
        assertEquals(new DisplayState.KeyAction(TRANSLATED, true), TRANSLATED.onKey(true, true));
    }

    @Test
    void autoShowOff_firstPressShowsTheTranslation() {
        assertEquals(new DisplayState.KeyAction(TRANSLATED, false), DEFAULT.onKey(false, false));
        assertEquals(new DisplayState.KeyAction(TRANSLATED, true), DEFAULT.onKey(false, true));
        assertEquals(new DisplayState.KeyAction(ORIGINAL, false), TRANSLATED.onKey(false, false));
    }

    @Test
    void originalWithMissingTextTranslates() {
        assertEquals(new DisplayState.KeyAction(TRANSLATED, true), ORIGINAL.onKey(true, true));
    }
}

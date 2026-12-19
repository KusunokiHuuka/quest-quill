package dev.ftbqtranslate.core.prompt;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanguagesTest {

    @Test
    void the53ModelLanguages() {
        assertEquals(53, Languages.count());
        for (String c : List.of("ja", "en", "zh-hans", "zh-hant", "ko", "fr", "de", "ru", "ar", "hi", "th", "vi", "my", "tl")) {
            assertTrue(Languages.isSupported(c), c);
        }
        // the model answers these in another language: refused
        for (String c : List.of("pt", "tr", "uk", "sv", "cs", "fi", "el", "ro", "da", "nb", "no", "lol")) {
            assertFalse(Languages.isSupported(c), c);
        }
    }

    @Test
    void minecraftLocalesMapToModelCodes() {
        assertEquals("zh-hans", LanguageCodes.fromMinecraft("zh_cn"));
        assertEquals("zh-hant", LanguageCodes.fromMinecraft("zh_tw"));
        assertEquals("tl", LanguageCodes.fromMinecraft("fil_ph"));
        assertEquals("tl", LanguageCodes.fromMinecraft("tl_ph"));
        assertEquals("sr", LanguageCodes.fromMinecraft("sr_sp"));
        assertEquals("pt", LanguageCodes.fromMinecraft("pt_br"));
        assertTrue(Languages.isSupported(LanguageCodes.fromMinecraft("hi_in")));
        assertFalse(Languages.isSupported(LanguageCodes.fromMinecraft("pt_br")));
    }

    @Test
    void alreadyInTarget() {
        assertTrue(Languages.alreadyIn("既に日本語の行", "en", "ja"));
        assertFalse(Languages.alreadyIn("RFを生成する", "en", "ja")); // has English letters: translate
        assertFalse(Languages.alreadyIn("这是中文", "en", "ja")); // Chinese, not Japanese
        assertTrue(Languages.alreadyIn("这是中文", "en", "zh-hans"));
        assertTrue(Languages.alreadyIn("日本語です", "zh-hans", "ja"));
        assertTrue(Languages.alreadyIn("Iron Ingot", "ja", "en"));
        assertFalse(Languages.alreadyIn("Déjà en français", "en", "fr")); // same script: cannot tell
        assertTrue(Languages.alreadyIn("Уже по-русски", "en", "ru"));
        assertFalse(Languages.alreadyIn("Уже по-русски", "en", "ko"));
    }

    @Test
    void spacingAndBudget() {
        assertTrue(Languages.noSpaces("ja"));
        assertTrue(Languages.noSpaces("th"));
        assertFalse(Languages.noSpaces("ko"));
        assertEquals(1.0, Languages.tokensPerChar("ja"));
        assertTrue(Languages.tokensPerChar("my") > 8);
        assertEquals(1.0, Languages.tokensPerChar("unknown"));
        assertEquals(1024, Languages.contextPerSlot("ja"));
        assertEquals(1024, Languages.contextPerSlot("fr"));
        assertEquals(2048, Languages.contextPerSlot("ko"));
        assertEquals(4096, Languages.contextPerSlot("hi"));
        assertEquals(8192, Languages.contextPerSlot("my"));
    }
}

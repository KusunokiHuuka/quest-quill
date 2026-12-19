package dev.ftbqtranslate.core;

import dev.ftbqtranslate.core.markup.TagSyntax;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class TranslatorSettingsTest {

    @Test
    void fingerprintIgnoresGlossaryLimitButNotKeepNames() {
        TranslatorSettings base = new TranslatorSettings("m", "en", "ja", "polite", TagSyntax.ANGLE, 0, false);
        TranslatorSettings glossary = new TranslatorSettings("m", "en", "ja", "polite", TagSyntax.ANGLE, 16, false);
        TranslatorSettings keep = new TranslatorSettings("m", "en", "ja", "polite", TagSyntax.ANGLE, 16, true);
        assertEquals(base.fingerprint(), glossary.fingerprint());
        assertNotEquals(base.fingerprint(), keep.fingerprint());
    }

    @Test
    void existingFingerprintUnchanged() {
        // caches written before keepNames existed must stay valid
        assertEquals("v1|m|en>ja|polite|ANGLE",
                new TranslatorSettings("m", "en", "ja", "polite", TagSyntax.ANGLE, 16, false).fingerprint());
    }
}

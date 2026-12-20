package dev.questquill.core;

import dev.questquill.core.markup.TagSyntax;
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
    void translatingModNamesChangesTheFingerprintOnlyWhenOn() {
        TranslatorSettings kept = new TranslatorSettings("m", "en", "ja", "polite", TagSyntax.ANGLE, 16, false, false);
        TranslatorSettings translated = new TranslatorSettings("m", "en", "ja", "polite", TagSyntax.ANGLE, 16, false, true);
        assertEquals("v4|m|en>ja|polite|ANGLE", kept.fingerprint());
        assertEquals("v4|m|en>ja|polite|ANGLE|modNames", translated.fingerprint());
    }

    @Test
    void fingerprintFormat() {
        assertEquals("v4|m|en>ja|polite|ANGLE",
                new TranslatorSettings("m", "en", "ja", "polite", TagSyntax.ANGLE, 16, false).fingerprint());
    }
}

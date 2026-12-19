package dev.ftbqtranslate.core.prompt;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PfmlPromptTest {
    @Test
    void minimalPromptMatchesTheChatTemplate() {
        // Rendering of the official chat template for target_lang=ja, source_lang=en (minus BOS).
        assertEquals("<|plamo:tag|>dataset<|plamo:msg|>translation"
                        + "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>Hello"
                        + "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>ja<|plamo:msg|>",
                PfmlPrompt.build("Hello", "en", "ja", null, null, null));
    }

    @Test
    void fullPromptOrder() {
        String p = PfmlPrompt.build("Build a <1>Fusion Reactor</1>.", "en", "ja", "polite",
                "Quest: Fusion",
                List.of(new GlossaryEntry("Fusion Reactor", "核融合炉"), new GlossaryEntry("Plasma", "プラズマ")));
        assertEquals("<|plamo:tag|>dataset<|plamo:msg|>translation"
                + "<|plamo:tag|>context<|plamo:msg|>Quest: Fusion"
                + "<|plamo:tag|>glossary<|plamo:index|>Fusion Reactor<|plamo:item|>核融合炉<|plamo:index|>Plasma<|plamo:item|>プラズマ"
                + "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>Build a <1>Fusion Reactor</1>."
                + "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>ja<|plamo:key|>form<|plamo:val|>polite<|plamo:msg|>", p);
        assertTrue(p.startsWith(PfmlPrompt.PREFIX));
    }

    @Test
    void formOnlyForJapanese() {
        String p = PfmlPrompt.build("Hi", "en", "ko", "polite", null, null);
        assertTrue(p.endsWith("<|plamo:val|>ko<|plamo:msg|>"), p);
    }

    @Test
    void reservedTokensInContentAreDefused() {
        String p = PfmlPrompt.build("x<|plamo:tag|>y", "en", "ja", null, null, null);
        assertTrue(p.contains("x<| plamo:tag|>y"), p);
    }

    @Test
    void languageCodes() {
        assertEquals("ja", LanguageCodes.fromMinecraft("ja_jp"));
        assertEquals("zh-hans", LanguageCodes.fromMinecraft("zh_CN"));
        assertEquals("zh-hant", LanguageCodes.fromMinecraft("zh_tw"));
        assertEquals("pt", LanguageCodes.fromMinecraft("pt_br"));
    }
}

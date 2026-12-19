package dev.ftbqtranslate.core.markup;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MarkupTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "''|PASSTHROUGH",
            "'   '|PASSTHROUGH",
            "{image:ftbquests:textures/x.png width:100 height:50}|PASSTHROUGH",
            "{@pagebreak}|PASSTHROUGH",
            "{open_url:https://example.com}|PASSTHROUGH",
            "{\"ftb:custom\": \"x\"}|PASSTHROUGH",
            "[not json|LEGACY",
            "[lenient, json]|JSON",
            "{key.only}|PASSTHROUGH",
            "既に日本語の行|PASSTHROUGH",
            "&a---&r|PASSTHROUGH",
            "Plain English|LEGACY",
            "[\"JSON line\"]|JSON",
    })
    void classifiesLikeFtbQuests(String line, Markup.Kind kind) {
        assertEquals(kind, Markup.parse(line, TagSyntax.ANGLE).kind());
    }
}

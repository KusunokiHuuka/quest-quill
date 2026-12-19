package dev.ftbqtranslate.core;

import dev.ftbqtranslate.core.cache.TranslationCache;
import dev.ftbqtranslate.core.glossary.GlossaryIndex;
import dev.ftbqtranslate.core.schedule.TranslationScheduler;
import dev.ftbqtranslate.core.schedule.TranslationScheduler.Priority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuestTextTranslatorTest {
    @TempDir
    Path dir;

    @Test
    void translatesEachLineKeepingStructure() throws Exception {
        FakeBackend b = new FakeBackend(s -> "訳:" + s);
        try (TranslationScheduler s = new TranslationScheduler(2);
             TranslationCache c = TranslationCache.open(dir.resolve("ja.jsonl"))) {
            QuestTextTranslator q = new QuestTextTranslator(
                    new LineTranslator(b, s, c, GlossaryIndex::empty, TranslatorSettings.defaults("m")));
            List<String> src = List.of("First line.", "", "{image:x:y.png}", "Second line.");
            assertTrue(q.cachedLines(src).isEmpty());
            List<String> out = q.translateLines(src, "Quest", Priority.INTERACTIVE, null, false).get(5, TimeUnit.SECONDS);
            assertEquals(List.of("訳:First line.", "", "{image:x:y.png}", "訳:Second line."), out);
            assertEquals(out, q.cachedLines(src).orElseThrow());
            assertEquals(2, b.calls());
        }
    }

    @Test
    void contextHasTitleAndNeighbours() {
        List<String> plain = List.of("a", "", "b", "c", "d", "e");
        assertEquals("T\nb\nd", QuestTextTranslator.contextFor(plain, 3, "T"));
        assertEquals("a\nc", QuestTextTranslator.contextFor(plain, 2, null));
        assertNull(QuestTextTranslator.contextFor(List.of("only"), 0, " "));
    }
}

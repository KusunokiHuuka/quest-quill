package dev.ftbqtranslate.core;

import dev.ftbqtranslate.core.LineTranslator.Outcome;
import dev.ftbqtranslate.core.LineTranslator.Result;
import dev.ftbqtranslate.core.cache.TranslationCache;
import dev.ftbqtranslate.core.glossary.GlossaryIndex;
import dev.ftbqtranslate.core.markup.TagSyntax;
import dev.ftbqtranslate.core.schedule.TranslationScheduler;
import dev.ftbqtranslate.core.schedule.TranslationScheduler.Priority;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LineTranslatorTest {
    @TempDir
    Path dir;

    private TranslationScheduler scheduler;
    private TranslationCache cache;

    private LineTranslator translator(FakeBackend backend) throws Exception {
        return translator(backend, GlossaryIndex.empty());
    }

    private LineTranslator translator(FakeBackend backend, GlossaryIndex glossary) throws Exception {
        return translator(backend, glossary, TranslatorSettings.defaults("test-model"));
    }

    private LineTranslator translator(FakeBackend backend, String source, String target) throws Exception {
        return translator(backend, GlossaryIndex.empty(),
                new TranslatorSettings("test-model", source, target, null, TagSyntax.ANGLE, 0, false));
    }

    private LineTranslator translator(FakeBackend backend, GlossaryIndex glossary, TranslatorSettings settings) throws Exception {
        scheduler = new TranslationScheduler(2);
        cache = TranslationCache.open(dir.resolve("cache.jsonl"));
        return new LineTranslator(backend, scheduler, cache, () -> glossary, settings);
    }

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.close();
        }
        if (cache != null) {
            cache.close();
        }
    }

    private static Result run(LineTranslator t, String line) throws Exception {
        return run(t, line, false);
    }

    private static Result run(LineTranslator t, String line, boolean force) throws Exception {
        return t.translate(line, "ctx", Priority.INTERACTIVE, null, force).get(5, TimeUnit.SECONDS);
    }

    @Test
    void translatesAndCaches() throws Exception {
        FakeBackend b = new FakeBackend(s -> s.replace("<1>iron</1>", "<1>鉄</1>").replace("Smelt ", "").replace(".", "を製錬する。"));
        LineTranslator t = translator(b);
        Result r = run(t, "Smelt &airon&r.");
        assertEquals(new Result("&a鉄&rを製錬する。", Outcome.TRANSLATED), r);
        assertEquals(new Result("&a鉄&rを製錬する。", Outcome.CACHED), run(t, "Smelt &airon&r."));
        assertEquals(1, b.calls());
        assertEquals("&a鉄&rを製錬する。", t.cached("Smelt &airon&r.").orElseThrow());
    }

    @Test
    void forceRetranslatesAndOverwrites() throws Exception {
        FakeBackend b = new FakeBackend(s -> "一回目", s -> "二回目");
        LineTranslator t = translator(b);
        assertEquals("一回目", run(t, "Hello").text());
        assertEquals("二回目", run(t, "Hello", true).text());
        assertEquals("二回目", t.cached("Hello").orElseThrow());
    }

    @Test
    void passthroughNeverCallsTheModel() throws Exception {
        FakeBackend b = FakeBackend.identity();
        LineTranslator t = translator(b);
        for (String line : List.of("", "{@pagebreak}", "{image:x:y.png}", "日本語の行")) {
            assertEquals(Outcome.PASSTHROUGH, run(t, line).outcome());
            assertEquals(line, t.cached(line).orElseThrow());
        }
        assertEquals(0, b.calls());
    }

    @Test
    void brokenTagsRetryThenStrip() throws Exception {
        FakeBackend b = new FakeBackend(
                s -> "<1>鉄",                 // unclosed
                s -> "<1>鉄<1>",              // still broken
                s -> "鉄を<3/>に変える");      // stripped pass, atom kept
        LineTranslator t = translator(b);
        Result r = run(t, "Turn &airon&r and &bgold&r into {x}");
        assertEquals(new Result("鉄を{x}に変える", Outcome.STRIPPED), r);
        assertEquals(3, b.calls());
        assertEquals(0.3, b.options.get(1).temperature());
        assertEquals("Turn iron and gold into <3/>", FakeBackend.inputOf(b.prompts.get(2)));
        assertTrue(t.cached("Turn &airon&r and &bgold&r into {x}").isPresent(), "stripped results are cached");
    }

    @Test
    void retryAcceptsDroppedStyledTag() throws Exception {
        FakeBackend b = new FakeBackend(s -> "鉄と金", s -> "鉄と<2>金</2>");
        LineTranslator t = translator(b);
        assertEquals(new Result("鉄と&b金&r", Outcome.TRANSLATED), run(t, "&airon&r and &bgold&r"));
    }

    @Test
    void totalFailureKeepsOriginalAndIsNotCached() throws Exception {
        FakeBackend b = new FakeBackend(s -> "");
        LineTranslator t = translator(b);
        assertEquals(new Result("Turn &airon&r now", Outcome.ORIGINAL), run(t, "Turn &airon&r now"));
        assertFalse(t.cached("Turn &airon&r now").isPresent());
    }

    @Test
    void runawayOutputIsRejected() throws Exception {
        FakeBackend b = new FakeBackend(s -> "あ".repeat(500), s -> "短い");
        LineTranslator t = translator(b);
        assertEquals("短い", run(t, "Short").text());
    }

    @Test
    void multilineOutputIsJoined() throws Exception {
        FakeBackend b = new FakeBackend(s -> "一行目\n二行目<|plamo:tag|>garbage");
        LineTranslator t = translator(b);
        assertEquals("一行目二行目", run(t, "Line").text());
    }

    @Test
    void backendFailurePropagates() throws Exception {
        LineTranslator t = translator(FakeBackend.identity().down());
        ExecutionException e = assertThrows(ExecutionException.class, () -> run(t, "Hello"));
        assertEquals("down", e.getCause().getMessage());
    }

    @Test
    void glossaryAndContextGoIntoThePrompt() throws Exception {
        GlossaryIndex g = GlossaryIndex.build(Map.of("block.x.reactor", "Fusion Reactor"), Map.of("block.x.reactor", "核融合炉"),
                GlossaryIndex::isNameKey, "ja");
        FakeBackend b = FakeBackend.identity();
        LineTranslator t = translator(b, g);
        run(t, "Build a Fusion Reactor.");
        String p = b.prompts.get(0);
        assertTrue(p.contains("<|plamo:tag|>context<|plamo:msg|>ctx"), p);
        assertTrue(p.contains("<|plamo:index|>Fusion Reactor<|plamo:item|>核融合炉"), p);
        assertTrue(p.endsWith("<|plamo:key|>form<|plamo:val|>polite<|plamo:msg|>"), p);
    }

    @Test
    void concurrentRequestsForTheSameLineShareOneCall() throws Exception {
        FakeBackend b = FakeBackend.identity();
        LineTranslator t = translator(b);
        var f1 = t.translate("Same line", null, Priority.BATCH, null, false);
        var f2 = t.translate("Same line", null, Priority.BATCH, null, false);
        f1.get(5, TimeUnit.SECONDS);
        f2.get(5, TimeUnit.SECONDS);
        assertEquals(1, b.calls());
    }

    @Test
    void lineAlreadyInTheTargetScriptIsPassedThroughForEveryTarget() throws Exception {
        Map<String, String> lines = Map.of(
                "ko", "이미 한국어로 된 줄",
                "ru", "Уже по-русски",
                "th", "ภาษาไทยอยู่แล้ว",
                "ar", "مكتوب بالعربية",
                "hi", "पहले से हिंदी में",
                "zh-hans", "已经是中文了");
        for (var e : lines.entrySet()) {
            FakeBackend b = FakeBackend.identity();
            LineTranslator t = translator(b, "en", e.getKey());
            assertEquals(Outcome.PASSTHROUGH, run(t, e.getValue()).outcome(), e.getKey());
            assertEquals(Outcome.TRANSLATED, run(t, "An English line").outcome(), e.getKey());
            assertEquals(1, b.calls(), e.getKey());
            tearDown();
        }
    }

    @Test
    void latinTargetsCannotTellAndTranslate() throws Exception {
        FakeBackend b = new FakeBackend(s -> "Une ligne");
        LineTranslator t = translator(b, "en", "fr");
        assertEquals(Outcome.TRANSLATED, run(t, "Une ligne déjà en français").outcome());
    }

    @Test
    void lineNotInTheSourceLanguageIsSentWithoutSourceLang() throws Exception {
        FakeBackend b = new FakeBackend(s -> "translated");
        LineTranslator t = translator(b, "en", "ja");
        run(t, "这是中文"); // Chinese in an English quest file, target Japanese: not Japanese, so translated
        run(t, "Plain English");
        assertFalse(b.prompts.get(0).contains("input<|plamo:key|>lang"), b.prompts.get(0));
        assertTrue(b.prompts.get(1).contains("input<|plamo:key|>lang<|plamo:val|>en"), b.prompts.get(1));
    }

    @Test
    void tokenBudgetFollowsTheTargetLanguage() throws Exception {
        String line = "x".repeat(100);
        FakeBackend ja = new FakeBackend(s -> "訳");
        run(translator(ja, "en", "ja"), line);
        tearDown();
        FakeBackend my = new FakeBackend(s -> "ဘာသာပြန်");
        run(translator(my, "en", "my"), line);
        assertEquals(132, ja.options.get(0).maxTokens());
        assertEquals(882, my.options.get(0).maxTokens());
    }

    @Test
    void cutOffOutputIsNeverCached() throws Exception {
        FakeBackend b = FakeBackend.truncating();
        LineTranslator t = translator(b);
        Result r = run(t, "Smelt &airon&r.");
        assertEquals(Outcome.ORIGINAL, r.outcome());
        assertTrue(t.cached("Smelt &airon&r.").isEmpty());
    }

    @Test
    void itemNamesComeOutExactlyInBothModes() throws Exception {
        GlossaryIndex g = GlossaryIndex.build(Map.of("block.minecraft.furnace", "Furnace"), Map.of("block.minecraft.furnace", "かまど"),
                GlossaryIndex::isNameKey, "ja");
        // the model calls it 炉; the official name (or the English one) must win
        FakeBackend b = new FakeBackend(s -> s.replace("Smelt iron in a ", "鉄を").replace("Furnace", "炉").replace(".", "で製錬する。")
                .replace("<1>炉</1>で製錬する。", "<1>炉</1>で製錬する。"));
        LineTranslator on = translator(b, g, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 16, false));
        assertEquals("鉄をかまどで製錬する。", run(on, "Smelt iron in a Furnace.").text());
        tearDown();
        GlossaryIndex id = GlossaryIndex.buildIdentity(Map.of("block.minecraft.furnace", "Furnace"), GlossaryIndex::isNameKey);
        LineTranslator off = translator(b, id, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 16, true));
        assertEquals("鉄をFurnaceで製錬する。", run(off, "Smelt iron in a Furnace.").text());
    }
}

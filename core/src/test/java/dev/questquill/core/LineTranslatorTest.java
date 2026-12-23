package dev.questquill.core;

import java.util.concurrent.CompletableFuture;
import dev.questquill.core.LineTranslator.Outcome;
import dev.questquill.core.LineTranslator.Result;
import dev.questquill.core.cache.TranslationCache;
import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.markup.TagSyntax;
import dev.questquill.core.schedule.TranslationScheduler;
import dev.questquill.core.schedule.TranslationScheduler.Priority;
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
    void spacesTheModelLeavesBetweenJapaneseWordsAreDropped() throws Exception {
        FakeBackend b = new FakeBackend(s -> "ウランは電気 溶鉱炉 金属です。");
        assertEquals("ウランは電気溶鉱炉金属です。", run(translator(b), "Uranium is an Electric Blast Furnace metal.").text());
    }

    @Test
    void spacesAroundAPutBackNameFollowTheNameItself() throws Exception {
        // "Blast Furnace" guarded and put back as 溶鉱炉; the model spaced it out from 電気 and 金属
        GlossaryIndex g = GlossaryIndex.build(Map.of("block.minecraft.blast_furnace", "Blast Furnace"),
                Map.of("block.minecraft.blast_furnace", "溶鉱炉"), GlossaryIndex::isNameKey, "ja");
        FakeBackend b = new FakeBackend(s -> "ウランは電気 <1>溶鉱炉</1> 金属です。");
        LineTranslator on = translator(b, g, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 16, false));
        assertEquals("ウランは電気溶鉱炉金属です。", run(on, "Uranium is an Electric Blast Furnace metal.").text());
        tearDown();
        // kept in English: the space next to the Latin name stays
        GlossaryIndex id = GlossaryIndex.buildIdentity(Map.of("item.minecraft.iron_ingot", "Iron Ingot"), GlossaryIndex::isNameKey);
        FakeBackend b2 = new FakeBackend(s -> "<1>鉄インゴット</1> を入れる。");
        LineTranslator off = translator(b2, id, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 16, true));
        assertEquals("Iron Ingot を入れる。", run(off, "Put in an Iron Ingot.").text());
        tearDown();
        // an official name with a space of its own keeps it
        GlossaryIndex trash = GlossaryIndex.build(Map.of("block.x.trash_can", "Trash Can"),
                Map.of("block.x.trash_can", "ゴミ 箱"), GlossaryIndex::isNameKey, "ja");
        FakeBackend b3 = new FakeBackend(s -> "<1>ゴミ箱</1> に捨てる。");
        LineTranslator can = translator(b3, trash, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 16, false));
        assertEquals("ゴミ 箱に捨てる。", run(can, "Throw it in the Trash Can.").text());
    }

    @Test
    void spacesStayInLanguagesThatUseThem() throws Exception {
        FakeBackend b = new FakeBackend(s -> "우라늄은 전기 용광로 금속입니다.");
        assertEquals("우라늄은 전기 용광로 금속입니다.", run(translator(b, "en", "ko"), "Uranium is an Electric Blast Furnace metal.").text());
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
    void askedAgainTriesUntilTheTranslationDiffers() throws Exception {
        FakeBackend b = new FakeBackend(s -> "A", s -> "A", s -> "A", s -> "B", s -> "A", s -> "B", s -> "C");
        LineTranslator t = translator(b);
        assertEquals("A", run(t, "Hello").text());
        assertEquals(new Result("B", Outcome.TRANSLATED), run(t, "Hello", true));
        assertEquals("B", t.cached("Hello").orElseThrow());
        // neither the one shown nor the one turned down before
        assertEquals(new Result("C", Outcome.TRANSLATED), run(t, "Hello", true));
        assertEquals(List.of(0.0, 0.3, 0.5, 0.7, 0.3, 0.5, 0.7), b.options.stream().map(o -> o.temperature()).toList());
    }

    @Test
    void askedAgainWithNothingNewKeepsTheOldOne() throws Exception {
        FakeBackend b = new FakeBackend(s -> "A");
        LineTranslator t = translator(b);
        run(t, "Hello");
        assertEquals(new Result("A", Outcome.CACHED), run(t, "Hello", true));
        assertEquals(4, b.calls(), "gives up after three");
        assertEquals("A", t.cached("Hello").orElseThrow());
    }

    @Test
    void askedAgainMayGoBackToOneTurnedDownWhenNothingElseComes() throws Exception {
        FakeBackend b = new FakeBackend(s -> "A", s -> "B", s -> "A");
        LineTranslator t = translator(b);
        run(t, "Hello");
        run(t, "Hello", true);
        assertEquals(new Result("A", Outcome.TRANSLATED), run(t, "Hello", true));
    }

    @Test
    void askedAgainNeverTradesTheStylingAway() throws Exception {
        String line = "Smelt &airon&r now";
        boolean[] broken = {false};
        FakeBackend b = new FakeBackend(s -> broken[0] ? s.contains("<") ? "<1>壊れた" : "別の訳" : "今<1>鉄</1>を製錬する");
        LineTranslator t = translator(b);
        assertEquals("今&a鉄&rを製錬する", run(t, line).text());
        broken[0] = true;
        assertEquals(new Result("今&a鉄&rを製錬する", Outcome.CACHED), run(t, line, true));
        assertFalse(t.failed(line));
    }

    @Test
    void anotherModelsTranslationIsShownUntilReplaced() throws Exception {
        run(translator(new FakeBackend(s -> "前のモデル")), "Hello");
        TranslatorSettings big = TranslatorSettings.defaults("big-model");
        LineTranslator t = new LineTranslator(new FakeBackend(s -> "新しいモデル"), scheduler, cache,
                GlossaryIndex::empty, big, List.of("no-such-model", "test-model"));
        assertEquals("前のモデル", t.cached("Hello").orElseThrow());
        assertTrue(t.missing("Hello"), "this model has not translated it");
        assertEquals(new Result("新しいモデル", Outcome.TRANSLATED), run(t, "Hello"));
        assertEquals("新しいモデル", t.cached("Hello").orElseThrow());
        assertFalse(t.missing("Hello"));
        // the form is no model: a translation in the other one is not shown
        TranslatorSettings plain = new TranslatorSettings("big-model", "en", "ja", "plain", TagSyntax.ANGLE, 16, false);
        assertTrue(new LineTranslator(FakeBackend.identity(), scheduler, cache, GlossaryIndex::empty, plain,
                List.of("test-model")).cached("Hello").isEmpty());
    }

    @Test
    void failedLinesAreCountedUntilTheyWork() throws Exception {
        FakeBackend b = new FakeBackend(s -> "");
        LineTranslator t = translator(b);
        assertFalse(t.failed("Turn it on"), "not tried yet");
        run(t, "Turn it on");
        assertTrue(t.failed("Turn it on"));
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

    @Test
    void aColouredNameAfterTheIsFoundAndPutBack() throws Exception {
        GlossaryIndex g = GlossaryIndex.build(Map.of("block.minecraft.furnace", "Furnace"), Map.of("block.minecraft.furnace", "かまど"),
                GlossaryIndex::isNameKey, "ja");
        // "The &aFurnace&r is ...": the model writes 炉 inside the colour tag
        FakeBackend b = new FakeBackend(s -> s.replace("The <1>Furnace</1> is the most basic start.", "<1>炉</1>は最も基本的な出発点です。"));
        LineTranslator on = translator(b, g, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 16, false));
        assertEquals("&aかまど&rは最も基本的な出発点です。", run(on, "The &aFurnace&r is the most basic start.").text());
    }

    @Test
    void keptNamesIncludeColouredCapitalisedRunsMissingFromTheGlossary() throws Exception {
        GlossaryIndex id = GlossaryIndex.buildIdentity(Map.of("block.minecraft.furnace", "Furnace",
                "block.mod.coal_block", "Charcoal Block", "item.ae2.bus", "Import Bus"), GlossaryIndex::isNameKey);
        FakeBackend b = new FakeBackend(s -> s.replace("Break the <1>Creosote Coated Charcoal Block</1>.",
                "<1>クレオソート木炭ブロック</1>を壊す。")
                .replace("Gain <1>Grid Power</1>.", "<1>グリッド電力</1>を得る。")
                .replace("Learn <1>Metallurgy</1>.", "<1>冶金学</1>を学ぶ。")
                .replace("Read This First", "最初に読んで")
                .replace("Use a <1>Storage Bus.</1>", "<1>ストレージバス。</1>を使う")
                .replace("Creosote Coated Charcoal Block", "クレオソート木炭ブロック"));
        LineTranslator off = translator(b, id, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 16, true));
        assertEquals("&aCreosote Coated Charcoal Block&rを壊す。", run(off, "Break the &aCreosote Coated Charcoal Block&r.").text());
        assertEquals("&aグリッド電力&rを得る。", run(off, "Gain &aGrid Power&r.").text(), "no item name ends in Power");
        assertEquals("&a冶金学&rを学ぶ。", run(off, "Learn &aMetallurgy&r.").text(), "one word: a concept, translated");
        assertEquals("&c最初に読んで", run(off, "&cRead This First").text(), "an emphasis, not a name");
        // punctuation inside the run stays, the name in it is kept
        assertEquals("&aStorage Bus.&rを使う", run(off, "Use a &aStorage Bus.&r").text());
        // a line in one colour has no tags, its text is still recognised as a name
        assertEquals("&aCreosote Coated Charcoal Block", run(off, "&aCreosote Coated Charcoal Block").text());
    }

    @Test
    void namesBeyondTheLimitAreGuardedButNotListed() throws Exception {
        GlossaryIndex g = GlossaryIndex.build(Map.of("block.a.furnace", "Furnace", "block.a.chest", "Chest", "block.a.hopper", "Hopper"),
                Map.of("block.a.furnace", "かまど", "block.a.chest", "チェスト", "block.a.hopper", "ホッパー"), GlossaryIndex::isNameKey, "ja");
        FakeBackend b = new FakeBackend(s -> s.replace("<1>Furnace</1>, <2>Chest</2> and <3>Hopper</3>", "<1>炉</1>、<2>箱</2>、<3>漏斗</3>"));
        LineTranslator on = translator(b, g, new TranslatorSettings("m", "en", "ja", null, TagSyntax.ANGLE, 1, false));
        assertEquals("&aかまど&r、&bチェスト&r、&cホッパー&r", run(on, "&aFurnace&r, &bChest&r and &cHopper&r").text());
        assertEquals(1, b.prompts.get(0).split("ホッパー|チェスト|かまど", -1).length - 1, "one glossary entry in the prompt");
    }

    @Test
    void failedLineIsNotAskedAgainUnlessForced() throws Exception {
        String line = "Turn &airon&r now";
        boolean[] works = {false};
        FakeBackend b = new FakeBackend(s -> works[0] ? s.replace("Turn ", "変える") : "");
        LineTranslator t = translator(b);
        assertTrue(t.missing(line));
        assertEquals(Outcome.ORIGINAL, run(t, line).outcome());
        assertFalse(t.missing(line), "its quest counts as done");
        int calls = b.calls();
        assertEquals(new Result(line, Outcome.ORIGINAL), run(t, line));
        assertEquals(calls, b.calls());
        works[0] = true;
        assertEquals(Outcome.TRANSLATED, run(t, line, true).outcome());
        assertEquals(Outcome.CACHED, run(t, line).outcome());
    }

    @Test
    void backendErrorIsNotAFailedLine() throws Exception {
        LineTranslator t = translator(FakeBackend.identity().down());
        assertThrows(ExecutionException.class, () -> run(t, "Turn it on"));
        assertTrue(t.missing("Turn it on"));
    }

    @Test
    void openedQuestKeepsItsLineWhenTheChapterIsCancelled() throws Exception {
        LineTranslator t = translator(new FakeBackend(s -> "訳"));
        CompletableFuture<Void> gate = new CompletableFuture<>();
        for (int i = 0; i < 2; i++) { // both slots busy
            scheduler.submit(Priority.INTERACTIVE, null, () -> gate.thenApply(v -> "x"));
        }
        CompletableFuture<Result> batch = t.translate("Mine some iron", null, Priority.BATCH, "chapter", false);
        CompletableFuture<Result> alone = t.translate("Mine some gold", null, Priority.BATCH, "chapter", false);
        CompletableFuture<Result> opened = t.translate("Mine some iron", null, Priority.INTERACTIVE, "quest", false);
        assertEquals(1, scheduler.cancelGroup("chapter"));
        gate.complete(null);
        assertEquals("訳", opened.get(5, TimeUnit.SECONDS).text());
        assertEquals("訳", batch.get(5, TimeUnit.SECONDS).text());
        assertTrue(alone.isCompletedExceptionally());
    }

    @Test
    void longLineIsTranslatedByParagraph() throws Exception {
        FakeBackend b = new FakeBackend(s -> s.replace("Smelt ", "精錬"));
        LineTranslator t = translator(b);
        String first = "Smelt &airon&r. " + "x".repeat(600);
        Result r = run(t, first + "\\n\\nSmelt &bgold&r.\\n---");
        assertEquals(Outcome.TRANSLATED, r.outcome());
        assertEquals("精錬&airon&r. " + "x".repeat(600) + "\\n\\n精錬&bgold&r.\\n---", r.text());
        assertEquals(2, b.calls());
        assertTrue(b.prompts.stream().anyMatch(p -> p.contains("ctx\nSmelt iron.")), "the paragraph before is context");
    }

    @Test
    void brokenTagsFallBackToParagraphsBeforeDroppingTheStyle() throws Exception {
        // the model breaks the tags of the whole line, not of a single paragraph
        FakeBackend b = new FakeBackend(s -> s.contains("<2>") ? "<1>壊れた" : s.replace("Smelt ", "精錬"));
        Result r = run(translator(b), "Smelt &airon&r.\\nSmelt &bgold&r.");
        assertEquals(new Result("精錬&airon&r.\\n精錬&bgold&r.", Outcome.TRANSLATED), r);
    }

    @Test
    void oneBadParagraphDoesNotSpoilTheOthers() throws Exception {
        FakeBackend b = new FakeBackend(s -> s.contains("gold") ? "" : s.replace("Smelt ", "精錬"));
        String gold = "Smelt gold " + "x".repeat(600);
        LineTranslator t = translator(b);
        assertEquals(new Result("精錬iron.\\n" + gold, Outcome.STRIPPED), run(t, "Smelt iron.\\n" + gold));
        assertEquals(new Result(gold + "\\n" + gold, Outcome.ORIGINAL), run(t, gold + "\\n" + gold));
    }
}

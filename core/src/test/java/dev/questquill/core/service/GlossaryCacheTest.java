package dev.questquill.core.service;

import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.service.GlossaryCache.Spec;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlossaryCacheTest {
    private final Queue<Runnable> work = new ArrayDeque<>();
    private int builds;
    private final GlossaryCache cache = new GlossaryCache(spec -> () -> {
        builds++;
        return GlossaryIndex.build(Map.of("item.x.a", "Iron Rod"), Map.of("item.x.a", "鉄の棒"), k -> true, "ja");
    }, work::add);

    private static Spec spec(String source) {
        return new Spec(source, "ja_jp", false, false);
    }

    private void runAll() {
        while (!work.isEmpty()) {
            work.poll().run();
        }
    }

    @Test
    void twoLanguagesPreparedTogetherAreBothKept() {
        CompletableFuture<GlossaryIndex> en = cache.prepare(spec("en_us"));
        CompletableFuture<GlossaryIndex> zh = cache.prepare(spec("zh_cn"));
        // what a waiting translation sees when its glossary is ready
        CompletableFuture<GlossaryIndex> seen = en.thenApply(i -> cache.current(spec("en_us")));
        assertSame(en, cache.prepare(spec("en_us")), "built once");
        assertTrue(cache.building());
        runAll();
        assertFalse(cache.building());
        assertEquals(2, builds);
        assertSame(en.join(), seen.join());
        assertSame(en.join(), cache.current(spec("en_us")));
        assertSame(zh.join(), cache.current(spec("zh_cn")));
    }

    @Test
    void buildFromBeforeAResourceReloadIsNotKept() {
        CompletableFuture<GlossaryIndex> old = cache.prepare(spec("en_us"));
        cache.invalidate();
        CompletableFuture<GlossaryIndex> fresh = cache.prepare(spec("en_us"));
        runAll();
        assertNotSame(old.join(), cache.current(spec("en_us")));
        assertSame(fresh.join(), cache.current(spec("en_us")));
    }

    @Test
    void onlyTheLatestFewAreKept() {
        for (String s : new String[] {"a", "b", "c", "d", "e"}) {
            cache.prepare(spec(s));
        }
        runAll();
        assertTrue(cache.current(spec("a")).match("Iron Rod", 5).isEmpty());
        assertFalse(cache.current(spec("e")).match("Iron Rod", 5).isEmpty());
    }
}

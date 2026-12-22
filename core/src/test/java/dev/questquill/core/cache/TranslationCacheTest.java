package dev.questquill.core.cache;

import java.util.Arrays;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranslationCacheTest {
    @TempDir
    Path dir;

    @Test
    void persistsAndLastWriteWins() throws Exception {
        Path file = dir.resolve("sub/ja.jsonl");
        try (TranslationCache c = TranslationCache.open(file)) {
            c.put("k1", "一", TranslationCache.Quality.OK);
            c.put("k2", "二", TranslationCache.Quality.STRIPPED);
            c.put("k1", "壱", TranslationCache.Quality.OK);
            assertEquals("壱", c.get("k1").orElseThrow().value());
        }
        try (TranslationCache c = TranslationCache.open(file)) {
            assertEquals(2, c.size());
            assertEquals("壱", c.get("k1").orElseThrow().value());
            assertEquals(TranslationCache.Quality.STRIPPED, c.get("k2").orElseThrow().quality());
        }
    }

    @Test
    void skipsTornLinesAndCompacts() throws Exception {
        Path file = dir.resolve("ja.jsonl");
        try (TranslationCache c = TranslationCache.open(file)) {
            c.put("k", "v", TranslationCache.Quality.OK);
        }
        Files.writeString(file, Files.readString(file) + "{\"k\":\"broken");
        try (TranslationCache c = TranslationCache.open(file)) {
            assertEquals("v", c.get("k").orElseThrow().value());
            c.put("k", "w", TranslationCache.Quality.OK);
            c.flush();
            c.compact();
        }
        assertEquals(1, Files.readAllLines(file).size());
        try (TranslationCache c = TranslationCache.open(file)) {
            assertEquals("w", c.get("k").orElseThrow().value());
        }
    }

    @Test
    void clearForgetsEverythingWrittenOrNot() throws Exception {
        Path file = dir.resolve("ja.jsonl");
        try (TranslationCache c = TranslationCache.open(file)) {
            c.put("a", "一", TranslationCache.Quality.OK);
            c.flush();
            c.put("b", "二", TranslationCache.Quality.OK); // not written yet

            assertEquals(2, c.clear());
            assertEquals(0, c.size());
            assertTrue(c.get("a").isEmpty());
            assertEquals(0, Files.size(file));

            c.put("c", "三", TranslationCache.Quality.OK); // translated after the clear: kept
        }
        try (TranslationCache c = TranslationCache.open(file)) {
            assertEquals(1, c.size());
            assertEquals("三", c.get("c").orElseThrow().value());
        }
    }

    @Test
    void aClearThatCannotEmptyTheFileKeepsEverything() throws Exception {
        Path file = dir.resolve("ja.jsonl");
        try (TranslationCache c = TranslationCache.open(file)) {
            c.put("a", "一", TranslationCache.Quality.OK);
            c.flush();
            Files.delete(file);
            Files.createDirectory(file); // stands in for a file that cannot be written

            assertThrows(java.io.IOException.class, c::clear);
            assertEquals("一", c.get("a").orElseThrow().value(), "memory still matches what was saved");
            Files.delete(file);
        }
    }

    @Test
    void keysDependOnFingerprintAndText() {
        String a = CacheKey.of("v1|m", "Hello");
        assertEquals(32, a.length());
        assertEquals(a, CacheKey.of("v1|m", "Hello"));
        assertNotEquals(a, CacheKey.of("v1|m2", "Hello"));
        assertNotEquals(a, CacheKey.of("v1|m", "Hello "));
        assertTrue(a.matches("[0-9a-f]+"));
    }

    @Test
    void lineCutInsideACharacterIsSkipped() throws Exception {
        Path file = dir.resolve("ja.jsonl");
        try (TranslationCache c = TranslationCache.open(file)) {
            c.put("k", "鉄", TranslationCache.Quality.OK);
        }
        byte[] torn = "{\"k\":\"x\",\"v\":\"鉄".getBytes(StandardCharsets.UTF_8);
        Files.write(file, Arrays.copyOf(torn, torn.length - 1), StandardOpenOption.APPEND);
        try (TranslationCache c = TranslationCache.open(file)) {
            assertEquals(1, c.size());
            assertEquals("鉄", c.get("k").orElseThrow().value());
        }
    }

    @Test
    void failedUntilTranslatedOrCleared() throws Exception {
        try (TranslationCache c = TranslationCache.open(dir.resolve("ja.jsonl"))) {
            c.markFailed("a");
            c.markFailed("b");
            c.put("a", "一", TranslationCache.Quality.OK);
            assertFalse(c.isFailed("a"));
            assertTrue(c.isFailed("b"));
            c.clear();
            assertFalse(c.isFailed("b"));
        }
    }
}

package dev.questquill.core.service;

import dev.questquill.core.service.Overrides.Change;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverridesTest {
    @TempDir
    Path dir;

    private Overrides load(String text, Change expected) throws Exception {
        Files.writeString(dir.resolve("ja_jp.snbt"), text, StandardCharsets.UTF_8);
        Overrides o = new Overrides(dir);
        assertEquals(expected, o.refresh("ja_jp"), o.lastError());
        return o;
    }

    @Test
    void escapesAndComments() throws Exception {
        Overrides o = load("""
                { # my translations
                \t// first quest
                \tquest.1.title: "鉄 # 1 // x" # here too
                \tquest.1.quest_desc: [
                \t\t"一\\n二\\t\\"三\\" \\\\n"
                \t\t# not this one
                \t\t"四"
                \t]
                }
                """, Change.LOADED);
        assertEquals("鉄 # 1 // x", o.string("ja_jp", "quest.1.title").orElseThrow());
        assertEquals(List.of("一\n二\t\"三\" \\n", "四"), o.list("ja_jp", "quest.1.quest_desc").orElseThrow());
        assertEquals(0, o.errorLine());
    }

    @Test
    void missingQuoteNamesItsLine() throws Exception {
        assertEquals(3, load("""
                {
                  a: "x"
                  b: "y
                  c: "z"
                  d: "w"
                }
                """, Change.FAILED).errorLine());
        assertEquals(2, load("{\n  a: \"x\n}\n", Change.FAILED).errorLine(), "nothing closes it");
        assertEquals(2, load("{\n  a: x\n}\n", Change.FAILED).errorLine(), "no quotes at all");
    }

    @Test
    void missingBraceAndEmptyFile() throws Exception {
        assertTrue(load("{\n  a: \"x\"\n", Change.FAILED).errorLine() > 0);
        assertEquals(1, load("", Change.FAILED).errorLine());
    }

    @Test
    void otherEncodingIsNamed() throws Exception {
        Files.write(dir.resolve("ja_jp.snbt"), "{ a: \"鉄\" }".getBytes(Charset.forName("windows-31j")));
        Overrides o = new Overrides(dir);
        assertEquals(Change.FAILED, o.refresh("ja_jp"));
        assertEquals("not saved as UTF-8", o.lastError());
        assertEquals(0, o.errorLine());
    }
}

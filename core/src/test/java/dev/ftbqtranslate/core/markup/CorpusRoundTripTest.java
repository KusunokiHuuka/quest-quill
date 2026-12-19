package dev.ftbqtranslate.core.markup;

import com.google.gson.JsonParser;
import dev.ftbqtranslate.core.ftbq.SnbtLangReader;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Every line of a real FTB Quests lang file survives parse + identity rebuild with the same
 * rendering (same styled runs and text). Counts byte-identical legacy lines too. Also checks the stripped path keeps all text.
 *
 * <p>Runs only with {@code -Pftbq.lang=<path to en_us.snbt>}, since modpack text is not ours to commit.
 */
class CorpusRoundTripTest {

    @Test
    void everyLineRoundTrips() throws Exception {
        String path = System.getProperty("ftbq.lang");
        assumeTrue(path != null && !path.isBlank(), "set -Pftbq.lang to run");
        Map<String, List<String>> lang = SnbtLangReader.read(Files.readString(Path.of(path), StandardCharsets.UTF_8));

        Map<Markup.Kind, Integer> counts = new EnumMap<>(Markup.Kind.class);
        int styled = 0;
        int atoms = 0;
        int uniformOrPlain = 0;
        int legacy = 0;
        int legacyExact = 0;
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : lang.entrySet()) {
            for (String line : e.getValue()) {
                for (TagSyntax syntax : TagSyntax.values()) {
                    Markup.Parsed p = Markup.parse(line, syntax);
                    if (syntax == TagSyntax.ANGLE) {
                        counts.merge(p.kind(), 1, Integer::sum);
                    }
                    if (!p.translatable()) {
                        continue;
                    }
                    MarkedLine m = p.marked();
                    if (syntax == TagSyntax.ANGLE) {
                        styled += m.styledCount() > 0 ? 1 : 0;
                        atoms += m.atomCount() > 0 ? 1 : 0;
                        uniformOrPlain += m.hasTags() ? 0 : 1;
                    }
                    try {
                        String rebuilt = m.rebuildFromOutput(m.source(), true);
                        if (p.kind() == Markup.Kind.LEGACY) {
                            if (syntax == TagSyntax.ANGLE) {
                                legacy++;
                                legacyExact += line.equals(rebuilt) ? 1 : 0;
                            }
                            // Same rendering; a no-op &r between plain runs may be dropped.
                            if (!LegacyLine.renderRuns(line).equals(LegacyLine.renderRuns(rebuilt))) {
                                failures.add(e.getKey() + " [" + syntax + "]\n  src: " + line + "\n  got: " + rebuilt);
                            }
                        } else {
                            var a = JsonLine.mergeRuns(JsonLine.flatten(JsonParser.parseString(line)));
                            var b = JsonLine.mergeRuns(JsonLine.flatten(JsonParser.parseString(rebuilt)));
                            if (!a.equals(b)) {
                                failures.add(e.getKey() + " [" + syntax + "]\n  src: " + line + "\n  got: " + rebuilt);
                            }
                        }
                        // The stripped path must keep every character of text.
                        Markup.Parsed again = Markup.parse(m.rebuildStrippedFromOutput(m.strippedSource()), syntax);
                        String strippedPlain = again.translatable() ? again.marked().plainText() : "";
                        if (!strippedPlain.equals(m.plainText())) {
                            failures.add(e.getKey() + " [" + syntax + " stripped]\n  want: " + m.plainText() + "\n  got:  " + strippedPlain);
                        }
                    } catch (MarkupException ex) {
                        failures.add(e.getKey() + " [" + syntax + "]: " + ex.getMessage() + "\n  src: " + m.source());
                    }
                }
            }
        }
        System.out.printf("corpus: %d keys, kinds=%s, with styled tags=%d, with atoms=%d, no tags=%d%n",
                lang.size(), counts, styled, atoms, uniformOrPlain);
        System.out.printf("legacy lines byte-identical after round trip: %d / %d%n", legacyExact, legacy);
        failures.stream().limit(20).forEach(System.out::println);
        assertTrue(lang.size() > 0);
        assertEquals(0, failures.size(), failures.size() + " lines failed (first 20 printed above)");
    }
}

package dev.ftbqtranslate.core.markup;

import dev.ftbqtranslate.core.prompt.GlossaryEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes item/block names come out exactly right, whatever the model does with them.
 *
 * <p>Each capitalised mention of a glossary name in the tagged source is wrapped in one more
 * numbered tag ({@code <4>Bronze Furnace</4>}), numbered after the line's own tags, so the model
 * still sees the name and builds the sentence around it. In the output, whatever stands inside that
 * tag is replaced: by the original text when names are kept ({@code Bronze Furnace}), or by the
 * glossary's target name ({@code ブロンズかまど}). The glossary alone only hints a name to the model,
 * which then still translates about one in ten its own way ("Furnace" as 炉).
 *
 * <p>Lower-case mentions ("smelt it in a furnace") are ordinary words and left to the model. A
 * possessive {@code 's} stays outside the tag, so the model turns it into its own grammar (の).
 */
public final class NameGuard {
    private record Span(int start, int end, String replacement) {
    }

    private final TagSyntax syntax;
    private final String source;
    private final int firstId;
    private final List<String> replacements;

    private NameGuard(TagSyntax syntax, String source, int firstId, List<String> replacements) {
        this.syntax = syntax;
        this.source = source;
        this.firstId = firstId;
        this.replacements = replacements;
    }

    /**
     * @param tagged       the line as sent to the model (may contain the line's own tags)
     * @param terms        glossary entries found in the line
     * @param keepOriginal names stay as written in the source; else they become the entry's target
     * @param firstId      first free tag id (after the line's styled runs and atoms)
     */
    public static NameGuard wrap(String tagged, List<GlossaryEntry> terms, boolean keepOriginal, TagSyntax syntax, int firstId) {
        List<GlossaryEntry> longestFirst = new ArrayList<>(terms);
        longestFirst.sort(Comparator.comparingInt((GlossaryEntry e) -> e.source().length()).reversed());
        List<Span> spans = new ArrayList<>();
        for (GlossaryEntry e : longestFirst) {
            Matcher m = pattern(e.source()).matcher(tagged);
            while (m.find()) {
                int s = m.start();
                int end = m.end();
                if (Character.isLowerCase(tagged.charAt(s)) || overlaps(spans, s, end)) {
                    continue;
                }
                spans.add(new Span(s, end, keepOriginal ? tagged.substring(s, end) : e.target()));
            }
        }
        if (spans.isEmpty()) {
            return new NameGuard(syntax, tagged, firstId, List.of());
        }
        spans.sort(Comparator.comparingInt(Span::start));
        StringBuilder sb = new StringBuilder();
        List<String> replacements = new ArrayList<>();
        int pos = 0;
        for (Span sp : spans) {
            int id = firstId + replacements.size();
            sb.append(tagged, pos, sp.start()).append(syntax.open(id)).append(tagged, sp.start(), sp.end()).append(syntax.close(id));
            replacements.add(sp.replacement());
            pos = sp.end();
        }
        sb.append(tagged.substring(pos));
        return new NameGuard(syntax, sb.toString(), firstId, List.copyOf(replacements));
    }

    /** Text for the model. */
    public String source() {
        return source;
    }

    /** Names wrapped. */
    public int count() {
        return replacements.size();
    }

    /**
     * Puts the names into the model's output and removes their tags. {@code strict}: every name
     * tag must come back as a pair; otherwise missing ones are accepted and stray tags dropped,
     * leaving the model's own words where a tag went missing.
     */
    public Optional<String> restore(String output, boolean strict) {
        if (replacements.isEmpty()) {
            return Optional.of(output);
        }
        boolean[] seen = new boolean[replacements.size()];
        StringBuilder sb = new StringBuilder();
        Matcher m = syntax.pattern().matcher(output);
        int pos = 0;
        while (m.find()) {
            int idx = id(m.group(2)) - firstId;
            if (idx < 0 || idx >= replacements.size()) {
                continue; // one of the line's own tags: left for TaggedText
            }
            boolean close = !m.group(1).isEmpty();
            boolean atom = !m.group(3).isEmpty();
            sb.append(output, pos, m.start());
            pos = m.end();
            if (atom) {
                sb.append(replacements.get(idx)); // collapsed to <4/>: still the name
                seen[idx] = true;
            } else if (!close) {
                Matcher closing = closeTag(output, m.end(), idx + firstId);
                if (closing != null && hasTag(output, m.end(), closing.start())) {
                    // another tag inside the name (nesting swapped by the model): replacing the
                    // content would delete it, and with it a colour or click event
                    if (strict) {
                        return Optional.empty();
                    }
                    continue; // the stray closing tag is dropped when it is reached
                }
                if (closing != null) {
                    sb.append(replacements.get(idx));
                    pos = closing.end();
                    m.region(pos, output.length());
                    seen[idx] = true;
                } else if (strict) {
                    return Optional.empty();
                }
            } else if (strict) {
                return Optional.empty(); // a closing tag without its opening one
            }
        }
        sb.append(output.substring(pos));
        if (strict) {
            for (boolean b : seen) {
                if (!b) {
                    return Optional.empty();
                }
            }
        }
        return Optional.of(sb.toString());
    }

    private Matcher closeTag(String output, int from, int id) {
        Matcher m = syntax.pattern().matcher(output);
        m.region(from, output.length());
        while (m.find()) {
            if (!m.group(1).isEmpty() && id(m.group(2)) == id) {
                return m;
            }
        }
        return null;
    }

    private boolean hasTag(String output, int from, int to) {
        return syntax.pattern().matcher(output).region(from, to).find();
    }

    private static int id(String digits) {
        int v = 0;
        for (int i = 0; i < digits.length(); i++) {
            v = v * 10 + Character.getNumericValue(digits.charAt(i)); // also full-width digits
        }
        return v;
    }

    /**
     * Whole words, any spacing between them, the last one possibly plural (s, es, y to ies; the
     * same forms {@code GlossaryIndex} matches). A possessive 's is left outside the match.
     */
    static Pattern pattern(String term) {
        String[] words = term.strip().split("\\s+");
        StringBuilder re = new StringBuilder("(?<![\\p{L}\\p{N}])");
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                re.append("\\s+");
            }
            String w = words[i];
            if (i == words.length - 1 && w.length() > 1 && (w.endsWith("y") || w.endsWith("Y"))) {
                re.append(Pattern.quote(w.substring(0, w.length() - 1))).append("(?:y|ies)");
            } else {
                re.append(Pattern.quote(w));
            }
        }
        re.append("(?:s|es)?(?![\\p{L}\\p{N}])");
        return Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static boolean overlaps(List<Span> spans, int start, int end) {
        for (Span s : spans) {
            if (start < s.end() && s.start() < end) {
                return true;
            }
        }
        return false;
    }
}

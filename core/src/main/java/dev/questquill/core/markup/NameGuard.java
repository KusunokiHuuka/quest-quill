package dev.questquill.core.markup;

import dev.questquill.core.prompt.GlossaryEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 * <p>When a name is the whole content of one of the line's own tags ({@code <1>Furnace</1>}, from
 * {@code &aFurnace&r}, the usual way quests colour item names), that tag is used as the name tag
 * and no second one is nested in it: the model tends to drop an inner tag there and translate the
 * name its own way.
 *
 * <p>Lower-case mentions ("smelt it in a furnace") are ordinary words and left to the model. A
 * possessive {@code 's} stays outside the tag, so the model turns it into its own grammar (の).
 */
public final class NameGuard {
    /** One name: the tag {@code id} around it, and whether that tag is one of the line's own. */
    private record Name(int id, boolean lineTag, String replacement) {
    }

    private record Span(int start, int end, String replacement, int lineTagId) {
    }

    private final TagSyntax syntax;
    private final String source;
    private final Map<Integer, Name> names;

    private NameGuard(TagSyntax syntax, String source, Map<Integer, Name> names) {
        this.syntax = syntax;
        this.source = source;
        this.names = names;
    }

    /**
     * @param tagged       the line as sent to the model (may contain the line's own tags)
     * @param terms        glossary entries found in the line
     * @param keepOriginal names stay as written in the source; else they become the entry's target
     * @param firstId      first free tag id (after the line's styled runs and atoms)
     */
    public static NameGuard wrap(String tagged, List<GlossaryEntry> terms, boolean keepOriginal, TagSyntax syntax, int firstId) {
        List<int[]> lineTags = lineTags(tagged, syntax);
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
                String replacement = keepOriginal ? tagged.substring(s, end) : e.target();
                int[] lineTag = lineTagAround(tagged, lineTags, s, end);
                if (lineTag != null) {
                    // keep what the run has besides the name ("&3Distillery:&r", "&aFurnace &r")
                    replacement = tagged.substring(lineTag[1], s) + replacement + tagged.substring(end, lineTag[2]);
                }
                spans.add(new Span(s, end, replacement, lineTag == null ? 0 : lineTag[0]));
            }
        }
        if (spans.isEmpty()) {
            return new NameGuard(syntax, tagged, Map.of());
        }
        spans.sort(Comparator.comparingInt(Span::start));
        StringBuilder sb = new StringBuilder();
        Map<Integer, Name> names = new LinkedHashMap<>();
        int next = firstId;
        int pos = 0;
        for (Span sp : spans) {
            if (sp.lineTagId() > 0) {
                names.put(sp.lineTagId(), new Name(sp.lineTagId(), true, sp.replacement()));
                continue; // the text stays as it is: the line's tag already surrounds exactly the name
            }
            int id = next++;
            sb.append(tagged, pos, sp.start()).append(syntax.open(id)).append(tagged, sp.start(), sp.end()).append(syntax.close(id));
            names.put(id, new Name(id, false, sp.replacement()));
            pos = sp.end();
        }
        sb.append(tagged.substring(pos));
        return new NameGuard(syntax, sb.toString(), Map.copyOf(names));
    }

    /** Text for the model. */
    public String source() {
        return source;
    }

    /** Names guarded. */
    public int count() {
        return names.size();
    }

    /** Whether {@link #source()} has tags the line itself does not have. */
    public boolean addsTags() {
        return names.values().stream().anyMatch(n -> !n.lineTag());
    }

    /**
     * Puts the names into the model's output and removes the tags added for them (the line's own
     * tags stay, with the name as their content). {@code strict}: every name tag must come back as
     * a pair; otherwise missing ones are accepted and stray added tags dropped, leaving the model's
     * own words where a tag went missing.
     */
    public Optional<String> restore(String output, boolean strict) {
        return restore(output, strict, false);
    }

    /**
     * {@link #restore(String, boolean)}, and with {@code dropCjkSpaces} also without the spaces
     * the model left between Japanese or Chinese words ({@link CjkSpaces}); the names put back
     * keep theirs.
     */
    public Optional<String> restore(String output, boolean strict, boolean dropCjkSpaces) {
        List<int[]> kept = new ArrayList<>();
        Optional<String> restored = restore(output, strict, kept);
        return dropCjkSpaces ? restored.map(r -> CjkSpaces.drop(r, syntax, kept)) : restored;
    }

    private Optional<String> restore(String output, boolean strict, List<int[]> kept) {
        if (names.isEmpty()) {
            return Optional.of(output);
        }
        Set<Integer> seen = new HashSet<>();
        StringBuilder sb = new StringBuilder();
        Matcher m = syntax.pattern().matcher(output);
        int pos = 0;
        while (m.find()) {
            Name name = names.get(id(m.group(2)));
            if (name == null) {
                continue; // one of the line's own tags: left for TaggedText
            }
            boolean close = !m.group(1).isEmpty();
            boolean atom = !m.group(3).isEmpty();
            if (atom) {
                // collapsed to <4/>: still the name
                sb.append(output, pos, m.start());
                if (name.lineTag()) {
                    sb.append(syntax.open(name.id()));
                }
                append(sb, name.replacement(), kept);
                if (name.lineTag()) {
                    sb.append(syntax.close(name.id()));
                }
                pos = m.end();
                seen.add(name.id());
                continue;
            }
            if (close) {
                if (name.lineTag()) {
                    continue; // the line's closing tag without its opening one: TaggedText decides
                }
                if (strict) {
                    return Optional.empty(); // a closing tag without its opening one
                }
                sb.append(output, pos, m.start());
                pos = m.end();
                continue;
            }
            Matcher closing = closeTag(output, m.end(), name.id());
            if (closing != null && hasTag(output, m.end(), closing.start())) {
                // another tag inside the name (nesting swapped by the model): replacing the
                // content would delete it, and with it a colour or click event
                if (strict) {
                    return Optional.empty();
                }
                if (!name.lineTag()) {
                    sb.append(output, pos, m.start());
                    pos = m.end(); // the stray closing tag is dropped when it is reached
                }
                continue;
            }
            if (closing == null) {
                if (strict) {
                    return Optional.empty();
                }
                if (!name.lineTag()) {
                    sb.append(output, pos, m.start());
                    pos = m.end();
                }
                continue;
            }
            sb.append(output, pos, m.start());
            if (name.lineTag()) {
                sb.append(m.group());
                append(sb, name.replacement(), kept);
                sb.append(closing.group());
            } else {
                append(sb, name.replacement(), kept);
            }
            pos = closing.end();
            m.region(pos, output.length());
            seen.add(name.id());
        }
        sb.append(output.substring(pos));
        if (strict && seen.size() < names.size()) {
            return Optional.empty();
        }
        return Optional.of(sb.toString());
    }

    private static void append(StringBuilder sb, String name, List<int[]> kept) {
        kept.add(new int[]{sb.length(), sb.length() + name.length()});
        sb.append(name);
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

    /** The line's own tag pairs holding only text: {id, content start, content end}. */
    private static List<int[]> lineTags(String tagged, TagSyntax syntax) {
        List<int[]> out = new ArrayList<>();
        Matcher m = syntax.pattern().matcher(tagged);
        int openId = -1;
        int openEnd = -1;
        while (m.find()) {
            boolean close = !m.group(1).isEmpty();
            boolean atom = !m.group(3).isEmpty();
            int id = id(m.group(2));
            if (!close && !atom) {
                openId = id;
                openEnd = m.end();
            } else if (close && id == openId) {
                out.add(new int[]{id, openEnd, m.start()});
                openId = -1;
            } else {
                openId = -1;
            }
        }
        return out;
    }

    /**
     * The line's tag pair whose content is the name plus, at most, spaces and punctuation around
     * it; null when the run has other words too.
     */
    private static int[] lineTagAround(String tagged, List<int[]> lineTags, int start, int end) {
        for (int[] t : lineTags) {
            if (t[1] <= start && end <= t[2] && !hasLetterOrDigit(tagged, t[1], start) && !hasLetterOrDigit(tagged, end, t[2])) {
                return t;
            }
        }
        return null;
    }

    private static boolean hasLetterOrDigit(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) {
                return true;
            }
        }
        return false;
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

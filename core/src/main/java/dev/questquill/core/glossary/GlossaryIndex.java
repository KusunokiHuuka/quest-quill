package dev.questquill.core.glossary;

import dev.questquill.core.prompt.GlossaryEntry;
import dev.questquill.core.prompt.Languages;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Source-to-target names of game objects (items, blocks, fluids, ...), built from the language
 * files of every loaded mod, and matched against a line so only the terms that appear in it go to
 * the model.
 *
 * <p>Matching is by whole words, longest term first, case-insensitive. Single-word terms must
 * appear capitalised, not as the line's first word and not next to another capitalised word,
 * because words like "Light" or "Beam" are mostly ordinary English or part of a longer name
 * ("Beam Optics"), unless the whole text is that one word (a title). The last word of a term also matches its plural ({@code -s}/{@code -es}).
 */
public final class GlossaryIndex {
    private static final Set<String> KEY_PREFIXES = Set.of(
            "item.", "block.", "fluid.", "fluid_type.", "entity.", "effect.", "enchantment.", "biome.");
    private static final Set<String> KEY_SUFFIX_DENY = Set.of(
            ".desc", ".description", ".tooltip", ".lore", ".info", ".hint", ".subtitle", ".tip");
    private static final int MAX_TERM_CHARS = 48;

    /**
     * {@code wholeOnly}: matched only as a whole text or coloured run: one-word mod names, and
     * one-word enchantments and effects ("Power", "Speed", "Luck"), which are ordinary words far
     * more often than names in quest text.
     */
    private record Term(String[] words, String source, String target, boolean wholeOnly) {
        Term(String[] words, String source, String target) {
            this(words, source, target, false);
        }
    }

    /** First word, lower-case -> terms starting with it, longest first. */
    private final Map<String, List<Term>> byFirstWord;
    /** Last words of the names, lower-case: what item names end with (Block, Bus, Ingot, ...). */
    private final Set<String> lastWords;
    private final int size;

    private GlossaryIndex(Map<String, List<Term>> byFirstWord, int size) {
        this(byFirstWord, size, lastWordsOf(byFirstWord));
    }

    private GlossaryIndex(Map<String, List<Term>> byFirstWord, int size, Set<String> lastWords) {
        this.byFirstWord = byFirstWord;
        this.size = size;
        this.lastWords = lastWords;
    }

    private static Set<String> lastWordsOf(Map<String, List<Term>> byFirstWord) {
        Set<String> last = new HashSet<>();
        for (List<Term> terms : byFirstWord.values()) {
            for (Term t : terms) {
                if (t.wholeOnly()) {
                    continue;
                }
                last.add(t.words()[t.words().length - 1].toLowerCase(Locale.ROOT));
            }
        }
        return Set.copyOf(last);
    }

    public static GlossaryIndex empty() {
        return new GlossaryIndex(Map.of(), 0);
    }

    /**
     * Whether {@code word} ends some name here, plural allowed: an unknown "Creosote Coated
     * Charcoal Block" ends like names do, "Click Here" or "Read This First" do not.
     */
    public boolean endsAName(String word) {
        String w = word.toLowerCase(Locale.ROOT);
        if (lastWords.contains(w)) {
            return true;
        }
        for (String t : new String[]{w.endsWith("es") ? w.substring(0, w.length() - 2) : null,
                w.endsWith("s") ? w.substring(0, w.length() - 1) : null,
                w.endsWith("ies") ? w.substring(0, w.length() - 3) + "y" : null}) {
            if (t != null && !t.isEmpty() && lastWords.contains(t)) {
                return true;
            }
        }
        return false;
    }

    /** Default filter: object-name keys only, no descriptions or tooltips. */
    public static boolean isNameKey(String key) {
        boolean prefixed = false;
        for (String p : KEY_PREFIXES) {
            if (key.startsWith(p)) {
                prefixed = true;
                break;
            }
        }
        if (!prefixed) {
            return false;
        }
        for (String s : KEY_SUFFIX_DENY) {
            if (key.endsWith(s)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param source     language-file entries in the source language (key -> text)
     * @param target     the same keys in the target language
     * @param targetLang PFML code of {@code target}: a name not written in that language's script
     *                   (an English name in a Korean file) is an untranslated entry and skipped
     */
    public static GlossaryIndex build(Map<String, String> source, Map<String, String> target, Predicate<String> keyFilter,
                                      String targetLang) {
        Predicate<String> translated = Languages.get(targetLang)
                .filter(l -> !l.latin())
                .<Predicate<String>>map(l -> l::usesScript)
                .orElse(t -> true); // Latin-script targets: only identical names are untranslated
        return build(source, target, keyFilter, translated, false);
    }

    /**
     * Every name maps to itself: the translation keeps the names as the game shows them, e.g.
     * English item names in Japanese quest text when the game runs in English.
     *
     * @param source language-file entries in the source language (key -> text)
     */
    public static GlossaryIndex buildIdentity(Map<String, String> source, Predicate<String> keyFilter) {
        return build(source, source, keyFilter, t -> true, true);
    }

    private static GlossaryIndex build(Map<String, String> source, Map<String, String> target, Predicate<String> keyFilter,
                                       Predicate<String> translated, boolean identity) {
        // source term (lower-case) -> target -> votes; vanilla entries get a head start on ties.
        Map<String, Map<String, Integer>> votes = new HashMap<>();
        Map<String, String> displayForm = new HashMap<>();
        // names that also come from an object key (item, block, ...), not only enchantments/effects
        Set<String> objects = new HashSet<>();
        for (Map.Entry<String, String> e : source.entrySet()) {
            String key = e.getKey();
            if (!keyFilter.test(key)) {
                continue;
            }
            String tgt = target.get(key);
            String src = e.getValue();
            // 3+ characters keeps junk out of the source side; a target name can be one CJK word (金床)
            if (tgt == null || !usable(src, 3) || !usable(tgt, 1)) {
                continue;
            }
            src = src.strip();
            tgt = tgt.strip();
            if (words(src).length == 0) {
                continue; // not something we can match
            }
            if (identity) {
                tgt = src;
            } else if (src.equalsIgnoreCase(tgt) || !translated.test(tgt)) {
                continue; // untranslated
            }
            String lower = src.toLowerCase(Locale.ROOT);
            displayForm.putIfAbsent(lower, src);
            if (!key.startsWith("enchantment.") && !key.startsWith("effect.")) {
                objects.add(lower);
            }
            int weight = key.contains(".minecraft.") ? 2 : 1;
            votes.computeIfAbsent(lower, k -> new LinkedHashMap<>()).merge(tgt, weight, Integer::sum);
        }

        Map<String, List<Term>> index = new HashMap<>();
        for (Map.Entry<String, Map<String, Integer>> e : votes.entrySet()) {
            String best = e.getValue().entrySet().stream()
                    .max(Map.Entry.comparingByValue()).orElseThrow().getKey();
            String src = displayForm.get(e.getKey());
            String[] w = words(src);
            boolean wholeOnly = w.length == 1 && !objects.contains(e.getKey());
            index.computeIfAbsent(w[0].toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(new Term(w, src, best, wholeOnly));
        }
        Comparator<Term> longestFirst = Comparator.comparingInt((Term t) -> t.words().length).reversed();
        index.values().forEach(l -> l.sort(longestFirst));
        return new GlossaryIndex(index, votes.size());
    }

    public int size() {
        return size;
    }

    /**
     * This index plus {@code names} kept as they are (mod names: "Modern Industrialization" has
     * no official translation and must not become 現代の工業化). A name already here keeps its entry.
     * One-word names ("Create", "Artifacts") are ordinary words too: they count only as a whole
     * text or coloured run ({@link #whole}). The names do not change {@link #endsAName}, which
     * stays about item names ("Core", "Lib" or "API" do not end items).
     */
    public GlossaryIndex withKeptNames(Collection<String> names) {
        Map<String, List<Term>> index = new HashMap<>();
        byFirstWord.forEach((k, v) -> index.put(k, new ArrayList<>(v)));
        int added = 0;
        for (String raw : names) {
            if (raw == null || !usable(raw, 3)) {
                continue;
            }
            String name = raw.strip();
            String[] w = words(name);
            if (w.length == 0) {
                continue;
            }
            List<Term> list = index.computeIfAbsent(w[0].toLowerCase(Locale.ROOT), k -> new ArrayList<>());
            if (list.stream().anyMatch(t -> t.source().equalsIgnoreCase(name))) {
                continue;
            }
            list.add(new Term(w, name, name, w.length == 1));
            added++;
        }
        if (added == 0) {
            return this;
        }
        Comparator<Term> longestFirst = Comparator.comparingInt((Term t) -> t.words().length).reversed();
        index.values().forEach(l -> l.sort(longestFirst));
        return new GlossaryIndex(index, size + added, lastWords);
    }

    /**
     * The term that is all of {@code text} (any number of words, the last one possibly plural),
     * e.g. the content of a coloured run ({@code &aFurnace&r}): highlighted by the quest's author,
     * so a name even where {@link #match} would not trust a single word.
     */
    public Optional<GlossaryEntry> whole(String text) {
        String[] words = words(text);
        if (size == 0 || words.length == 0) {
            return Optional.empty();
        }
        List<Term> candidates = byFirstWord.get(words[0].toLowerCase(Locale.ROOT));
        if (candidates == null) {
            return Optional.empty();
        }
        for (Term t : candidates) {
            if (t.words().length != words.length) {
                continue;
            }
            boolean all = true;
            for (int k = 0; k < words.length && all; k++) {
                all = wordMatches(words[k], t.words()[k], k == words.length - 1);
            }
            if (all) {
                return Optional.of(new GlossaryEntry(t.source(), t.target()));
            }
        }
        return Optional.empty();
    }

    /** Terms found in {@code text}, in order of first appearance, at most {@code limit}. */
    public List<GlossaryEntry> match(String text, int limit) {
        if (size == 0 || limit <= 0) {
            return List.of();
        }
        String[] words = words(text);
        Map<String, GlossaryEntry> found = new LinkedHashMap<>();
        int i = 0;
        while (i < words.length && found.size() < limit) {
            List<Term> candidates = byFirstWord.get(words[i].toLowerCase(Locale.ROOT));
            int consumed = 1;
            if (candidates != null) {
                for (Term t : candidates) {
                    if (matchesAt(words, i, t)) {
                        found.putIfAbsent(t.source().toLowerCase(Locale.ROOT), new GlossaryEntry(t.source(), t.target()));
                        consumed = t.words().length;
                        break;
                    }
                }
            }
            i += consumed;
        }
        return List.copyOf(found.values());
    }

    private static boolean matchesAt(String[] words, int at, Term t) {
        String[] tw = t.words();
        if (at + tw.length > words.length) {
            return false;
        }
        if (tw.length == 1) {
            String w = words[at];
            if (words.length == 1) {
                return wordMatches(w, tw[0], true); // the whole text is the term, e.g. a quest title
            }
            if (t.wholeOnly()) {
                return false;
            }
            // Mid-sentence and capitalised, but not part of a longer name ("Beam" in "Beam Optics").
            // A capitalised "The"/"A"/"Your" before it starts the sentence, not a longer name.
            return at > 0 && Character.isUpperCase(w.charAt(0)) && wordMatches(w, tw[0], true)
                    && !(capitalised(words, at - 1) && !SENTENCE_STARTERS.contains(words[at - 1].toLowerCase(Locale.ROOT)))
                    && !capitalised(words, at + 1);
        }
        for (int k = 0; k < tw.length; k++) {
            if (!wordMatches(words[at + k], tw[k], k == tw.length - 1)) {
                return false;
            }
        }
        return true;
    }

    /** Words that are capitalised because a sentence starts with them. */
    private static final Set<String> SENTENCE_STARTERS = Set.of(
            "the", "a", "an", "this", "that", "these", "those", "your", "each", "every", "any", "its",
            "their", "our", "my", "some", "one", "no", "use", "make", "craft", "place", "put", "build",
            "get", "find", "smelt", "grab", "bring", "insert");

    private static boolean capitalised(String[] words, int i) {
        return i >= 0 && i < words.length && Character.isUpperCase(words[i].charAt(0));
    }

    private static boolean wordMatches(String word, String termWord, boolean allowPlural) {
        if (word.equalsIgnoreCase(termWord)) {
            return true;
        }
        if (!allowPlural) {
            return false;
        }
        String w = word.toLowerCase(Locale.ROOT);
        if (w.endsWith("'s")) {
            w = w.substring(0, w.length() - 2); // possessive
        }
        String t = termWord.toLowerCase(Locale.ROOT);
        return w.equals(t) || w.equals(t + "s") || w.equals(t + "es") || (t.endsWith("y") && w.equals(t.substring(0, t.length() - 1) + "ies"));
    }

    /** Words: runs of letters, digits, apostrophes and inner hyphens. */
    static String[] words(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) || ((c == '\'' || c == '-') && !sb.isEmpty())) {
                sb.append(c);
            } else if (!sb.isEmpty()) {
                out.add(trimTrailingPunct(sb));
                sb.setLength(0);
            }
        }
        if (!sb.isEmpty()) {
            out.add(trimTrailingPunct(sb));
        }
        out.removeIf(String::isEmpty);
        return out.toArray(String[]::new);
    }

    private static String trimTrailingPunct(StringBuilder sb) {
        int end = sb.length();
        while (end > 0 && (sb.charAt(end - 1) == '\'' || sb.charAt(end - 1) == '-')) {
            end--;
        }
        return sb.substring(0, end);
    }

    private static boolean usable(String s, int minChars) {
        if (s == null) {
            return false;
        }
        String t = s.strip();
        return t.length() >= minChars && t.length() <= MAX_TERM_CHARS
                && t.indexOf('%') < 0 && t.indexOf('§') < 0 && t.indexOf('\n') < 0 && !t.contains("<|");
    }
}

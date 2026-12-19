package dev.ftbqtranslate.core.prompt;

import java.lang.Character.UnicodeScript;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The 53 languages PLaMo 3 Translate supports (model card), and what the translator needs to know
 * about each: its script, whether it separates words with spaces, and how many output tokens a
 * translation into it takes.
 *
 * <p>Languages outside this list are refused instead of attempted: asked for one (for example
 * {@code pt}, {@code tr}, {@code uk}, {@code cs}), the model answers in some other supported
 * language (Vietnamese, Italian, Hungarian, ...), measured on the 2B model.
 */
public final class Languages {

    /**
     * @param code          PFML code ({@code ja}, {@code zh-hans}, ...)
     * @param name          English name, for messages and logs
     * @param scripts       scripts the language is written in
     * @param noSpaces      words are not separated by spaces (joined lines get no space)
     * @param tokensPerChar output-token budget per source character (English source), measured
     *                      on PLaMo 3 2B with 1.5x headroom, at least 1
     */
    public record Language(String code, String name, Set<UnicodeScript> scripts, boolean noSpaces, double tokensPerChar) {

        /** Written in a Latin script, so it shares letters with English and most mod names. */
        public boolean latin() {
            return scripts.contains(UnicodeScript.LATIN);
        }

        /** The text has a letter in one of this language's scripts (kanji-only names count for Japanese). */
        public boolean usesScript(String text) {
            return scriptsOf(text).stream().anyMatch(scripts::contains);
        }

        /**
         * The text clearly contains this language's writing: kana for Japanese, Han without kana or
         * Hangul for Chinese, Hangul for Korean, otherwise a letter of one of its scripts.
         */
        public boolean writtenIn(String text) {
            Set<UnicodeScript> seen = scriptsOf(text);
            return switch (code) {
                case "ja" -> seen.contains(UnicodeScript.HIRAGANA) || seen.contains(UnicodeScript.KATAKANA);
                case "zh-hans", "zh-hant" -> seen.contains(UnicodeScript.HAN) && !seen.contains(UnicodeScript.HIRAGANA)
                        && !seen.contains(UnicodeScript.KATAKANA) && !seen.contains(UnicodeScript.HANGUL);
                case "ko" -> seen.contains(UnicodeScript.HANGUL);
                default -> seen.stream().anyMatch(scripts::contains);
            };
        }
    }

    private static final Map<String, Language> BY_CODE = new HashMap<>();

    static {
        Set<UnicodeScript> latin = EnumSet.of(UnicodeScript.LATIN);
        Set<UnicodeScript> cyrillic = EnumSet.of(UnicodeScript.CYRILLIC);
        Set<UnicodeScript> arabic = EnumSet.of(UnicodeScript.ARABIC);
        Set<UnicodeScript> devanagari = EnumSet.of(UnicodeScript.DEVANAGARI);
        add("ja", "Japanese", EnumSet.of(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA), true, 1.0);
        add("en", "English", latin, false, 1.0);
        add("zh-hans", "Chinese (Simplified)", EnumSet.of(UnicodeScript.HAN), true, 1.0);
        add("zh-hant", "Chinese (Traditional)", EnumSet.of(UnicodeScript.HAN), true, 1.0);
        add("ko", "Korean", EnumSet.of(UnicodeScript.HANGUL, UnicodeScript.HAN), false, 1.75);
        add("ar", "Arabic", arabic, false, 1.25);
        add("az", "Azerbaijani", latin, false, 1.25);
        add("be", "Belarusian", cyrillic, false, 1.5);
        add("bg", "Bulgarian", cyrillic, false, 1.5);
        add("bn", "Bengali", EnumSet.of(UnicodeScript.BENGALI), false, 3.25);
        add("ca", "Catalan", latin, false, 1.5);
        add("ceb", "Cebuano", latin, false, 1.0);
        add("de", "German", latin, false, 1.0);
        add("es", "Spanish", latin, false, 1.0);
        add("et", "Estonian", latin, false, 1.25);
        add("eu", "Basque", latin, false, 1.0);
        add("fa", "Persian", arabic, false, 1.5);
        add("fr", "French", latin, false, 1.0);
        add("gu", "Gujarati", EnumSet.of(UnicodeScript.GUJARATI), false, 6.75);
        add("he", "Hebrew", EnumSet.of(UnicodeScript.HEBREW), false, 1.5);
        add("hi", "Hindi", devanagari, false, 3.25);
        add("hr", "Croatian", latin, false, 1.0);
        add("hu", "Hungarian", latin, false, 1.25);
        add("hy", "Armenian", EnumSet.of(UnicodeScript.ARMENIAN), false, 2.5);
        add("id", "Indonesian", latin, false, 1.0);
        add("it", "Italian", latin, false, 1.0);
        add("jv", "Javanese", latin, false, 1.0);
        add("ka", "Georgian", EnumSet.of(UnicodeScript.GEORGIAN), false, 2.0);
        add("kk", "Kazakh", cyrillic, false, 3.0);
        add("km", "Khmer", EnumSet.of(UnicodeScript.KHMER), true, 5.5);
        add("lt", "Lithuanian", latin, false, 1.5);
        add("lv", "Latvian", latin, false, 1.0);
        add("ml", "Malayalam", EnumSet.of(UnicodeScript.MALAYALAM), false, 8.0);
        add("mr", "Marathi", devanagari, false, 2.5);
        add("ms", "Malay", latin, false, 1.0);
        add("my", "Burmese", EnumSet.of(UnicodeScript.MYANMAR), true, 8.5);
        add("ne", "Nepali", devanagari, false, 3.25);
        add("nl", "Dutch", latin, false, 1.0);
        add("pa", "Punjabi", EnumSet.of(UnicodeScript.GURMUKHI), false, 5.25);
        add("pl", "Polish", latin, false, 1.0);
        add("ru", "Russian", cyrillic, false, 1.25);
        add("si", "Sinhala", EnumSet.of(UnicodeScript.SINHALA), false, 8.0);
        add("sk", "Slovak", latin, false, 1.5);
        add("sl", "Slovenian", latin, false, 1.0);
        // the model writes Serbian in Latin script; Cyrillic Serbian is still Serbian
        add("sr", "Serbian", EnumSet.of(UnicodeScript.LATIN, UnicodeScript.CYRILLIC), false, 1.25);
        add("sw", "Swahili", latin, false, 1.25);
        add("ta", "Tamil", EnumSet.of(UnicodeScript.TAMIL), false, 4.0);
        add("te", "Telugu", EnumSet.of(UnicodeScript.TELUGU), false, 7.0);
        add("th", "Thai", EnumSet.of(UnicodeScript.THAI), true, 1.25);
        add("tl", "Tagalog", latin, false, 1.25);
        add("ur", "Urdu", arabic, false, 2.0);
        add("uz", "Uzbek", latin, false, 1.5);
        add("vi", "Vietnamese", latin, false, 1.5);
    }

    private Languages() {
    }

    private static void add(String code, String name, Set<UnicodeScript> scripts, boolean noSpaces, double tokensPerChar) {
        BY_CODE.put(code, new Language(code, name, Set.copyOf(scripts), noSpaces, tokensPerChar));
    }

    public static Optional<Language> get(String code) {
        return Optional.ofNullable(code == null ? null : BY_CODE.get(code));
    }

    public static boolean isSupported(String code) {
        return code != null && BY_CODE.containsKey(code);
    }

    /** Number of supported languages (53). */
    public static int count() {
        return BY_CODE.size();
    }

    /** Output tokens per source character for {@code code}; 1 for unknown codes. */
    public static double tokensPerChar(String code) {
        return get(code).map(Language::tokensPerChar).orElse(1.0);
    }

    /**
     * llama-server context per slot for translating into {@code code}: room for the prompt
     * (≤ ~400 tokens in a whole modpack) plus a long line's output. 1024 for most languages,
     * up to 8192 for Burmese. Costs little VRAM (2B: 2 slots x 8192 is ~200 MB more than x 1024).
     */
    public static int contextPerSlot(String code) {
        int need = (int) Math.ceil(512 + 512 * tokensPerChar(code));
        int ctx = 1024;
        while (ctx < need && ctx < 8192) {
            ctx *= 2;
        }
        return ctx;
    }

    public static boolean noSpaces(String code) {
        return get(code).map(Language::noSpaces).orElse(false);
    }

    /**
     * True when {@code text} is evidently already in the target language: it is written in the
     * target's script and has no letters of the source's. Never true when both languages share a
     * script (English and French), because that cannot be told from the letters.
     */
    public static boolean alreadyIn(String text, String sourceCode, String targetCode) {
        Optional<Language> target = get(targetCode);
        if (target.isEmpty() || !target.get().writtenIn(text)) {
            return false;
        }
        Optional<Language> source = get(sourceCode);
        if (source.isEmpty()) {
            return false;
        }
        if (source.get().scripts().stream().anyMatch(target.get().scripts()::contains)
                && !(isCjk(sourceCode) || isCjk(targetCode))) {
            return false;
        }
        return !source.get().writtenIn(text);
    }

    /** Japanese, Chinese and Korean share Han but tell themselves apart by kana and Hangul. */
    private static boolean isCjk(String code) {
        return code.equals("ja") || code.equals("ko") || code.startsWith("zh-");
    }

    /** Scripts of the letters in {@code text} (COMMON and INHERITED marks are ignored). */
    static Set<UnicodeScript> scriptsOf(String text) {
        Set<UnicodeScript> out = EnumSet.noneOf(UnicodeScript.class);
        text.codePoints().filter(Character::isLetter).forEach(cp -> {
            UnicodeScript s = UnicodeScript.of(cp);
            if (s != UnicodeScript.COMMON && s != UnicodeScript.INHERITED) {
                out.add(s);
            }
        });
        return out;
    }
}

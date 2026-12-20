package dev.questquill.core.display;

/**
 * Where a line of Japanese or Chinese text may wrap.
 *
 * <p>Minecraft wraps only at spaces, and at the very character that overflows when a line has
 * none. Translated text mixes the two: "鉄の原石を精錬すると Iron Ingot が手に入ります" wraps
 * at the last space, so either the line ends early, or "Iron" and "Ingot" land on different
 * lines. With these rules:
 * <ul>
 *   <li>a line may wrap between any two characters where one is CJK (kana, kanji, hanzi, CJK
 *       punctuation, full-width forms), except before closing punctuation and small kana
 *       (、。」ゃ...) and after opening punctuation (「（...);</li>
 *   <li>once the line has CJK text, a space between two Latin words does not break: a name like
 *       "Iron Ingot" moves to the next line whole. Only when nothing else fits is it split there,
 *       still better than in the middle of a word;</li>
 *   <li>text without CJK characters wraps exactly as before.</li>
 * </ul>
 * Korean is left out: it puts spaces between words, so wrapping at spaces is already right.
 *
 * <p>{@link Finder} follows Minecraft's per-line break finder one character at a time, so the
 * game side only asks it where the line should end.
 */
public final class LineBreaks {
    private LineBreaks() {
    }

    /** Kana, CJK ideographs, CJK punctuation and full-width forms. */
    public static boolean isWide(int cp) {
        return (cp >= 0x2E80 && cp <= 0x2FDF)     // CJK radicals, Kangxi radicals
                || (cp >= 0x3000 && cp <= 0x30FF) // CJK symbols and punctuation, hiragana, katakana
                || (cp >= 0x3190 && cp <= 0x31FF) // kanbun, bopomofo ext., CJK strokes, katakana ext.
                || (cp >= 0x3400 && cp <= 0x4DBF) // CJK ext. A
                || (cp >= 0x4E00 && cp <= 0x9FFF) // CJK unified ideographs
                || (cp >= 0xF900 && cp <= 0xFAFF) // CJK compatibility ideographs
                || (cp >= 0xFE30 && cp <= 0xFE4F) // CJK compatibility forms
                || (cp >= 0xFF00 && cp <= 0xFFEF) // full-width and half-width forms
                || (cp >= 0x20000 && cp <= 0x3FFFF); // CJK ext. B and later
    }

    /** Part of a Latin (or other space-separated) word. */
    public static boolean isWordChar(int cp) {
        return Character.isLetterOrDigit(cp) && !isWide(cp);
    }

    /** May not start a line: closing punctuation, small kana, prolonged sound mark. */
    static boolean noLineStart(int cp) {
        return switch (cp) {
            case '、', '。', '，', '．', '・', '：', '；', '？', '！', '‼', '⁇', '⁈', '⁉',
                 'ー', '〜', '～', '‐', '゠', '–', '々', '〻', 'ゝ', 'ゞ', 'ヽ', 'ヾ',
                 '」', '』', '）', '］', '｝', '〕', '〉', '》', '】', '〙', '〗', '〟', '’', '”', '»',
                 'ぁ', 'ぃ', 'ぅ', 'ぇ', 'ぉ', 'っ', 'ゃ', 'ゅ', 'ょ', 'ゎ', 'ゕ', 'ゖ',
                 'ァ', 'ィ', 'ゥ', 'ェ', 'ォ', 'ッ', 'ャ', 'ュ', 'ョ', 'ヮ', 'ヵ', 'ヶ',
                 '｡', '｣', '､', '･', 'ｧ', 'ｨ', 'ｩ', 'ｪ', 'ｫ', 'ｬ', 'ｭ', 'ｮ', 'ｯ', 'ｰ',
                 ')', ']', '}', ',', '.', ':', ';', '!', '?', '%' -> true;
            default -> cp >= 0x31F0 && cp <= 0x31FF; // small katakana extension
        };
    }

    /** May not end a line: opening punctuation. */
    static boolean noLineEnd(int cp) {
        return switch (cp) {
            case '「', '『', '（', '［', '｛', '〔', '〈', '《', '【', '〘', '〖', '〝', '‘', '“', '«',
                 '｢', '(', '[', '{' -> true;
            default -> false;
        };
    }

    /** A line may wrap between {@code prev} and {@code cur}, neither of them a space. */
    public static boolean canBreakBetween(int prev, int cur) {
        return (isWide(prev) || isWide(cur)) && !noLineStart(cur) && !noLineEnd(prev);
    }

    /**
     * Break opportunities of one line, fed the line's characters in order. {@code S} is the
     * game's text style, carried along because the next line starts with the style at the break.
     */
    public static final class Finder<S> {
        private int prev = -1;
        private boolean sawWide;
        private int pendingSpace = -1;
        private S pendingStyle;
        private int breakAt = -1;
        private S breakStyle;
        private int spareSpace = -1;
        private S spareStyle;

        /** The next character, before its width is added; may move the break opportunity. */
        public void accept(int index, int cp, S style) {
            if (pendingSpace >= 0) {
                // a space after a Latin word in CJK text: a break unless another Latin word follows
                if (!isWordChar(cp)) {
                    set(pendingSpace, pendingStyle);
                }
                pendingSpace = -1;
            }
            if (cp == ' ') {
                if (sawWide && isWordChar(prev)) {
                    pendingSpace = index;
                    pendingStyle = style;
                    spareSpace = index;
                    spareStyle = style;
                } else {
                    set(index, style);
                }
            } else if (prev >= 0 && prev != ' ' && canBreakBetween(prev, cp)) {
                set(index, style);
            }
            sawWide |= isWide(cp);
            prev = cp;
        }

        private void set(int index, S style) {
            breakAt = index;
            breakStyle = style;
        }

        /** Where to end the line when it overflows, or -1: at the overflowing character. */
        public int breakAt() {
            return breakAt >= 0 ? breakAt : spareSpace;
        }

        public S breakStyle() {
            return breakAt >= 0 ? breakStyle : spareStyle;
        }
    }
}

package dev.questquill.core.display;

import java.util.List;

/**
 * Characters that only say where a line may or may not wrap, and should not be seen: zero width
 * space, word joiner, zero width no-break space. Minecraft does not know them (it treats only
 * U+200C as empty) and draws the box its fallback font has for them, with "ZWSP" written in it.
 * Translation tools leave them inside words (Project Infinity's {@code ja_jp} has 22).
 *
 * <p>Joiners that change how letters are written (U+200C, U+200D) stay.
 */
public final class InvisibleSpaces {
    private InvisibleSpaces() {
    }

    /** {@code text} without them; the same object when it has none. */
    public static String drop(String text) {
        int n = text.length();
        int i = 0;
        while (i < n && !invisible(text.charAt(i))) {
            i++;
        }
        if (i == n) {
            return text;
        }
        StringBuilder sb = new StringBuilder(n).append(text, 0, i);
        for (; i < n; i++) {
            if (!invisible(text.charAt(i))) {
                sb.append(text.charAt(i));
            }
        }
        return sb.toString();
    }

    /** {@link #drop(String)} for every line. */
    public static List<String> drop(List<String> lines) {
        return lines.stream().map(InvisibleSpaces::drop).toList();
    }

    private static boolean invisible(char c) {
        return c == 0x200B || c == 0x2060 || c == 0xFEFF;
    }
}

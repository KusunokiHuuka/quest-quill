package dev.questquill.core.markup;

import dev.questquill.core.display.LineBreaks;

import java.util.List;
import java.util.regex.Matcher;

/**
 * Drops spaces the model leaves between Japanese or Chinese words: translating an English name
 * word by word ("Electric Blast Furnace metal"), it sometimes keeps the spaces ("電気 溶鉱炉 金属").
 *
 * <p>A run of ASCII spaces goes when the nearest real characters on both sides are CJK; tags are
 * looked through, so "電気 &lt;1&gt;溶鉱炉&lt;/1&gt;" counts too. Spaces next to Latin text or digits
 * ("Iron Ingot を", "2 個") and full-width spaces stay, and so do the spaces inside names that
 * were put back exactly ({@code keep}): an official name keeps its own spelling.
 */
public final class CjkSpaces {
    private CjkSpaces() {
    }

    /**
     * @param keep spans {start, end} of {@code text} to leave as they are (restored names); their
     *             characters still count as the neighbours of a space outside them
     */
    public static String drop(String text, TagSyntax syntax, List<int[]> keep) {
        if (text.indexOf(' ') < 0) {
            return text;
        }
        int n = text.length();
        boolean[] inTag = new boolean[n];
        Matcher m = syntax.pattern().matcher(text);
        while (m.find()) {
            for (int i = m.start(); i < m.end(); i++) {
                inTag[i] = true;
            }
        }
        boolean[] kept = new boolean[n];
        for (int[] span : keep) {
            for (int i = span[0]; i < span[1]; i++) {
                kept[i] = true;
            }
        }
        StringBuilder sb = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            if (text.charAt(i) != ' ' || inTag[i] || kept[i]) {
                sb.append(text.charAt(i));
                i++;
                continue;
            }
            int j = i;
            while (j < n && text.charAt(j) == ' ' && !inTag[j] && !kept[j]) {
                j++;
            }
            int left = i - 1;
            while (left >= 0 && inTag[left]) {
                left--;
            }
            int right = j;
            while (right < n && inTag[right]) {
                right++;
            }
            boolean drop = left >= 0 && right < n
                    && cjk(text.codePointBefore(left + 1)) && cjk(text.codePointAt(right));
            if (!drop) {
                sb.append(text, i, j);
            }
            i = j;
        }
        return sb.toString();
    }

    private static boolean cjk(int cp) {
        return cp != 0x3000 && LineBreaks.isWide(cp);
    }
}

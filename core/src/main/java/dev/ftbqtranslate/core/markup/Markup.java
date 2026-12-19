package dev.ftbqtranslate.core.markup;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/**
 * Classifies FTB Quests text lines the way {@code dev.ftb.mods.ftbquests.util.TextUtils#parseRawText}
 * does (FTB Quests 2101), and parses the translatable ones.
 */
public final class Markup {
    private Markup() {
    }

    public enum Kind {
        /** Not sent to the model: blank, image, page break, link, custom component, unparsable, or no Latin letters. */
        PASSTHROUGH,
        LEGACY,
        JSON
    }

    /** A classified line. {@code marked} is null for {@link Kind#PASSTHROUGH}. */
    public record Parsed(Kind kind, MarkedLine marked) {
        public boolean translatable() {
            return marked != null;
        }
    }

    private static final Parsed PASS = new Parsed(Kind.PASSTHROUGH, null);

    public static Parsed parse(String line, TagSyntax syntax) {
        if (line == null) {
            return PASS;
        }
        String t = line.trim();
        if (t.isEmpty()
                || (t.startsWith("{image:") && t.endsWith("}"))
                || (t.startsWith("{open_url:") && t.endsWith("}"))
                || t.equals("{@pagebreak}")) {
            return PASS;
        }
        MarkedLine marked;
        Kind kind;
        if ((t.startsWith("[") && t.endsWith("]")) || (t.startsWith("{") && t.endsWith("}"))) {
            try {
                JsonElement json = JsonParser.parseString(t);
                if (json.isJsonObject() && json.getAsJsonObject().has("ftb:custom")) {
                    return PASS;
                }
                marked = JsonLine.parse(json, syntax);
                kind = Kind.JSON;
            } catch (RuntimeException e) {
                // FTB shows an error component for these; nothing to translate.
                return PASS;
            }
        } else {
            marked = LegacyLine.parse(line, syntax);
            kind = Kind.LEGACY;
        }
        return hasLatinLetter(marked.plainText()) ? new Parsed(kind, marked) : PASS;
    }

    /** Readable text of a line (no codes, no tags), or the line itself when it is not translatable. */
    public static String plainTextOf(String line, TagSyntax syntax) {
        Parsed p = parse(line, syntax);
        return p.translatable() ? p.marked().plainText() : "";
    }

    private static boolean hasLatinLetter(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                return true;
            }
        }
        return false;
    }
}

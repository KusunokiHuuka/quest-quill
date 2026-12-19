package dev.ftbqtranslate.core.ftbq;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal reader for FTB Quests lang files ({@code config/ftbquests/quests/lang/en_us.snbt}):
 * a compound of {@code key: "string"} and {@code key: ["string", ...]}, values in file order.
 * Used by tools and tests; the game reads these files through FTB Quests itself.
 */
public final class SnbtLangReader {
    private final String s;
    private int i;

    private SnbtLangReader(String s) {
        this.s = s;
    }

    public static Map<String, List<String>> read(String text) {
        return new SnbtLangReader(text).compound();
    }

    private Map<String, List<String>> compound() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        expect('{');
        while (true) {
            skip();
            if (peek() == '}') {
                i++;
                return out;
            }
            String key = key();
            skip();
            expect(':');
            skip();
            if (peek() == '[') {
                i++;
                List<String> list = new ArrayList<>();
                while (true) {
                    skip();
                    if (peek() == ']') {
                        i++;
                        break;
                    }
                    list.add(string());
                }
                out.put(key, list);
            } else {
                out.put(key, List.of(string()));
            }
        }
    }

    private String key() {
        if (peek() == '"' || peek() == '\'') {
            return string();
        }
        int start = i;
        while (i < s.length() && ":".indexOf(s.charAt(i)) < 0 && !Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return s.substring(start, i);
    }

    private String string() {
        char q = s.charAt(i++);
        if (q != '"' && q != '\'') {
            throw new IllegalStateException("expected string at " + (i - 1));
        }
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '\\') {
                sb.append(s.charAt(i++));
            } else if (c == q) {
                break;
            } else {
                sb.append(c);
            }
        }
        skipComma();
        return sb.toString();
    }

    private void skip() {
        while (i < s.length() && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == ',')) {
            i++;
        }
    }

    private void skipComma() {
        skip();
    }

    private char peek() {
        return s.charAt(i);
    }

    private void expect(char c) {
        skip();
        if (s.charAt(i) != c) {
            throw new IllegalStateException("expected " + c + " at " + i + " got " + s.charAt(i));
        }
        i++;
    }
}

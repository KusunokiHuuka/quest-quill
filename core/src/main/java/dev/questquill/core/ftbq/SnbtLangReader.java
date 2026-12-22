package dev.questquill.core.ftbq;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal reader for FTB Quests lang files ({@code config/ftbquests/quests/lang/en_us.snbt}):
 * a compound of {@code key: "string"} and {@code key: ["string", ...]}, values in file order.
 * {@code #} and {@code //} start a comment. Reads the player's overrides (and files for tools and
 * tests); the pack's own files the game reads through FTB Quests itself.
 */
public final class SnbtLangReader {
    private final String s;
    private int i;
    /** Where the first string that runs over a line end starts, or -1: likely a missing quote. */
    private int multiline = -1;

    /** The text is not a valid lang file. */
    public static final class SyntaxException extends RuntimeException {
        /** The line the mistake is on, or near; from 1. */
        public final int line;

        SyntaxException(int line, String message) {
            super("line " + line + ": " + message);
            this.line = line;
        }
    }

    private SnbtLangReader(String s) {
        this.s = s;
    }

    public static Map<String, List<String>> read(String text) {
        SnbtLangReader r = new SnbtLangReader(text);
        try {
            return r.compound();
        } catch (IllegalStateException | IndexOutOfBoundsException e) {
            if (r.multiline >= 0) {
                throw new SyntaxException(r.lineAt(r.multiline), "missing closing quote");
            }
            throw new SyntaxException(r.lineAt(r.i),
                    e instanceof IllegalStateException ? e.getMessage() : "unexpected end of file");
        }
    }

    private int lineAt(int pos) {
        return 1 + (int) s.substring(0, Math.min(pos, s.length())).chars().filter(c -> c == '\n').count();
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
        int start = i;
        char q = s.charAt(i);
        if (q != '"' && q != '\'') {
            throw new IllegalStateException("expected a quoted text, got " + q);
        }
        i++;
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '\\') {
                char e = s.charAt(i++);
                sb.append(switch (e) { // as FTB Library
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    case 'b' -> '\b';
                    case 'f' -> '\f';
                    default -> e;
                });
            } else if (c == q) {
                break;
            } else {
                if (c == '\n' && multiline < 0) {
                    multiline = start;
                }
                sb.append(c);
            }
        }
        skipComma();
        return sb.toString();
    }

    private void skip() {
        while (i < s.length()) {
            if (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == ',') {
                i++;
            } else if (s.charAt(i) == '#' || s.startsWith("//", i)) {
                int end = s.indexOf('\n', i); // a comment
                i = end < 0 ? s.length() : end;
            } else {
                return;
            }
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
            throw new IllegalStateException("expected " + c + ", got " + s.charAt(i));
        }
        i++;
    }
}

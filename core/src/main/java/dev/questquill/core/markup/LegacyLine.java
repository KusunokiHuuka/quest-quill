package dev.questquill.core.markup;

import java.util.ArrayList;
import java.util.List;

/**
 * A line in FTB Library's legacy text syntax (what FTB Quests uses for plain lines):
 * <ul>
 *   <li>{@code &x} / {@code §x} formatting codes ({@code 0-9 a-f k-o r}, FTB's {@code z}) and
 *       {@code &#RRGGBB} hex colours;</li>
 *   <li>{@code \x} escapes ({@code \&}, {@code \{}, {@code \n}, ...), kept verbatim as atoms;</li>
 *   <li>real line breaks, kept as atoms so paragraphs stay apart;</li>
 *   <li>{@code {...}} substitutions (translation keys, links), kept verbatim as atoms.</li>
 * </ul>
 *
 * <p>The line is split into segments: a segment starts after a run of codes and lasts until the
 * next code. A segment is styled when any code is active since the last {@code &r}.
 *
 * <p>Rebuilding re-emits each segment's codes. When the translation keeps a segment right after
 * the segment that preceded it in the source, the original codes are emitted verbatim, so an
 * unchanged translation reproduces the source exactly. When the order changed, the codes are
 * recomputed from the segment's cumulative style.
 */
public final class LegacyLine extends MarkedLine {
    private static final String RESET = "&r";

    /** Item of segment content: text (as displayed) or an atom index. */
    private sealed interface Item permits TextItem, AtomItem {
    }

    private record TextItem(String text) implements Item {
    }

    private record AtomItem(int atomIndex) implements Item {
    }

    private record Atom(String raw, String display) {
    }

    /**
     * @param leadingCodes codes right before this segment, verbatim
     * @param cumulative   codes active since the last reset, concatenated; empty means unstyled
     */
    private record Seg(String leadingCodes, String cumulative, List<Item> content) {
        boolean styled() {
            return !cumulative.isEmpty();
        }
    }

    private final List<Seg> segs;
    private final List<Atom> atoms;
    private final String trailingCodes;
    /** Styled id - 1 -> segment index. */
    private final int[] segOfStyled;
    /** Segment index -> styled id, or 0 for plain. */
    private final int[] styledOfSeg;
    /** Plain segment indices, in source order. */
    private final int[] plainSegs;
    /** One styled segment and nothing else: no tags needed, the style wraps the whole translation. */
    private final boolean uniform;

    private final String source;
    private final String strippedSource;
    private final String plainText;

    private LegacyLine(TagSyntax syntax, List<Seg> segs, List<Atom> atoms, String trailingCodes) {
        super(syntax);
        this.segs = segs;
        this.atoms = atoms;
        this.trailingCodes = trailingCodes;
        this.uniform = segs.size() == 1 && segs.get(0).styled();

        int styled = 0;
        for (Seg s : segs) {
            if (s.styled() && !uniform) {
                styled++;
            }
        }
        this.segOfStyled = new int[styled];
        this.styledOfSeg = new int[segs.size()];
        List<Integer> plain = new ArrayList<>();
        int next = 1;
        for (int i = 0; i < segs.size(); i++) {
            if (segs.get(i).styled() && !uniform) {
                segOfStyled[next - 1] = i;
                styledOfSeg[i] = next++;
            } else {
                plain.add(i);
            }
        }
        this.plainSegs = plain.stream().mapToInt(Integer::intValue).toArray();

        StringBuilder src = new StringBuilder();
        StringBuilder stripped = new StringBuilder();
        StringBuilder readable = new StringBuilder();
        for (int i = 0; i < segs.size(); i++) {
            int id = styledOfSeg[i];
            if (id != 0) {
                src.append(syntax.open(id));
            }
            for (Item item : segs.get(i).content()) {
                if (item instanceof TextItem t) {
                    src.append(t.text());
                    stripped.append(t.text());
                    readable.append(t.text());
                } else {
                    AtomItem a = (AtomItem) item;
                    String tag = syntax.atom(atomId(a.atomIndex()));
                    src.append(tag);
                    stripped.append(tag);
                    readable.append(atoms.get(a.atomIndex()).display());
                }
            }
            if (id != 0) {
                src.append(syntax.close(id));
            }
        }
        this.source = src.toString();
        this.strippedSource = stripped.toString();
        this.plainText = readable.toString();
    }

    private int atomId(int atomIndex) {
        return segOfStyled.length + 1 + atomIndex;
    }

    // ------------------------------------------------------------------ parsing

    public static LegacyLine parse(String line, TagSyntax syntax) {
        Parser p = new Parser();
        int n = line.length();
        int i = 0;
        while (i < n) {
            char c = line.charAt(i);
            String code = codeAt(line, i);
            if (code != null) {
                p.code(code);
                i += code.length();
            } else if (c == '\\' && i + 1 < n) {
                char e = line.charAt(i + 1);
                if (e == 'u' && i + 6 <= n && isHex(line, i + 2, i + 6)) {
                    // FTB unescapes backslash-u escapes before parsing
                    p.atom(line.substring(i, i + 6), String.valueOf((char) Integer.parseInt(line.substring(i + 2, i + 6), 16)));
                    i += 6;
                } else if (Character.isLetterOrDigit(e)) {
                    p.atom(line.substring(i, i + 2), e == 'n' ? " " : ""); // \n line break, or unknown: verbatim
                    i += 2;
                } else {
                    p.text(e); // \& \{ \} \\ ...: the character itself, re-escaped on rebuild
                    i += 2;
                }
            } else if (c == '\n' || c == '\r') {
                // a real line break (paragraphs in one line): kept, the model would join them
                int end = i + 1;
                while (end < n && (line.charAt(end) == '\n' || line.charAt(end) == '\r')) {
                    end++;
                }
                p.atom(line.substring(i, end), " ");
                i = end;
            } else if (c == '{' && line.indexOf('}', i + 1) > i) {
                int end = line.indexOf('}', i + 1);
                p.atom(line.substring(i, end + 1), "");
                i = end + 1;
            } else {
                p.text(c);
                i++;
            }
        }
        return p.finish(syntax);
    }

    /**
     * A line cut at its line breaks. Each text is a line of its own: the codes active where it
     * starts are repeated in front of it, so {@code "&aOne\\n\\nTwo&r"} gives {@code "&aOne"} and
     * {@code "&aTwo&r"}.
     *
     * @param breaks what stood between the texts, verbatim; one less than {@code texts}
     */
    public record Paragraphs(List<String> texts, List<String> breaks) {

        /** One line again, from the texts or their translations. Styles do not run into the next text. */
        public String join(List<String> translated) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < translated.size(); i++) {
                String t = translated.get(i);
                sb.append(t);
                if (i < breaks.size()) {
                    if (!codesAtEnd(t).isEmpty()) {
                        sb.append(RESET);
                    }
                    sb.append(breaks.get(i));
                }
            }
            return sb.toString();
        }
    }

    /** Cuts {@code line} at its line breaks, real ones and {@code \n}. */
    public static Paragraphs paragraphs(String line) {
        List<String> texts = new ArrayList<>();
        List<String> breaks = new ArrayList<>();
        String active = "";
        String prefix = "";
        int start = 0;
        int i = 0;
        while (i < line.length()) {
            int end = breakEnd(line, i);
            if (end == i) {
                String code = codeAt(line, i);
                if (code != null) {
                    active = applyCodes(active, List.of(code));
                }
                i = next(line, i, code);
                continue;
            }
            for (int e = end; e < line.length(); end = e) {
                // the whole run, with the spaces in it and after it (an indented paragraph)
                e = Character.isWhitespace(line.charAt(e)) ? e + 1 : breakEnd(line, e);
                if (e == end) {
                    break;
                }
            }
            texts.add(prefix + line.substring(start, i));
            breaks.add(line.substring(i, end));
            prefix = active;
            start = end;
            i = end;
        }
        texts.add(prefix + line.substring(start));
        return new Paragraphs(List.copyOf(texts), List.copyOf(breaks));
    }

    /** The end of the line break at {@code i}, or {@code i} when there is none. */
    private static int breakEnd(String line, int i) {
        char c = line.charAt(i);
        if (c == '\n' || c == '\r') {
            return i + 1;
        }
        return line.startsWith("\\n", i) ? i + 2 : i;
    }

    /** Past the code, escape, substitution or character at {@code i}, as {@link #parse} reads them. */
    private static int next(String line, int i, String code) {
        if (code != null) {
            return i + code.length();
        }
        char c = line.charAt(i);
        if (c == '\\') {
            return Math.min(line.length(), i + 2);
        }
        int close = c == '{' ? line.indexOf('}', i + 1) : -1;
        return close > i ? close + 1 : i + 1;
    }

    /** The codes still active after the line's last character. */
    private static String codesAtEnd(String line) {
        String active = "";
        int i = 0;
        while (i < line.length()) {
            String code = codeAt(line, i);
            if (code != null) {
                active = applyCodes(active, List.of(code));
            }
            i = next(line, i, code);
        }
        return active;
    }

    /** Accumulates segments while scanning a line. */
    private static final class Parser {
        private final List<Seg> segs = new ArrayList<>();
        private final List<Atom> atoms = new ArrayList<>();
        private final List<String> pending = new ArrayList<>();
        private final StringBuilder text = new StringBuilder();
        private String cumulative = "";
        private List<Item> content;

        void code(String code) {
            if (content != null) {
                flushText();
                content = null;
            }
            pending.add(code);
        }

        void text(char c) {
            open();
            text.append(c);
        }

        void atom(String raw, String display) {
            open();
            flushText();
            content.add(new AtomItem(atoms.size()));
            atoms.add(new Atom(raw, display));
        }

        private void open() {
            if (content == null) {
                String leading = String.join("", pending);
                cumulative = applyCodes(cumulative, pending);
                pending.clear();
                content = new ArrayList<>();
                segs.add(new Seg(leading, cumulative, content));
            }
        }

        private void flushText() {
            if (!text.isEmpty()) {
                content.add(new TextItem(text.toString()));
                text.setLength(0);
            }
        }

        LegacyLine finish(TagSyntax syntax) {
            if (content != null) {
                flushText();
            }
            List<Seg> frozen = segs.stream()
                    .map(s -> new Seg(s.leadingCodes(), s.cumulative(), List.copyOf(s.content())))
                    .toList();
            return new LegacyLine(syntax, frozen, List.copyOf(atoms), String.join("", pending));
        }
    }

    /** The formatting code starting at {@code i}, or null. */
    private static String codeAt(String line, int i) {
        char c = line.charAt(i);
        if ((c != '&' && c != '§') || i + 1 >= line.length()) {
            return null;
        }
        char k = line.charAt(i + 1);
        if (k == '#' && i + 8 <= line.length() && isHex(line, i + 2, i + 8)) {
            return line.substring(i, i + 8);
        }
        return isCodeChar(k) ? line.substring(i, i + 2) : null;
    }

    private static boolean isCodeChar(char k) {
        char l = Character.toLowerCase(k);
        return (l >= '0' && l <= '9') || (l >= 'a' && l <= 'f') || (l >= 'k' && l <= 'o') || l == 'r' || l == 'z';
    }

    private static boolean isHex(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            if (Character.digit(s.charAt(i), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isReset(String code) {
        return code.length() == 2 && Character.toLowerCase(code.charAt(1)) == 'r';
    }

    private static String applyCodes(String cumulative, List<String> codes) {
        StringBuilder sb = new StringBuilder(cumulative);
        for (String code : codes) {
            if (isReset(code)) {
                sb.setLength(0);
            } else {
                sb.append(code);
            }
        }
        return sb.toString();
    }

    /**
     * How the line renders: (active codes, text) runs, adjacent runs with the same codes merged.
     * Two lines with equal runs look the same in game.
     */
    static List<java.util.Map.Entry<String, String>> renderRuns(String line) {
        LegacyLine l = parse(line, TagSyntax.ANGLE);
        List<java.util.Map.Entry<String, String>> out = new ArrayList<>();
        for (Seg seg : l.segs) {
            StringBuilder sb = new StringBuilder();
            for (Item item : seg.content()) {
                if (item instanceof TextItem t) {
                    sb.append(t.text());
                } else {
                    sb.append(l.atoms.get(((AtomItem) item).atomIndex()).raw());
                }
            }
            if (!out.isEmpty() && out.get(out.size() - 1).getKey().equals(seg.cumulative())) {
                var prev = out.remove(out.size() - 1);
                out.add(java.util.Map.entry(seg.cumulative(), prev.getValue() + sb));
            } else {
                out.add(java.util.Map.entry(seg.cumulative(), sb.toString()));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ MarkedLine

    @Override
    public String source() {
        return source;
    }

    @Override
    public String strippedSource() {
        return strippedSource;
    }

    @Override
    public String plainText() {
        return plainText;
    }

    @Override
    public boolean uniformlyStyled() {
        return uniform;
    }

    @Override
    public int styledCount() {
        return segOfStyled.length;
    }

    @Override
    public int atomCount() {
        return atoms.size();
    }

    @Override
    public String rebuild(List<Segment> segments) {
        StringBuilder out = new StringBuilder();
        String active = "";
        int last = -1;
        int plainCursor = 0;

        if (uniform) {
            Seg only = segs.get(0);
            out.append(only.leadingCodes());
            for (Segment s : segments) {
                appendContent(out, s);
            }
            return out.append(trailingCodes).toString();
        }

        for (Segment s : segments) {
            if (s.isPlain()) {
                int segIdx = plainCursor < plainSegs.length ? plainSegs[plainCursor] : -1;
                plainCursor++;
                if (segIdx >= 0 && segIdx == last + 1) {
                    out.append(segs.get(segIdx).leadingCodes());
                } else if (!active.isEmpty()) {
                    out.append(RESET);
                }
                active = "";
                last = segIdx >= 0 ? segIdx : -2;
            } else {
                int segIdx = segOfStyled[s.styleId() - 1];
                Seg seg = segs.get(segIdx);
                if (segIdx == last + 1) {
                    out.append(seg.leadingCodes());
                } else if (!active.isEmpty() && seg.cumulative().startsWith(active)) {
                    out.append(seg.cumulative(), active.length(), seg.cumulative().length());
                } else {
                    if (!active.isEmpty()) {
                        out.append(RESET);
                    }
                    out.append(seg.cumulative());
                }
                active = seg.cumulative();
                last = segIdx;
            }
            appendContent(out, s);
        }
        if (last == segs.size() - 1) {
            out.append(trailingCodes);
        }
        return out.toString();
    }

    @Override
    public String rebuildStripped(List<Segment> segments) {
        StringBuilder out = new StringBuilder();
        for (Segment s : segments) {
            appendContent(out, s);
        }
        return out.toString();
    }

    private void appendContent(StringBuilder out, Segment s) {
        for (Segment.Inline in : s.content()) {
            if (in instanceof Segment.Text t) {
                escapeInto(out, t.text());
            } else {
                out.append(atoms.get(((Segment.Atom) in).id() - segOfStyled.length - 1).raw());
            }
        }
    }

    /**
     * Escapes text so FTB's parser shows it literally: {@code &} and {@code §} would start a code
     * (or be an error before whitespace), braces a substitution, backslash an escape.
     */
    static void escapeInto(StringBuilder out, String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\', '{', '}' -> out.append('\\').append(c);
                case '&', '§' -> {
                    out.append('\\').append(c);
                    // Pack authors write "\&\ ": FTB is strict about whitespace after '&'.
                    if (i + 1 < text.length() && text.charAt(i + 1) == ' ') {
                        out.append("\\ ");
                        i++;
                    }
                }
                case '\r', '\n' -> out.append(' ');
                default -> out.append(c);
            }
        }
    }
}

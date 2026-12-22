package dev.questquill.core.markup;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A line holding a JSON text component ({@code [...]} or {@code {...}}).
 *
 * <p>The component tree is flattened into leaves with their effective (inherited) style. Adjacent
 * text leaves with the same style merge into one run. The model sees the whole line as one
 * sentence ({@code See the <1>guide page</1> for details.}), so word order can change freely; each
 * tag gets its run's style back, including click and hover events. Non-text components
 * ({@code translate}, {@code keybind}, ...) are atoms and are copied unchanged.
 *
 * <p>When every text run is styled (a gray italic line with one link in it), the style covering
 * the most characters becomes the base: its runs go untagged and get the base style back, so
 * the model sees {@code See the <1>guide</1>.} rather than three tags.
 *
 * <p>The rebuilt component is {@code ["", run, run, ...]}: an unstyled root, so every run carries
 * its own full style. It renders the same as the source but is not byte-identical to it.
 */
public final class JsonLine extends MarkedLine {
    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    static final Set<String> STYLE_KEYS = Set.of(
            "color", "bold", "italic", "underlined", "strikethrough", "obfuscated",
            "font", "insertion", "clickEvent", "hoverEvent", "shadow_color",
            "click_event", "hover_event");

    /** A text run (text != null) or an atom (content != null), with its effective style. */
    record Leaf(JsonObject style, String text, JsonObject content) {
        boolean isText() {
            return text != null;
        }

        /** The leaf as a standalone component. */
        JsonObject toComponent(String withText) {
            JsonObject o = new JsonObject();
            if (content != null) {
                for (Map.Entry<String, JsonElement> e : content.entrySet()) {
                    o.add(e.getKey(), e.getValue().deepCopy());
                }
            } else {
                o.addProperty("text", withText);
            }
            for (Map.Entry<String, JsonElement> e : style.entrySet()) {
                o.add(e.getKey(), e.getValue().deepCopy());
            }
            return o;
        }
    }

    private final List<Leaf> leaves;
    /** Styled id - 1 -> leaf index. */
    private final int[] leafOfStyled;
    /** Atom index -> leaf index. */
    private final int[] leafOfAtom;
    /** A single styled text run and nothing else: no tags, the style wraps the translation. */
    private final boolean uniform;
    /** Style of untagged text; empty when the line has unstyled text. */
    private final JsonObject baseStyle;

    private final String source;
    private final String strippedSource;
    private final String plainText;

    private JsonLine(TagSyntax syntax, List<Leaf> leaves) {
        super(syntax);
        this.leaves = leaves;
        this.uniform = leaves.size() == 1 && leaves.get(0).isText() && leaves.get(0).style().size() != 0;
        this.baseStyle = uniform ? new JsonObject() : baseStyle(leaves);

        List<Integer> styled = new ArrayList<>();
        List<Integer> atoms = new ArrayList<>();
        for (int i = 0; i < leaves.size(); i++) {
            Leaf l = leaves.get(i);
            if (!l.isText()) {
                atoms.add(i);
            } else if (isTagged(l)) {
                styled.add(i);
            }
        }
        this.leafOfStyled = styled.stream().mapToInt(Integer::intValue).toArray();
        this.leafOfAtom = atoms.stream().mapToInt(Integer::intValue).toArray();

        StringBuilder src = new StringBuilder();
        StringBuilder stripped = new StringBuilder();
        StringBuilder readable = new StringBuilder();
        int nextStyled = 1;
        int nextAtom = leafOfStyled.length + 1;
        for (Leaf l : leaves) {
            if (!l.isText()) {
                String tag = syntax.atom(nextAtom++);
                src.append(tag);
                stripped.append(tag);
                readable.append(atomDisplay(l.content()));
            } else if (isTagged(l)) {
                int id = nextStyled++;
                src.append(syntax.open(id)).append(l.text()).append(syntax.close(id));
                stripped.append(l.text());
                readable.append(l.text());
            } else {
                src.append(l.text());
                stripped.append(l.text());
                readable.append(l.text());
            }
        }
        this.source = src.toString();
        this.strippedSource = stripped.toString();
        this.plainText = readable.toString();
    }

    private boolean isTagged(Leaf l) {
        return !uniform && l.style().size() != 0 && !l.style().equals(baseStyle);
    }

    /** The style covering the most text, if no text is unstyled; otherwise empty. */
    private static JsonObject baseStyle(List<Leaf> leaves) {
        java.util.Map<JsonObject, Integer> chars = new java.util.LinkedHashMap<>();
        for (Leaf l : leaves) {
            if (l.isText()) {
                if (l.style().size() == 0) {
                    return new JsonObject();
                }
                chars.merge(l.style(), l.text().length(), Integer::sum);
            }
        }
        return chars.entrySet().stream().max(java.util.Map.Entry.comparingByValue())
                .map(java.util.Map.Entry::getKey).orElseGet(JsonObject::new);
    }

    /** Untagged text as a component: a plain string, or with the base style. */
    private JsonElement plain(String text) {
        if (baseStyle.size() == 0) {
            return new JsonPrimitive(text);
        }
        return new Leaf(baseStyle, text, null).toComponent(text);
    }

    private static String atomDisplay(JsonObject content) {
        if (content.has("fallback") && content.get("fallback").isJsonPrimitive()) {
            return content.get("fallback").getAsString();
        }
        return content.has("text") ? " " : ""; // a line break
    }

    // ------------------------------------------------------------------ parsing

    public static JsonLine parse(JsonElement root, TagSyntax syntax) {
        return new JsonLine(syntax, mergeRuns(flatten(root)));
    }

    /** Flattens a component into leaves with their effective style, empty texts dropped. */
    static List<Leaf> flatten(JsonElement root) {
        List<Leaf> out = new ArrayList<>();
        flatten(root, new JsonObject(), out);
        return out;
    }

    private static void flatten(JsonElement e, JsonObject inherited, List<Leaf> out) {
        if (e == null || e.isJsonNull()) {
            return;
        }
        if (e.isJsonPrimitive()) {
            addText(e.getAsString(), inherited, out);
        } else if (e.isJsonArray()) {
            JsonArray arr = e.getAsJsonArray();
            if (arr.isEmpty()) {
                return;
            }
            // Vanilla: the first element is the parent, the rest are appended to it and inherit its style.
            JsonElement first = arr.get(0);
            flatten(first, inherited, out);
            JsonObject childStyle = merge(inherited, ownStyle(first));
            for (int i = 1; i < arr.size(); i++) {
                flatten(arr.get(i), childStyle, out);
            }
        } else {
            JsonObject obj = e.getAsJsonObject();
            JsonObject style = merge(inherited, ownStyle(obj));
            if (obj.has("text")) {
                addText(obj.get("text").getAsString(), style, out);
            } else {
                JsonObject content = new JsonObject();
                for (Map.Entry<String, JsonElement> en : obj.entrySet()) {
                    if (!STYLE_KEYS.contains(en.getKey()) && !en.getKey().equals("extra")) {
                        content.add(en.getKey(), en.getValue().deepCopy());
                    }
                }
                if (content.size() != 0 && !(content.size() == 1 && content.has("type"))) {
                    out.add(new Leaf(style, null, content));
                }
            }
            if (obj.has("extra") && obj.get("extra").isJsonArray()) {
                for (JsonElement child : obj.getAsJsonArray("extra")) {
                    flatten(child, style, out);
                }
            }
        }
    }

    private static void addText(String text, JsonObject style, List<Leaf> out) {
        // line breaks are atoms of their own: the model would join the paragraphs
        int pos = 0;
        while (pos < text.length()) {
            boolean breaks = isBreak(text.charAt(pos));
            int end = pos + 1;
            while (end < text.length() && isBreak(text.charAt(end)) == breaks) {
                end++;
            }
            String part = text.substring(pos, end);
            if (breaks) {
                JsonObject content = new JsonObject();
                content.addProperty("text", part);
                out.add(new Leaf(style, null, content));
            } else {
                out.add(new Leaf(style, part, null));
            }
            pos = end;
        }
    }

    private static boolean isBreak(char c) {
        return c == '\n' || c == '\r';
    }

    /** Style keys set on this element itself (for an array, on its first element). */
    private static JsonObject ownStyle(JsonElement e) {
        if (e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            return a.isEmpty() ? new JsonObject() : ownStyle(a.get(0));
        }
        JsonObject s = new JsonObject();
        if (e.isJsonObject()) {
            for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                if (STYLE_KEYS.contains(en.getKey())) {
                    s.add(en.getKey(), en.getValue().deepCopy());
                }
            }
        }
        return s;
    }

    private static JsonObject merge(JsonObject parent, JsonObject child) {
        if (child.size() == 0) {
            return parent;
        }
        JsonObject m = parent.deepCopy();
        for (Map.Entry<String, JsonElement> en : child.entrySet()) {
            m.add(en.getKey(), en.getValue());
        }
        return m;
    }

    /** Merges adjacent text leaves that have equal style. */
    static List<Leaf> mergeRuns(List<Leaf> leaves) {
        List<Leaf> out = new ArrayList<>();
        for (Leaf l : leaves) {
            if (!out.isEmpty()) {
                Leaf prev = out.get(out.size() - 1);
                if (prev.isText() && l.isText() && prev.style().equals(l.style())) {
                    out.set(out.size() - 1, new Leaf(prev.style(), prev.text() + l.text(), null));
                    continue;
                }
            }
            out.add(l);
        }
        return List.copyOf(out);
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
        return leafOfStyled.length;
    }

    @Override
    public int atomCount() {
        return leafOfAtom.length;
    }

    @Override
    public String rebuild(List<Segment> segments) {
        if (uniform) {
            StringBuilder sb = new StringBuilder();
            for (Segment s : segments) {
                appendText(sb, s);
            }
            return GSON.toJson(leaves.get(0).toComponent(sb.toString()));
        }
        JsonArray out = new JsonArray();
        out.add("");
        for (Segment s : segments) {
            Leaf style = s.isPlain() ? null : leaves.get(leafOfStyled[s.styleId() - 1]);
            for (Segment.Inline in : s.content()) {
                if (in instanceof Segment.Text t) {
                    if (style == null) {
                        out.add(plain(clean(t.text())));
                    } else {
                        out.add(style.toComponent(clean(t.text())));
                    }
                } else {
                    out.add(atomComponent(((Segment.Atom) in).id()));
                }
            }
        }
        return GSON.toJson(out);
    }

    @Override
    public String rebuildStripped(List<Segment> segments) {
        JsonArray out = new JsonArray();
        out.add("");
        StringBuilder text = new StringBuilder();
        for (Segment s : segments) {
            for (Segment.Inline in : s.content()) {
                if (in instanceof Segment.Text t) {
                    text.append(clean(t.text()));
                } else {
                    if (!text.isEmpty()) {
                        out.add(plain(text.toString()));
                        text.setLength(0);
                    }
                    out.add(atomComponent(((Segment.Atom) in).id()));
                }
            }
        }
        if (!text.isEmpty()) {
            out.add(plain(text.toString()));
        }
        return GSON.toJson(out);
    }

    private JsonObject atomComponent(int id) {
        Leaf leaf = leaves.get(leafOfAtom[id - leafOfStyled.length - 1]);
        return leaf.toComponent(null);
    }

    private static void appendText(StringBuilder sb, Segment s) {
        for (Segment.Inline in : s.content()) {
            if (in instanceof Segment.Text t) {
                sb.append(clean(t.text()));
            }
        }
    }

    private static String clean(String text) {
        return text.replace('\r', ' ').replace('\n', ' ');
    }
}

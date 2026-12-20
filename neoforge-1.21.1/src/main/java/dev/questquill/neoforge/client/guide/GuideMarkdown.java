package dev.questquill.neoforge.client.guide;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import guideme.libs.mdast.gfm.model.GfmTableCell;
import guideme.libs.mdast.mdx.model.MdxJsxTextElement;
import guideme.libs.mdast.model.MdAstEmphasis;
import guideme.libs.mdast.model.MdAstHeading;
import guideme.libs.mdast.model.MdAstLink;
import guideme.libs.mdast.model.MdAstNode;
import guideme.libs.mdast.model.MdAstParagraph;
import guideme.libs.mdast.model.MdAstParent;
import guideme.libs.mdast.model.MdAstStrong;
import guideme.libs.mdast.model.MdAstText;

import java.util.ArrayList;
import java.util.List;

/**
 * GuideME pages to translatable lines and back.
 *
 * <p>Every paragraph, heading and table cell is one line, in the same JSON text component form
 * as an FTB Quests line, so the whole quest pipeline (tags, name guard, glossary, cache) applies
 * unchanged. Each run of text becomes a component; the inline elements around it (emphasis,
 * strong, links, {@code <Color>} and other JSX elements with content) are its style, written as
 * an {@code insertion} value that numbers the chain of elements ({@code "qq:2"}). Anything else
 * inside the line (an {@code <ItemLink/>}, inline code, an image, a line break) is an atom: a
 * {@code keybind} component the model sees as a placeholder and that comes back unchanged.
 *
 * <p>The line is the cache key, so the same page text always gives the same line. Rebuilding
 * replaces the block's children with the translated runs, each inside fresh copies of its
 * elements (adjacent runs share them).
 */
final class GuideMarkdown {
    private static final String STYLE = "qq:";
    private static final String ATOM = "qq@";

    private GuideMarkdown() {
    }

    /** One translatable block of a page. */
    record Block(MdAstParent<?> node, String line, List<List<MdAstParent<?>>> chains, List<MdAstNode> atoms) {
    }

    /** The translatable blocks of a page, in document order; blocks without letters are left out. */
    static List<Block> blocks(MdAstParent<?> root) {
        List<Block> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private static void collect(MdAstNode node, List<Block> out) {
        if (node instanceof MdAstParagraph || node instanceof MdAstHeading || node instanceof GfmTableCell) {
            Block b = block((MdAstParent<?>) node);
            if (b != null) {
                out.add(b);
            }
        } else if (node instanceof MdAstParent<?> p) {
            // root, block quotes, lists, list items, tables, rows, flow JSX (<Column>, <Row>, ...)
            for (Object child : p.children()) {
                if (child instanceof MdAstNode n) {
                    collect(n, out);
                }
            }
        }
    }

    /** True for inline elements whose content is text to translate. */
    private static boolean isWrapper(MdAstNode n) {
        return (n instanceof MdAstEmphasis || n instanceof MdAstStrong || n instanceof MdAstLink
                || n instanceof MdxJsxTextElement) && !((MdAstParent<?>) n).children().isEmpty();
    }

    private static Block block(MdAstParent<?> node) {
        JsonArray components = new JsonArray();
        components.add("");
        List<List<MdAstParent<?>>> chains = new ArrayList<>();
        List<MdAstNode> atoms = new ArrayList<>();
        StringBuilder letters = new StringBuilder();
        flatten(node, new ArrayList<>(), components, chains, atoms, letters);
        if (letters.codePoints().noneMatch(Character::isLetter)) {
            return null;
        }
        return new Block(node, components.toString(), chains, atoms);
    }

    private static void flatten(MdAstParent<?> parent, List<MdAstParent<?>> chain, JsonArray out,
                                List<List<MdAstParent<?>>> chains, List<MdAstNode> atoms, StringBuilder letters) {
        for (Object child : parent.children()) {
            if (!(child instanceof MdAstNode n)) {
                continue;
            }
            if (n instanceof MdAstText t) {
                // a soft line break inside a paragraph reads as a space
                String text = t.value.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
                if (text.isEmpty()) {
                    continue;
                }
                JsonObject c = new JsonObject();
                c.addProperty("text", text);
                style(c, chain, chains);
                out.add(c);
                letters.append(text);
            } else if (isWrapper(n)) {
                List<MdAstParent<?>> inner = new ArrayList<>(chain);
                inner.add((MdAstParent<?>) n);
                flatten((MdAstParent<?>) n, inner, out, chains, atoms, letters);
            } else {
                JsonObject c = new JsonObject();
                c.addProperty("keybind", ATOM + atoms.size());
                atoms.add(n);
                style(c, chain, chains);
                out.add(c);
            }
        }
    }

    private static void style(JsonObject c, List<MdAstParent<?>> chain, List<List<MdAstParent<?>>> chains) {
        if (chain.isEmpty()) {
            return;
        }
        int id = -1;
        for (int i = 0; i < chains.size(); i++) {
            if (sameChain(chains.get(i), chain)) {
                id = i;
                break;
            }
        }
        if (id < 0) {
            id = chains.size();
            chains.add(List.copyOf(chain));
        }
        c.addProperty("insertion", STYLE + id);
    }

    private static boolean sameChain(List<MdAstParent<?>> a, List<MdAstParent<?>> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    /** The text of a translated line with no markup, for a navigation title. */
    static String plainText(String translatedLine) {
        StringBuilder sb = new StringBuilder();
        for (Run r : runs(JsonParser.parseString(translatedLine), null)) {
            if (r.text != null) {
                sb.append(r.text);
            }
        }
        return sb.toString().strip();
    }

    /** A navigation title as a line (plain text, so it is a single unstyled run). */
    static String titleLine(String title) {
        JsonArray a = new JsonArray();
        a.add("");
        JsonObject c = new JsonObject();
        c.addProperty("text", title);
        a.add(c);
        return a.toString();
    }

    /**
     * Replaces the block's content with the translated line. False, leaving the block as it was,
     * if the line does not fit the block (unknown style or atom, or GuideME refuses a child).
     */
    static boolean apply(Block block, String translatedLine) {
        List<Run> runs;
        try {
            runs = runs(JsonParser.parseString(translatedLine), null);
        } catch (RuntimeException e) {
            return false;
        }
        List<MdAstNode> top = new ArrayList<>();
        List<MdAstParent<?>> openTemplates = new ArrayList<>();
        List<MdAstParent<?>> openCopies = new ArrayList<>();
        try {
            for (Run r : runs) {
                List<MdAstParent<?>> chain;
                if (r.style == null) {
                    chain = List.of();
                } else if (r.style.startsWith(STYLE)) {
                    int id = Integer.parseInt(r.style.substring(STYLE.length()));
                    if (id < 0 || id >= block.chains.size()) {
                        return false;
                    }
                    chain = block.chains.get(id);
                } else {
                    return false;
                }
                MdAstNode leaf;
                if (r.text != null) {
                    if (r.text.isEmpty()) {
                        continue;
                    }
                    MdAstText t = new MdAstText();
                    t.value = r.text;
                    leaf = t;
                } else {
                    if (r.atom == null || !r.atom.startsWith(ATOM)) {
                        return false;
                    }
                    int id = Integer.parseInt(r.atom.substring(ATOM.length()));
                    if (id < 0 || id >= block.atoms.size()) {
                        return false;
                    }
                    leaf = block.atoms.get(id);
                }
                // keep the elements this run shares with the previous one, open the rest
                int common = 0;
                while (common < openTemplates.size() && common < chain.size()
                        && openTemplates.get(common) == chain.get(common)) {
                    common++;
                }
                while (openTemplates.size() > common) {
                    openTemplates.remove(openTemplates.size() - 1);
                    openCopies.remove(openCopies.size() - 1);
                }
                for (int i = common; i < chain.size(); i++) {
                    MdAstParent<?> copy = shallowCopy(chain.get(i));
                    if (copy == null) {
                        return false;
                    }
                    if (openCopies.isEmpty()) {
                        top.add(copy);
                    } else {
                        openCopies.get(openCopies.size() - 1).addChild(copy);
                    }
                    openTemplates.add(chain.get(i));
                    openCopies.add(copy);
                }
                if (openCopies.isEmpty()) {
                    top.add(leaf);
                } else {
                    openCopies.get(openCopies.size() - 1).addChild(leaf);
                }
            }
            // build the new content aside first: a refused child leaves the block untouched
            MdAstParent<?> scratch = emptyLike(block.node);
            for (MdAstNode n : top) {
                scratch.addChild(n);
            }
        } catch (RuntimeException e) {
            return false;
        }
        block.node.children().clear();
        for (MdAstNode n : top) {
            block.node.addChild(n);
        }
        return true;
    }

    private static MdAstParent<?> emptyLike(MdAstParent<?> node) {
        if (node instanceof MdAstHeading) {
            return new MdAstHeading();
        }
        if (node instanceof GfmTableCell) {
            return new GfmTableCell();
        }
        return new MdAstParagraph();
    }

    private static MdAstParent<?> shallowCopy(MdAstParent<?> n) {
        if (n instanceof MdAstEmphasis) {
            return new MdAstEmphasis();
        }
        if (n instanceof MdAstStrong) {
            return new MdAstStrong();
        }
        if (n instanceof MdAstLink l) {
            MdAstLink c = new MdAstLink();
            c.url = l.url;
            c.title = l.title;
            return c;
        }
        if (n instanceof MdxJsxTextElement j) {
            return new MdxJsxTextElement(j.name(), j.attributes());
        }
        return null;
    }

    /** A text run ({@code text}) or an atom ({@code atom}), with the chain it sits in ({@code style}, may be null). */
    private record Run(String text, String atom, String style) {
    }

    private static List<Run> runs(JsonElement e, String inherited) {
        List<Run> out = new ArrayList<>();
        addRuns(e, inherited, out);
        return out;
    }

    private static void addRuns(JsonElement e, String inherited, List<Run> out) {
        if (e == null || e.isJsonNull()) {
            return;
        }
        if (e.isJsonPrimitive()) {
            out.add(new Run(e.getAsString(), null, inherited));
            return;
        }
        if (e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            // like a text component: the first element's style is inherited by the rest
            if (a.isEmpty()) {
                return;
            }
            JsonElement first = a.get(0);
            String style = inherited;
            if (first.isJsonObject() && first.getAsJsonObject().has("insertion")) {
                style = first.getAsJsonObject().get("insertion").getAsString();
            }
            addRuns(first, inherited, out);
            for (int i = 1; i < a.size(); i++) {
                addRuns(a.get(i), style, out);
            }
            return;
        }
        JsonObject o = e.getAsJsonObject();
        String style = o.has("insertion") ? o.get("insertion").getAsString() : inherited;
        if (o.has("text")) {
            out.add(new Run(o.get("text").getAsString(), null, style));
        } else if (o.has("keybind")) {
            out.add(new Run(null, o.get("keybind").getAsString(), style));
        } else {
            throw new IllegalArgumentException("unexpected component " + o);
        }
        if (o.has("extra")) {
            for (JsonElement x : o.getAsJsonArray("extra")) {
                addRuns(x, style, out);
            }
        }
    }
}

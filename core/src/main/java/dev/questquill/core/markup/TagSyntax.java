package dev.questquill.core.markup;

import java.util.regex.Pattern;

/**
 * How styled runs and atoms are marked in the text sent to the model.
 *
 * <p>Styled runs are numbered {@code 1..styledCount}; atoms continue the numbering. Which syntax
 * survives translation best is measured in Phase 0, so it is a setting rather than a constant.
 *
 * <p>Parsing is tolerant: the model may emit full-width brackets, slashes and digits in Japanese
 * output ({@code ＜１＞}), or spaces inside a tag, and those still count as tags.
 */
public enum TagSyntax {
    ANGLE("<%d>", "</%d>", "<%d/>",
            Pattern.compile("[<＜]\\s*([/／]?)\\s*([0-9０-９]{1,3})\\s*([/／]?)\\s*[>＞]")),
    SQUARE("[%d]", "[/%d]", "[%d/]",
            Pattern.compile("[\\[［]\\s*([/／]?)\\s*([0-9０-９]{1,3})\\s*([/／]?)\\s*[\\]］]"));

    private final String open;
    private final String close;
    private final String atom;
    private final Pattern pattern;

    TagSyntax(String open, String close, String atom, Pattern pattern) {
        this.open = open;
        this.close = close;
        this.atom = atom;
        this.pattern = pattern;
    }

    public String open(int id) {
        return open.formatted(id);
    }

    public String close(int id) {
        return close.formatted(id);
    }

    public String atom(int id) {
        return atom.formatted(id);
    }

    /** The id in group 2, also written in full-width digits. */
    static int id(String digits) {
        int v = 0;
        for (int i = 0; i < digits.length(); i++) {
            v = v * 10 + Character.getNumericValue(digits.charAt(i));
        }
        return v;
    }

    /** Group 1: leading slash (close tag). Group 2: id. Group 3: trailing slash (atom). */
    Pattern pattern() {
        return pattern;
    }
}

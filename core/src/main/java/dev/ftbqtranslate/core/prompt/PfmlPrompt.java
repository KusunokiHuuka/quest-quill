package dev.ftbqtranslate.core.prompt;

import java.util.List;

/**
 * Builds a raw PLaMo 3 Translate prompt (PFML3), as rendered by the model's own chat template.
 *
 * <pre>
 * &lt;|plamo:tag|&gt;dataset&lt;|plamo:msg|&gt;translation
 * [&lt;|plamo:tag|&gt;context&lt;|plamo:msg|&gt;{context}]
 * [&lt;|plamo:tag|&gt;glossary(&lt;|plamo:index|&gt;{src}&lt;|plamo:item|&gt;{tgt})+]
 * &lt;|plamo:tag|&gt;input[&lt;|plamo:key|&gt;lang&lt;|plamo:val|&gt;{src}]&lt;|plamo:msg|&gt;{text}
 * &lt;|plamo:tag|&gt;output&lt;|plamo:key|&gt;lang&lt;|plamo:val|&gt;{tgt}[&lt;|plamo:key|&gt;form&lt;|plamo:val|&gt;{form}]&lt;|plamo:msg|&gt;
 * </pre>
 * (no line breaks in the real prompt). The BOS token is not included: llama.cpp adds it.
 *
 * <p>The template passes a user message starting with {@link #PREFIX} through verbatim, so the same
 * string works as a raw completion prompt and as a chat message.
 */
public final class PfmlPrompt {
    public static final String TAG = "<|plamo:tag|>";
    public static final String MSG = "<|plamo:msg|>";
    public static final String KEY = "<|plamo:key|>";
    public static final String VAL = "<|plamo:val|>";
    public static final String INDEX = "<|plamo:index|>";
    public static final String ITEM = "<|plamo:item|>";
    public static final String PREFIX = TAG + "dataset" + MSG + "translation";

    /** Generation stops at the next PFML tag. */
    public static final List<String> STOP = List.of("<|plamo:tag|>", "<|plamo:bos|>");

    private PfmlPrompt() {
    }

    /**
     * @param sourceLang PFML language code, or null to let the model detect it
     * @param targetLang PFML language code ({@code ja}, {@code en}, {@code zh-hans}, ...)
     * @param form       {@code polite}, {@code plain} or null; only valid with target {@code ja}
     */
    public static String build(String input, String sourceLang, String targetLang, String form,
                               String context, List<GlossaryEntry> glossary) {
        StringBuilder sb = new StringBuilder(PREFIX);
        if (context != null && !context.isBlank()) {
            sb.append(TAG).append("context").append(MSG).append(sanitize(context));
        }
        if (glossary != null && !glossary.isEmpty()) {
            sb.append(TAG).append("glossary");
            for (GlossaryEntry g : glossary) {
                sb.append(INDEX).append(sanitize(g.source())).append(ITEM).append(sanitize(g.target()));
            }
        }
        sb.append(TAG).append("input");
        if (sourceLang != null) {
            sb.append(KEY).append("lang").append(VAL).append(sourceLang);
        }
        sb.append(MSG).append(sanitize(input));
        sb.append(TAG).append("output").append(KEY).append("lang").append(VAL).append(targetLang);
        if (form != null && "ja".equals(targetLang)) {
            sb.append(KEY).append("form").append(VAL).append(form);
        }
        return sb.append(MSG).toString();
    }

    /** Reserved PFML tokens in content would break the prompt structure. */
    static String sanitize(String s) {
        return s.replace("<|plamo:", "<| plamo:");
    }
}

package dev.questquill.core;

import dev.questquill.core.markup.TagSyntax;

import java.util.Objects;

/**
 * Settings that change the translation output. All of them go into the cache fingerprint, so
 * changing any of them re-translates instead of showing stale text.
 *
 * @param modelId       e.g. {@code plamo-3-translate-2b-Q4_K_M}
 * @param sourceLang    PFML code of the quest text, e.g. {@code en}
 * @param targetLang    PFML code to translate into, e.g. {@code ja}
 * @param form          {@code polite}, {@code plain} or null (only used for {@code ja})
 * @param tagSyntax     how styled runs are marked for the model
 * @param glossaryLimit maximum glossary terms per line (0 disables the glossary)
 * @param keepNames     item names stay as written in the source (English) instead of becoming the
 *                      target language's official names; changes the output, so it is in the fingerprint
 * @param translateModNames mod names (Modern Industrialization) are left to the model instead of
 *                      being kept exactly as written; changes the output, so it is in the fingerprint
 */
public record TranslatorSettings(String modelId, String sourceLang, String targetLang, String form,
                                 TagSyntax tagSyntax, int glossaryLimit, boolean keepNames,
                                 boolean translateModNames) {

    /** Bump when prompt construction or markup handling changes the output. */
    public static final int PROMPT_VERSION = 4; // 2: names wrapped and restored (NameGuard); 3: coloured names found and guarded; 4: one-word enchantments/effects ("Power") only as a whole

    public TranslatorSettings {
        Objects.requireNonNull(modelId);
        Objects.requireNonNull(targetLang);
        Objects.requireNonNull(tagSyntax);
        if (!"ja".equals(targetLang)) {
            form = null;
        }
    }

    /** The same settings with another model. */
    public TranslatorSettings withModel(String otherModelId) {
        return new TranslatorSettings(otherModelId, sourceLang, targetLang, form, tagSyntax, glossaryLimit, keepNames,
                translateModNames);
    }

    /** Mod names kept as written (the default). */
    public TranslatorSettings(String modelId, String sourceLang, String targetLang, String form,
                              TagSyntax tagSyntax, int glossaryLimit, boolean keepNames) {
        this(modelId, sourceLang, targetLang, form, tagSyntax, glossaryLimit, keepNames, false);
    }

    public static TranslatorSettings defaults(String modelId) {
        return new TranslatorSettings(modelId, "en", "ja", "polite", TagSyntax.ANGLE, 16, false);
    }

    /**
     * The glossary contents are not part of it: their terms only steer word choice. Keeping names
     * in the source language is ({@code |keepNames}, appended only then so other keys stay valid), and
     * so is translating mod names ({@code |modNames}, likewise).
     */
    public String fingerprint() {
        return "v" + PROMPT_VERSION + "|" + modelId + "|" + sourceLang + ">" + targetLang + "|" + form + "|" + tagSyntax
                + (keepNames ? "|keepNames" : "") + (translateModNames ? "|modNames" : "");
    }
}

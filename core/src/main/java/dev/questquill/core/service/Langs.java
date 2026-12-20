package dev.questquill.core.service;

import dev.questquill.core.prompt.LanguageCodes;
import dev.questquill.core.prompt.Languages;
import org.jetbrains.annotations.Nullable;

/**
 * Languages for one piece of text: Minecraft locales ({@code en_us}) and PLaMo language codes
 * ({@code en}).
 */
public record Langs(String sourceLocale, String targetLocale, String sourceLang, String targetLang) {

    /**
     * Languages for text written in {@code sourceLocale}, or null when it is already in
     * {@code targetLocale}'s language or one of the two is not a language PLaMo 3 Translate supports.
     */
    @Nullable
    public static Langs of(String sourceLocale, String targetLocale) {
        String tl = LanguageCodes.fromMinecraft(targetLocale);
        String sl = LanguageCodes.fromMinecraft(sourceLocale);
        if (tl.equals(sl) || !Languages.isSupported(tl) || !Languages.isSupported(sl)) {
            return null;
        }
        return new Langs(sourceLocale, targetLocale, sl, tl);
    }

    /** The target or source locale when the model cannot translate it, else null. */
    @Nullable
    public static String unsupportedLocale(String sourceLocale, String targetLocale) {
        if (!Languages.isSupported(LanguageCodes.fromMinecraft(targetLocale))) {
            return targetLocale;
        }
        return Languages.isSupported(LanguageCodes.fromMinecraft(sourceLocale)) ? null : sourceLocale;
    }
}

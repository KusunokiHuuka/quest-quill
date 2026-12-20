package dev.questquill.neoforge.client;

import dev.questquill.core.prompt.LanguageCodes;
import dev.questquill.core.prompt.Languages;
import dev.questquill.neoforge.TranslateConfig;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

/**
 * Languages for one piece of text: Minecraft locales ({@code en_us}) and PLaMo language codes
 * ({@code en}).
 */
public record Langs(String sourceLocale, String targetLocale, String sourceLang, String targetLang) {

    /** {@code targetLanguage}, or the game language for "auto". */
    public static String configuredTarget() {
        String explicit = TranslateConfig.explicitTargetLocale();
        return explicit != null ? explicit : Minecraft.getInstance().options.languageCode;
    }

    /**
     * Languages for text written in {@code sourceLocale}, or null when it is already in the target
     * language or one of the two is not a language PLaMo 3 Translate supports.
     */
    @Nullable
    public static Langs forSource(String sourceLocale) {
        String target = configuredTarget();
        String tl = LanguageCodes.fromMinecraft(target);
        String sl = LanguageCodes.fromMinecraft(sourceLocale);
        if (tl.equals(sl) || !Languages.isSupported(tl) || !Languages.isSupported(sl)) {
            return null;
        }
        return new Langs(sourceLocale, target, sl, tl);
    }

    /** The target or source locale when the model cannot translate it, else null. */
    @Nullable
    public static String unsupportedLocale(String sourceLocale) {
        String target = configuredTarget();
        if (!Languages.isSupported(LanguageCodes.fromMinecraft(target))) {
            return target;
        }
        return Languages.isSupported(LanguageCodes.fromMinecraft(sourceLocale)) ? null : sourceLocale;
    }
}

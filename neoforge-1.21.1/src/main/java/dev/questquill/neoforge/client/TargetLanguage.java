package dev.questquill.neoforge.client;

import dev.questquill.core.service.Langs;
import dev.questquill.neoforge.TranslateConfig;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

/** The language translations go into: {@code targetLanguage}, or the game language for "auto". */
public final class TargetLanguage {
    private TargetLanguage() {
    }

    public static String configured() {
        String explicit = TranslateConfig.explicitTargetLocale();
        return explicit != null ? explicit : Minecraft.getInstance().options.languageCode;
    }

    /** {@link Langs#of} with the configured target. */
    @Nullable
    public static Langs langs(String sourceLocale) {
        return Langs.of(sourceLocale, configured());
    }

    /** {@link Langs#unsupportedLocale} with the configured target. */
    @Nullable
    public static String unsupportedLocale(String sourceLocale) {
        return Langs.unsupportedLocale(sourceLocale, configured());
    }
}

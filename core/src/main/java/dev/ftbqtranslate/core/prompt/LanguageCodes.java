package dev.ftbqtranslate.core.prompt;

import java.util.Locale;
import java.util.Map;

/** Maps Minecraft locale codes ({@code ja_jp}) to PFML3 language codes ({@code ja}). */
public final class LanguageCodes {
    private static final Map<String, String> SPECIAL = Map.of(
            "zh_cn", "zh-hans",
            "zh_tw", "zh-hant",
            "zh_hk", "zh-hant",
            "lzh", "zh-hant");

    private LanguageCodes() {
    }

    public static String fromMinecraft(String locale) {
        String l = locale.toLowerCase(Locale.ROOT);
        String special = SPECIAL.get(l);
        if (special != null) {
            return special;
        }
        int us = l.indexOf('_');
        return us > 0 ? l.substring(0, us) : l;
    }
}

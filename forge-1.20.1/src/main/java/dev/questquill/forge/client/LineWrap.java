package dev.questquill.forge.client;

import dev.questquill.forge.TranslateConfig;

/** Whether Japanese and Chinese text wraps by {@link dev.questquill.core.display.LineBreaks}. */
public final class LineWrap {
    private LineWrap() {
    }

    /** Asked once per wrapped line. */
    public static boolean active() {
        return TranslateConfig.SPEC.isLoaded() && TranslateConfig.ENABLED.get();
    }
}

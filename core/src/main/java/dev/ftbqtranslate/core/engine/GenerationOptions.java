package dev.ftbqtranslate.core.engine;

/** @param temperature 0 for deterministic output; retries use a little more. */
public record GenerationOptions(int maxTokens, double temperature) {

    /**
     * Token budget for translating {@code sourceChars} characters into Japanese and similar
     * languages. One token covers roughly 3-4 English characters, so this leaves ample headroom
     * while still cutting off a runaway generation.
     */
    public static GenerationOptions forSource(int sourceChars, double temperature) {
        return new GenerationOptions(Math.clamp(sourceChars + 32L, 64, 2048), temperature);
    }
}

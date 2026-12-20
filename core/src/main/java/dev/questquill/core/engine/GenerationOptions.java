package dev.questquill.core.engine;

/** @param temperature 0 for deterministic output; retries use a little more. */
public record GenerationOptions(int maxTokens, double temperature) {

    /** Largest budget for one line; lines are short, a runaway generation is not. */
    public static final int MAX_TOKENS = 8192;

    /**
     * Token budget for translating {@code sourceChars} characters into a language that needs about
     * {@code tokensPerChar} output tokens per source character
     * ({@link dev.questquill.core.prompt.Languages#tokensPerChar}: 1 for Japanese, Chinese and
     * most European languages, up to 8.5 for Burmese). Enough headroom for a real translation while
     * still cutting off a runaway one.
     */
    public static GenerationOptions forSource(int sourceChars, double tokensPerChar, double temperature) {
        long budget = (long) Math.ceil(sourceChars * Math.max(1.0, tokensPerChar)) + 32;
        return new GenerationOptions((int) Math.max(64, Math.min(budget, MAX_TOKENS)), temperature);
    }
}

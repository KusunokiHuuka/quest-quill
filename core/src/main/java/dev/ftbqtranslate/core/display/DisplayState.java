package dev.ftbqtranslate.core.display;

/**
 * What the player chose for one quest (or chapter) in this game session.
 * The translate key switches it; nothing is saved to disk.
 */
public enum DisplayState {
    /** No choice yet: the {@code autoShowCached} setting decides. */
    DEFAULT,
    TRANSLATED,
    ORIGINAL;

    /** Whether cached translations are shown for an object in this state. */
    public boolean showsTranslation(boolean autoShowCached) {
        return this == TRANSLATED || (this == DEFAULT && autoShowCached);
    }

    /**
     * What the translate key does.
     *
     * <ul>
     *   <li>Translation shown and nothing missing: show the original.</li>
     *   <li>Otherwise: show the translation, translating whatever is missing first.</li>
     * </ul>
     * With {@code autoShowCached} on, the first press on a quest that is fully cached therefore
     * shows the original; on a quest with missing text it translates.
     *
     * @param anyMissing some text of the object has no cached translation yet
     */
    public KeyAction onKey(boolean autoShowCached, boolean anyMissing) {
        if (showsTranslation(autoShowCached) && !anyMissing) {
            return new KeyAction(ORIGINAL, false);
        }
        return new KeyAction(TRANSLATED, anyMissing);
    }

    /**
     * @param next              the new state
     * @param translateMissing  start translating the text that is not cached
     */
    public record KeyAction(DisplayState next, boolean translateMissing) {
    }
}

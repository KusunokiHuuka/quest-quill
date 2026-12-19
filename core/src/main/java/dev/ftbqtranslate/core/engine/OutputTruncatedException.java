package dev.ftbqtranslate.core.engine;

/**
 * The model stopped at the token limit, so the text is cut off. Not a server failure: the line is
 * retried and, if it is cut again, left untranslated instead of caching half a translation.
 */
public class OutputTruncatedException extends BackendException {
    public OutputTruncatedException(String message) {
        super(message);
    }
}

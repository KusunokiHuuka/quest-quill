package dev.ftbqtranslate.core.engine;

/** The inference server could not be reached or returned an error. */
public class BackendException extends RuntimeException {
    public BackendException(String message) {
        super(message);
    }

    public BackendException(String message, Throwable cause) {
        super(message, cause);
    }
}

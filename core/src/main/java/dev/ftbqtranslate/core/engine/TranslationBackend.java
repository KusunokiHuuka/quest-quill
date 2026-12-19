package dev.ftbqtranslate.core.engine;

import java.util.concurrent.CompletableFuture;

/**
 * Something that completes a raw PFML3 prompt (see {@link dev.ftbqtranslate.core.prompt.PfmlPrompt}).
 * Implementations must not block the calling thread.
 */
public interface TranslationBackend {

    /** Returns the generated text, without the stop token. Fails with {@link BackendException}. */
    CompletableFuture<String> complete(String prompt, GenerationOptions options);

    /** Short name used in the cache fingerprint and logs, e.g. {@code llama.cpp}. */
    String name();
}

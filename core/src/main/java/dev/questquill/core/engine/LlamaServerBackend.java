package dev.questquill.core.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.questquill.core.prompt.PfmlPrompt;

import java.net.URI;
import java.net.http.HttpClient;
import java.util.concurrent.CompletableFuture;

/**
 * llama.cpp's {@code llama-server}, native {@code /completion} endpoint: the raw PFML3 prompt is
 * tokenized with special tokens, and llama.cpp adds the BOS token. Used for the managed server.
 */
public final class LlamaServerBackend extends HttpJsonBackend {

    public LlamaServerBackend(URI baseUri, HttpClient client) {
        super(baseUri, client);
    }

    @Override
    public CompletableFuture<String> complete(String prompt, GenerationOptions options) {
        JsonObject body = new JsonObject();
        body.addProperty("prompt", prompt);
        body.addProperty("n_predict", options.maxTokens());
        body.addProperty("temperature", options.temperature());
        body.addProperty("cache_prompt", true);
        body.add("stop", stopArray());
        return post("completion", body).thenApply(json -> {
            if (!json.has("content")) {
                throw new BackendException(Problem.BAD_RESPONSE,
                        name() + ": response has no content: " + abbreviate(json.toString()), null);
            }
            // "limit": n_predict or the slot's context ran out mid-translation
            if (json.has("stop_type") && "limit".equals(json.get("stop_type").getAsString())) {
                throw new OutputTruncatedException(name() + ": output cut off at " + options.maxTokens() + " tokens");
            }
            return json.get("content").getAsString();
        });
    }

    @Override
    public String name() {
        return "llama.cpp";
    }

    static JsonArray stopArray() {
        JsonArray stop = new JsonArray();
        PfmlPrompt.STOP.forEach(stop::add);
        return stop;
    }
}

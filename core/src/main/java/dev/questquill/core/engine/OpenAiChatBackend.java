package dev.questquill.core.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.util.concurrent.CompletableFuture;

/**
 * Any OpenAI-compatible chat endpoint serving PLaMo 3 Translate with its own chat template
 * (llama-server with {@code --jinja}, LM Studio, vLLM). The raw PFML3 prompt goes in as the user
 * message: the template renders a message that starts with the PFML3 prefix verbatim.
 */
public final class OpenAiChatBackend extends HttpJsonBackend {
    private final String model;

    /** @param baseUri the server root, e.g. {@code http://127.0.0.1:1234/} (not {@code .../v1}) */
    public OpenAiChatBackend(URI baseUri, String model, HttpClient client) {
        super(baseUri, client);
        this.model = model;
    }

    @Override
    public CompletableFuture<String> complete(String prompt, GenerationOptions options) {
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "user");
        msg.addProperty("content", prompt);
        JsonArray messages = new JsonArray();
        messages.add(msg);

        JsonObject body = new JsonObject();
        body.addProperty("model", model);
        body.add("messages", messages);
        body.addProperty("max_tokens", options.maxTokens());
        body.addProperty("temperature", options.temperature());
        body.add("stop", LlamaServerBackend.stopArray());
        body.addProperty("stream", false);
        return post("v1/chat/completions", body).thenApply(json -> {
            try {
                JsonObject choice = json.getAsJsonArray("choices").get(0).getAsJsonObject();
                if (choice.has("finish_reason") && "length".equals(choice.get("finish_reason").getAsString())) {
                    throw new OutputTruncatedException(name() + ": output cut off at " + options.maxTokens() + " tokens");
                }
                return choice.getAsJsonObject("message").get("content").getAsString();
            } catch (OutputTruncatedException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new BackendException(Problem.BAD_RESPONSE, name() + ": unexpected response: " + abbreviate(json.toString()), e);
            }
        });
    }

    @Override
    public String name() {
        return "openai-chat";
    }
}

package dev.ftbqtranslate.bench;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.ftbqtranslate.core.engine.BackendException;
import dev.ftbqtranslate.core.engine.GenerationOptions;
import dev.ftbqtranslate.core.engine.TranslationBackend;
import dev.ftbqtranslate.core.prompt.PfmlPrompt;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * llama-server {@code /completion}, like core's LlamaServerBackend, plus measurements: server
 * timings, token counts, and how many calls each input text needed.
 */
final class TimedLlamaBackend implements TranslationBackend {
    private final URI base;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1).build();

    final Map<String, AtomicInteger> callsByInput = new ConcurrentHashMap<>();
    /** Calls with temperature > 0: only LineTranslator's retry uses that, so it identifies retries. */
    final Map<String, AtomicInteger> retriesByInput = new ConcurrentHashMap<>();
    final AtomicLong calls = new AtomicLong();
    final AtomicLong promptTokens = new AtomicLong();
    final AtomicLong promptMs = new AtomicLong();
    final AtomicLong genTokens = new AtomicLong();
    final AtomicLong genMs = new AtomicLong();
    final AtomicLong maxContextTokens = new AtomicLong();
    final AtomicLong truncatedByLimit = new AtomicLong();

    TimedLlamaBackend(URI base) {
        this.base = base;
    }

    static String inputOf(String prompt) {
        int tag = prompt.lastIndexOf(PfmlPrompt.TAG + "input");
        int msg = prompt.indexOf(PfmlPrompt.MSG, tag);
        int end = prompt.indexOf(PfmlPrompt.TAG + "output", msg);
        return prompt.substring(msg + PfmlPrompt.MSG.length(), end);
    }

    @Override
    public CompletableFuture<String> complete(String prompt, GenerationOptions options) {
        callsByInput.computeIfAbsent(inputOf(prompt), k -> new AtomicInteger()).incrementAndGet();
        if (options.temperature() > 0) {
            retriesByInput.computeIfAbsent(inputOf(prompt), k -> new AtomicInteger()).incrementAndGet();
        }
        calls.incrementAndGet();
        JsonObject body = new JsonObject();
        body.addProperty("prompt", prompt);
        body.addProperty("n_predict", options.maxTokens());
        body.addProperty("temperature", options.temperature());
        body.addProperty("cache_prompt", true);
        JsonArray stop = new JsonArray();
        PfmlPrompt.STOP.forEach(stop::add);
        body.add("stop", stop);
        HttpRequest req = HttpRequest.newBuilder(base.resolve("completion"))
                .timeout(Duration.ofMinutes(2))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
        return client.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).thenApply(r -> {
            if (r.statusCode() != 200) {
                throw new BackendException("HTTP " + r.statusCode() + ": " + r.body());
            }
            JsonObject j = JsonParser.parseString(r.body()).getAsJsonObject();
            JsonObject t = j.getAsJsonObject("timings");
            if (t != null) {
                promptTokens.addAndGet(t.get("prompt_n").getAsLong());
                promptMs.addAndGet(Math.round(t.get("prompt_ms").getAsDouble()));
                genTokens.addAndGet(t.get("predicted_n").getAsLong());
                genMs.addAndGet(Math.round(t.get("predicted_ms").getAsDouble()));
            }
            long ctx = (j.has("tokens_evaluated") ? j.get("tokens_evaluated").getAsLong() : 0)
                    + (j.has("tokens_predicted") ? j.get("tokens_predicted").getAsLong() : 0);
            maxContextTokens.accumulateAndGet(ctx, Math::max);
            if (j.has("stop_type") && "limit".equals(j.get("stop_type").getAsString())) {
                truncatedByLimit.incrementAndGet();
            }
            return j.get("content").getAsString();
        });
    }

    /** Whether a retry was sent for this input. Identical inputs from different lines share the count. */
    boolean retried(String input) {
        AtomicInteger n = retriesByInput.get(input);
        return n != null && n.get() > 0;
    }

    @Override
    public String name() {
        return "llama.cpp-timed";
    }
}

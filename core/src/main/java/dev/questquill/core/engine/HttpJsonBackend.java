package dev.questquill.core.engine;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Base for backends that POST JSON to a local HTTP server. */
abstract class HttpJsonBackend implements TranslationBackend {
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(2);

    protected final URI baseUri;
    private final HttpClient client;

    protected HttpJsonBackend(URI baseUri, HttpClient client) {
        String s = baseUri.toString();
        this.baseUri = URI.create(s.endsWith("/") ? s : s + "/");
        this.client = client;
    }

    /** A client suitable for talking to a server on localhost. */
    public static HttpClient defaultClient() {
        return SHARED;
    }

    /** Shared: backends are made anew whenever the settings change. */
    private static final HttpClient SHARED = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    protected final CompletableFuture<JsonObject> post(String path, JsonObject body) {
        HttpRequest req = HttpRequest.newBuilder(baseUri.resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        return client.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .handle((resp, err) -> {
                    if (err != null) {
                        Throwable cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                        boolean slow = cause instanceof HttpTimeoutException && !(cause instanceof HttpConnectTimeoutException);
                        throw new BackendException(slow ? Problem.TIMEOUT : Problem.CONNECT, name()
                                + (slow ? ": no answer from " : ": cannot reach ") + req.uri() + " (" + cause + ")", cause, baseUri.toString());
                    }
                    if (resp.statusCode() == 400 && resp.body().contains("exceed_context_size_error")) {
                        // llama-server: this one text is too long; the server is fine
                        throw new OutputTruncatedException(name() + ": prompt too long: " + abbreviate(resp.body()));
                    }
                    if (resp.statusCode() / 100 != 2) {
                        throw new BackendException(resp.statusCode() == 503 ? Problem.LOADING : Problem.SERVER_ERROR,
                                name() + ": HTTP " + resp.statusCode() + " from " + req.uri() + ": " + abbreviate(resp.body()),
                                null, resp.statusCode());
                    }
                    try {
                        JsonElement json = JsonParser.parseString(resp.body());
                        return json.getAsJsonObject();
                    } catch (RuntimeException e) {
                        throw new BackendException(Problem.BAD_RESPONSE, name() + ": bad response: " + abbreviate(resp.body()), e);
                    }
                });
    }

    protected static String abbreviate(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}

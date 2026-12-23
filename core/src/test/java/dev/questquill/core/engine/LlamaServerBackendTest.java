package dev.questquill.core.engine;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LlamaServerBackendTest {

    private static Throwable failure(int status, String body) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            ex.getRequestBody().readAllBytes();
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            LlamaServerBackend backend = new LlamaServerBackend(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()), LlamaServerBackend.defaultClient());
            return assertThrows(ExecutionException.class,
                    () -> backend.complete("p", new GenerationOptions(64, 0)).get(10, TimeUnit.SECONDS)).getCause();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aPromptOverTheContextIsNotAServerFailure() throws Exception {
        assertEquals(OutputTruncatedException.class, failure(400,
                "{\"error\":{\"code\":400,\"message\":\"request (1245 tokens) exceeds the available context size\","
                        + "\"type\":\"exceed_context_size_error\"}}").getClass());
        assertEquals(BackendException.class, failure(400, "{\"error\":{\"code\":400,\"message\":\"bad\"}}").getClass());
        assertEquals(BackendException.class, failure(503, "loading").getClass());
    }

    @Test
    void failuresSayWhatIsWrong() throws Exception {
        assertEquals(Problem.LOADING, problem(failure(503, "loading")));
        assertEquals(Problem.SERVER_ERROR, problem(failure(404, "no such path")));
        assertEquals(404, BackendException.known(failure(404, "")).orElseThrow().args()[0]);
        assertEquals(Problem.BAD_RESPONSE, problem(failure(200, "<html>")));
        assertEquals(Problem.BAD_RESPONSE, problem(failure(200, "{}")));

        int free;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            free = s.getLocalPort();
        }
        LlamaServerBackend nobody = new LlamaServerBackend(URI.create("http://127.0.0.1:" + free), LlamaServerBackend.defaultClient());
        Throwable e = assertThrows(ExecutionException.class,
                () -> nobody.complete("p", new GenerationOptions(64, 0)).get(10, TimeUnit.SECONDS));
        assertEquals(Problem.CONNECT, problem(e));
        assertEquals("http://127.0.0.1:" + free + "/", BackendException.known(e).orElseThrow().args()[0]);
    }

    private static Problem problem(Throwable t) {
        return BackendException.known(t).orElseThrow().problem();
    }
}

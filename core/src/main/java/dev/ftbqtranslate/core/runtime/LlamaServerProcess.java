package dev.ftbqtranslate.core.runtime;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** One {@code llama-server} child process on a free localhost port. */
public final class LlamaServerProcess implements AutoCloseable {

    /**
     * @param contextSize  {@code -c}, shared by the slots
     * @param parallel     {@code --parallel} slots
     * @param gpuLayers    {@code -ngl}; 0 for CPU
     * @param lowPriority  {@code --prio -1}, so the game keeps the CPU
     */
    public record Options(int contextSize, int parallel, int gpuLayers, boolean lowPriority) {
    }

    private final Process process;
    private final URI baseUri;
    private final Path log;
    private final Thread shutdownHook;

    private LlamaServerProcess(Process process, URI baseUri, Path log) {
        this.process = process;
        this.baseUri = baseUri;
        this.log = log;
        this.shutdownHook = new Thread(this::destroyNow, "ftbqtranslate-server-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }

    static List<String> command(Path exe, Path model, int port, Options o) {
        List<String> cmd = new ArrayList<>(List.of(exe.toString(),
                "-m", model.toString(),
                "--host", "127.0.0.1",
                "--port", Integer.toString(port),
                "-c", Integer.toString(o.contextSize()),
                "--parallel", Integer.toString(o.parallel()),
                "-ngl", Integer.toString(o.gpuLayers()),
                "--no-webui"));
        if (o.lowPriority()) {
            cmd.add("--prio");
            cmd.add("-1");
        }
        return cmd;
    }

    /**
     * Starts the server and waits until {@code /health} answers 200 (model loaded).
     *
     * @param cancelled checked while waiting
     */
    public static LlamaServerProcess start(Path exe, Path model, Options options, Path log, Duration timeout,
                                           BooleanSupplier cancelled) throws IOException {
        int port = freePort();
        Files.createDirectories(log.toAbsolutePath().getParent());
        ProcessBuilder pb = new ProcessBuilder(command(exe, model, port, options))
                .directory(exe.getParent().toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        Map<String, String> env = pb.environment();
        String dir = exe.getParent().toString();
        // Linux/macOS builds load their shared libraries from the same folder
        env.merge("LD_LIBRARY_PATH", dir, (old, add) -> add + java.io.File.pathSeparator + old);
        env.merge("DYLD_LIBRARY_PATH", dir, (old, add) -> add + java.io.File.pathSeparator + old);
        Process p = pb.start();
        LlamaServerProcess server = new LlamaServerProcess(p, URI.create("http://127.0.0.1:" + port + "/"), log);
        try {
            server.awaitHealthy(timeout, cancelled);
        } catch (IOException | RuntimeException e) {
            server.close();
            throw e;
        }
        return server;
    }

    private void awaitHealthy(Duration timeout, BooleanSupplier cancelled) throws IOException {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IOException("llama-server exited with code " + process.exitValue() + ": " + logTail());
            }
            if (cancelled.getAsBoolean()) {
                throw new IOException("cancelled while starting llama-server");
            }
            try {
                HttpResponse<Void> r = client.send(HttpRequest.newBuilder(baseUri.resolve("health"))
                        .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() == 200) {
                    return;
                }
            } catch (IOException e) {
                // not listening yet
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while starting llama-server");
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while starting llama-server");
            }
        }
        throw new IOException("llama-server did not become ready within " + timeout.toSeconds() + " s: " + logTail());
    }

    /** Last lines of the server log, for error messages. */
    public String logTail() {
        try {
            List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
            return String.join(" | ", lines.subList(Math.max(0, lines.size() - 3), lines.size()));
        } catch (IOException | RuntimeException e) {
            return "(see " + log + ")";
        }
    }

    public URI baseUri() {
        return baseUri;
    }

    public long pid() {
        return process.pid();
    }

    public boolean isAlive() {
        return process.isAlive();
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    private void destroyNow() {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
    }

    /** Stops the server (terminate, then kill after 5 s). */
    @Override
    public void close() {
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException ignored) {
            // JVM already shutting down: the hook runs anyway
        }
        destroyNow();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}

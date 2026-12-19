package dev.ftbqtranslate.bench;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Starts a llama-server for one measurement run. A prototype of the Phase 3 manager. */
final class LlamaServerProcess implements AutoCloseable {
    final URI baseUri;
    private final Process process;

    private LlamaServerProcess(URI baseUri, Process process) {
        this.baseUri = baseUri;
        this.process = process;
    }

    static LlamaServerProcess start(Path exe, Path model, int ctx, int parallel, Path log, List<String> extra)
            throws IOException, InterruptedException {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        List<String> cmd = new ArrayList<>(List.of(exe.toString(),
                "-m", model.toString(),
                "--host", "127.0.0.1", "--port", Integer.toString(port),
                "-c", Integer.toString(ctx), "--parallel", Integer.toString(parallel),
                "-ngl", "99", "--jinja", "--no-webui"));
        cmd.addAll(extra);
        Process p = new ProcessBuilder(cmd)
                .directory(exe.getParent().toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        URI base = URI.create("http://127.0.0.1:" + port + "/");
        LlamaServerProcess server = new LlamaServerProcess(base, p);
        server.awaitHealthy(Duration.ofMinutes(3), log);
        return server;
    }

    private void awaitHealthy(Duration timeout, Path log) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newHttpClient();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IOException("llama-server exited with " + process.exitValue() + ", see " + log);
            }
            try {
                HttpResponse<String> r = client.send(HttpRequest.newBuilder(baseUri.resolve("health"))
                        .timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) {
                    return;
                }
            } catch (IOException e) {
                // not listening yet
            }
            Thread.sleep(250);
        }
        close();
        throw new IOException("llama-server not healthy after " + timeout + ", see " + log);
    }

    @Override
    public void close() {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}

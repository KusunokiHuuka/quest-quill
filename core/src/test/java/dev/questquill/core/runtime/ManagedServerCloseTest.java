package dev.questquill.core.runtime;

import dev.questquill.core.engine.GenerationOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Closing a backend: the next one must wait for the stop from the moment close returns. */
class ManagedServerCloseTest {
    @TempDir
    Path home;

    /** A backend on a platform without a llama.cpp build: its start fails at once, no process. */
    private ManagedServerBackend backend() {
        Artifact model = ModelCatalog.find("0.8b").orElseThrow();
        return new ManagedServerBackend(new ManagedServerBackend.Config(null, model,
                new LlamaServerProcess.Options(512, 1, 0, true), Duration.ofMinutes(5), Duration.ofSeconds(5)),
                new RuntimeInstaller(home, Platform.of("Windows 11", "amd64"), null),
                new ServerRegistry(home), home.resolve("server.log"), () -> true, "test");
    }

    @Test
    void stopQueuedElsewhereIsWaitedForAtOnce() throws Exception {
        ManagedServerBackend b = backend();
        // a finished start, so closing has something to stop
        assertThrows(CompletionException.class, () -> b.complete("x", new GenerationOptions(8, 0)).join());

        List<Runnable> queued = new ArrayList<>();
        b.closeAsync(queued::add);

        assertFalse(ManagedServerBackend.previousShutdown().isDone(), "stopping, before the queued stop ran");
        assertTrue(queued.size() == 1);
        queued.get(0).run();
        ManagedServerBackend.previousShutdown().get(5, TimeUnit.SECONDS);
    }

    @Test
    void refusedStopRunsHere() throws Exception {
        ManagedServerBackend b = backend();
        assertThrows(CompletionException.class, () -> b.complete("x", new GenerationOptions(8, 0)).join());

        b.closeAsync(task -> {
            throw new RejectedExecutionException("shut down");
        });

        ManagedServerBackend.previousShutdown().get(5, TimeUnit.SECONDS);
    }
}

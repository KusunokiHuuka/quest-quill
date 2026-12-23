package dev.questquill.core.runtime;

import dev.questquill.core.engine.BackendException;
import dev.questquill.core.engine.GenerationOptions;
import dev.questquill.core.engine.Problem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An engine that cannot be installed or started says what the player can do about it. */
class EngineProblemTest {
    @TempDir
    Path home;

    private static final Platform WINDOWS = Platform.of("Windows 11", "amd64");

    private BackendException start(Artifact archive, Artifact model) {
        ManagedServerBackend b = new ManagedServerBackend(new ManagedServerBackend.Config(
                new RuntimeCatalog.RuntimeSpec("test", List.of(archive), false), model,
                new LlamaServerProcess.Options(512, 1, 0, true), Duration.ofMinutes(5), Duration.ofSeconds(5)),
                new RuntimeInstaller(home, WINDOWS, new Downloader(Downloader.defaultClient(), Duration.ofSeconds(5))),
                new ServerRegistry(home), home.resolve("server.log"), () -> true, "test");
        try {
            Throwable e = assertThrows(CompletionException.class, () -> b.complete("x", new GenerationOptions(8, 0)).join());
            return BackendException.known(e).orElseThrow(() -> new AssertionError(e));
        } finally {
            b.close();
        }
    }

    /** A zip with a "llama-server.exe" that is no program. */
    private static byte[] fakeRuntime() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("llama-server.exe"));
            zip.write("not a program".getBytes());
        }
        return out.toByteArray();
    }

    @Test
    void noRoomForTheModel() throws Exception {
        try (TestHttp http = new TestHttp()) {
            Artifact huge = new Artifact("m.gguf", http.url("/m.gguf"), "0".repeat(64), 1L << 60);
            BackendException e = start(http.put("/r.zip", fakeRuntime()), huge);
            assertEquals(Problem.DISK_FULL, e.problem());
            assertTrue(e.args()[0].toString().endsWith(" GB"), e.args()[0].toString());
            assertEquals(home.toString(), e.args()[1]);
            assertEquals(0, http.requests.get(), "nothing downloaded");
        }
    }

    @Test
    void damagedDownload() throws Exception {
        try (TestHttp http = new TestHttp()) {
            Artifact r = http.put("/r.zip", fakeRuntime());
            Artifact wrong = new Artifact(r.fileName(), r.url(), "0".repeat(64), r.size());
            assertEquals(Problem.BAD_DOWNLOAD, start(wrong, http.put("/m.gguf", new byte[10])).problem());
        }
    }

    @Test
    void filesThatCannotBeWritten() throws Exception {
        try (TestHttp http = new TestHttp()) {
            Files.writeString(home.resolve("runtime"), "a file where the folder should be");
            BackendException e = start(http.put("/r.zip", fakeRuntime()), http.put("/m.gguf", new byte[10]));
            assertEquals(Problem.FILES, e.problem());
            assertEquals(home.toString(), e.args()[0]);
        }
    }

    @Test
    void programTheSystemRefusesToRun() throws Exception {
        try (TestHttp http = new TestHttp()) {
            assertEquals(Problem.BLOCKED,
                    start(http.put("/r.zip", fakeRuntime()), http.put("/m.gguf", new byte[10])).problem());
        }
    }

    @Test
    void spaceToFreeIsRoundedUp() {
        assertEquals("0.1 GB", ManagedServerBackend.gigabytes(1));
        assertEquals("1.0 GB", ManagedServerBackend.gigabytes(1L << 30));
        assertEquals("2.4 GB", ManagedServerBackend.gigabytes((long) (2.31 * (1L << 30))));
    }

    /** Lines llama-server b13513 wrote, from starts made to fail. */
    @Test
    void outOfMemoryIsReadFromTheLog() {
        assertTrue(LlamaServerProcess.saysOutOfMemory("ggml_vulkan: No suitable memory type found: ErrorOutOfDeviceMemory"));
        assertTrue(LlamaServerProcess.saysOutOfMemory(
                "E ggml_backend_buft_alloc_buffer_n_default: failed to allocate Vulkan0 buffer of size 61440262144"));
        assertTrue(LlamaServerProcess.saysOutOfMemory(
                "E ggml_backend_cpu_buffer_type_alloc_buffer: failed to allocate buffer of size 368641572864"));
        assertFalse(LlamaServerProcess.saysOutOfMemory("WARNING: failed to allocate 12.50 MB of pinned memory"));
        assertFalse(LlamaServerProcess.saysOutOfMemory("W common_fit_params: failed to fit params to free device memory"));
        assertFalse(LlamaServerProcess.saysOutOfMemory("E srv  server_run_i: exiting due to model loading error"));
    }
}

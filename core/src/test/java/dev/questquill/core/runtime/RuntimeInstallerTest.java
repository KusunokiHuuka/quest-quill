package dev.questquill.core.runtime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeInstallerTest {
    @TempDir
    Path home;
    TestHttp http;
    RuntimeInstaller installer;
    RuntimeCatalog.RuntimeSpec spec;
    Artifact model;

    @BeforeEach
    void setUp() throws IOException {
        http = new TestHttp();
        installer = new RuntimeInstaller(home, Platform.of("Windows 11", "amd64"),
                new Downloader(Downloader.defaultClient(), Duration.ofSeconds(10)));
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            z.putNextEntry(new ZipEntry("llama-server.exe"));
            z.write("exe".getBytes(StandardCharsets.UTF_8));
            z.putNextEntry(new ZipEntry("ggml.dll"));
            z.write("dll".getBytes(StandardCharsets.UTF_8));
        }
        spec = new RuntimeCatalog.RuntimeSpec("bX-test", List.of(http.put("/rt.zip", zip.toByteArray())), true);
        model = http.put("/m.gguf", "GGUF-model-bytes".getBytes(StandardCharsets.UTF_8));
    }

    @AfterEach
    void tearDown() {
        http.close();
    }

    @Test
    void installsOnceAndReportsWhatIsLeftToDownload() throws IOException {
        assertEquals(spec.size() + model.size(), installer.bytesToDownload(spec, model));
        Path exe = installer.installRuntime(spec, (s, w, d, t) -> { }, () -> false);
        assertEquals(home.resolve("runtime/bX-test/llama-server.exe"), exe);
        assertFalse(Files.exists(home.resolve("runtime/dl/rt.zip")), "archive removed after install");
        assertEquals(model.size(), installer.bytesToDownload(spec, model));

        Path m = installer.installModel(model, (s, w, d, t) -> { }, () -> false);
        assertTrue(installer.isModelVerified(model));
        assertEquals(0, installer.bytesToDownload(spec, model));

        int before = http.requests.get();
        assertEquals(exe, installer.installRuntime(spec, (s, w, d, t) -> { }, () -> false));
        assertEquals(m, installer.installModel(model, (s, w, d, t) -> { }, () -> false));
        assertEquals(before, http.requests.get(), "nothing downloaded again");
    }

    @Test
    void existingModelIsHashedNotDownloaded() throws IOException {
        Files.createDirectories(home.resolve("models"));
        Files.writeString(home.resolve("models").resolve(model.fileName()), "GGUF-model-bytes");
        assertEquals(spec.size(), installer.bytesToDownload(spec, model));
        installer.installModel(model, (s, w, d, t) -> { }, () -> false);
        assertEquals(0, http.requests.get());
        assertTrue(installer.isModelVerified(model));
    }

    @Test
    void changedModelIsNoLongerVerified() throws IOException, InterruptedException {
        Path m = installer.installModel(model, (s, w, d, t) -> { }, () -> false);
        Files.setLastModifiedTime(m, java.nio.file.attribute.FileTime.fromMillis(12345));
        assertFalse(installer.isModelVerified(model));
    }

    @Test
    void runtimeFromAnotherBuildIsReplaced() throws IOException {
        Path old = home.resolve("runtime/bX-test");
        Files.createDirectories(old);
        Files.writeString(old.resolve("llama-server.exe"), "old build without marker");
        assertTrue(installer.installedServer(spec).isEmpty());
        Path exe = installer.installRuntime(spec, (s, w, d, t) -> { }, () -> false);
        assertEquals("exe", Files.readString(exe));
    }

    @Test
    void oldLeftoversOfCutOffInstallsAreRemoved() throws IOException {
        Path old = Files.createDirectories(home.resolve("runtime/bX-test.tmp-1"));
        Files.writeString(old.resolve("ggml.dll"), "half");
        Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.fromMillis(12345));
        Path fresh = Files.createDirectories(home.resolve("runtime/bX-test.tmp-2"));
        installer.installRuntime(spec, (s, w, d, t) -> { }, () -> false);
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(fresh), "another game may be installing");
    }
}

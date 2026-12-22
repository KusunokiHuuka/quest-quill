package dev.questquill.core.runtime;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogTest {

    @Test
    void platformDetection() {
        assertEquals(new Platform(Platform.Os.WINDOWS, Platform.Arch.X64), Platform.of("Windows 11", "amd64"));
        assertEquals(new Platform(Platform.Os.LINUX, Platform.Arch.ARM64), Platform.of("Linux", "aarch64"));
        assertEquals(new Platform(Platform.Os.MACOS, Platform.Arch.ARM64), Platform.of("Mac OS X", "aarch64"));
        assertEquals("llama-server.exe", Platform.of("Windows 10", "amd64").executable("llama-server"));
        assertEquals("llama-server", Platform.of("Linux", "amd64").executable("llama-server"));
    }

    @Test
    void windowsDefaultsToVulkan() {
        RuntimeCatalog.RuntimeSpec s = RuntimeCatalog.find(Platform.of("Windows 11", "amd64"), Accelerator.AUTO).orElseThrow();
        assertEquals("b13513-vulkan", s.id());
        assertTrue(s.gpu());
        assertEquals("llama-b13513-bin-win-vulkan-x64.zip", s.archives().get(0).fileName());
    }

    @Test
    void cudaNeedsItsRuntimeToo() {
        RuntimeCatalog.RuntimeSpec s = RuntimeCatalog.find(Platform.of("Windows 11", "amd64"), Accelerator.CUDA).orElseThrow();
        assertEquals(2, s.archives().size());
    }

    @Test
    void everySupportedCombinationResolves() {
        for (String os : List.of("Windows 11", "Linux")) {
            for (Accelerator acc : Accelerator.values()) {
                assertTrue(RuntimeCatalog.find(Platform.of(os, "amd64"), acc).isPresent(), os + " " + acc);
            }
        }
        assertTrue(RuntimeCatalog.find(Platform.of("Mac OS X", "aarch64"), Accelerator.AUTO).orElseThrow().gpu());
        assertFalse(RuntimeCatalog.find(Platform.of("Mac OS X", "aarch64"), Accelerator.CPU).orElseThrow().gpu());
        assertTrue(RuntimeCatalog.find(Platform.of("Mac OS X", "x86_64"), Accelerator.AUTO).isEmpty());
        assertTrue(RuntimeCatalog.find(Platform.of("FreeBSD", "amd64"), Accelerator.AUTO).isEmpty());
    }

    @Test
    void modelsArePinned() {
        for (String size : ModelCatalog.SIZES) {
            Artifact a = ModelCatalog.find(size).orElseThrow();
            assertEquals(ModelCatalog.modelId(size) + ".gguf", a.fileName());
            assertTrue(a.url().toString().matches("https://huggingface\\.co/pfnet/[^/]+/resolve/[0-9a-f]{40}/[^/]+"),
                    "a fixed revision, as the hash is: " + a.url());
        }
        assertTrue(ModelCatalog.find("70b").isEmpty());
    }

    @Test
    void serverCommandLine() {
        List<String> cmd = LlamaServerProcess.command(Path.of("llama-server"), Path.of("m.gguf"), 4321,
                new LlamaServerProcess.Options(2048, 2, 99, true));
        assertEquals(List.of("llama-server", "-m", "m.gguf", "--host", "127.0.0.1", "--port", "4321",
                "-c", "2048", "--parallel", "2", "-ngl", "99", "--no-webui", "--prio", "-1"), cmd);
    }


}

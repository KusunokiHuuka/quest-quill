package dev.ftbqtranslate.core.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerRegistryTest {
    @TempDir
    Path dir;

    @Test
    void registersAndUnregisters() throws IOException {
        ServerRegistry r = new ServerRegistry(dir, 111);
        r.register(222);
        assertEquals("222", Files.readString(dir.resolve("111.pid")));
        r.unregister();
        assertFalse(Files.exists(dir.resolve("111.pid")));
    }

    @Test
    void staleEntryIsRemovedButANonLlamaProcessIsNeverKilled() throws IOException {
        long self = ProcessHandle.current().pid();
        // a game pid that does not exist, pointing at a live process that is not llama-server (us)
        Files.writeString(dir.resolve("999999999.pid"), Long.toString(self));
        ServerRegistry r = new ServerRegistry(dir, 111);
        assertEquals(0, r.cleanupStale());
        assertFalse(Files.exists(dir.resolve("999999999.pid")));
        assertTrue(ProcessHandle.current().isAlive());
    }

    @Test
    void entryOfARunningGameIsKept() throws IOException {
        long self = ProcessHandle.current().pid();
        Files.writeString(dir.resolve(self + ".pid"), "999999999");
        new ServerRegistry(dir, 111).cleanupStale();
        assertTrue(Files.exists(dir.resolve(self + ".pid")));
    }
}

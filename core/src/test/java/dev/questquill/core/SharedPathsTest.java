package dev.questquill.core;

import org.junit.jupiter.api.Test;

import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedPathsTest {

    @Test
    void windowsUsesLocalAppData() {
        assertEquals(Path.of("C:/u/AppData/Local", "questquill"),
                SharedPaths.home(Map.of("LOCALAPPDATA", "C:/u/AppData/Local"), "Windows 11", "C:/u"));
    }

    @Test
    void overrideWins() {
        assertEquals(Path.of("/x/y"),
                SharedPaths.home(Map.of("QUESTQUILL_HOME", "/x/y", "LOCALAPPDATA", "C:/a"), "Windows 11", "C:/u"));
    }

    @Test
    void linuxUsesXdgOrLocalShare() {
        assertEquals(Path.of("/d", "questquill"), SharedPaths.home(Map.of("XDG_DATA_HOME", "/d"), "Linux", "/home/u"));
        assertEquals(Path.of("/home/u", ".local", "share", "questquill"), SharedPaths.home(Map.of(), "Linux", "/home/u"));
    }

    @Test
    void macUsesApplicationSupport() {
        assertEquals(Path.of("/Users/u", "Library", "Application Support", "questquill"),
                SharedPaths.home(Map.of(), "Mac OS X", "/Users/u"));
    }

    @Test
    void legacyFolderIsMovedOnceAndNeverOverwrites(@TempDir Path dir) throws IOException {
        Path legacy = dir.resolve(SharedPaths.LEGACY_DIR_NAME);
        Path home = dir.resolve(SharedPaths.DIR_NAME);
        Files.createDirectories(legacy.resolve("models"));
        Files.writeString(legacy.resolve("models/m.gguf"), "x");

        assertEquals(home, SharedPaths.adoptLegacy(legacy, home));
        assertTrue(Files.isRegularFile(home.resolve("models/m.gguf")));
        assertFalse(Files.exists(legacy));

        Files.createDirectories(legacy); // an old game made it again: the new folder stays as it is
        assertEquals(home, SharedPaths.adoptLegacy(legacy, home));
        assertTrue(Files.isDirectory(legacy));
    }
}

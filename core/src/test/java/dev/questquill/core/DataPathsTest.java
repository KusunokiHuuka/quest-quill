package dev.questquill.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataPathsTest {

    @Test
    void theFolderIsInTheGameInstance() {
        assertEquals(Path.of("/inst", "questquill"), DataPaths.home(Map.of(), Path.of("/inst")));
        assertEquals(Path.of("/x/y"), DataPaths.home(Map.of("QUESTQUILL_HOME", "/x/y"), Path.of("/inst")));
    }

    @Test
    void oldSharedFoldersUnderBothNames() {
        assertEquals(List.of(Path.of("C:/u/AppData/Local", "questquill"), Path.of("C:/u/AppData/Local", "ftbqtranslate")),
                DataPaths.oldSharedFolders(Map.of("LOCALAPPDATA", "C:/u/AppData/Local"), "Windows 11", "C:/u"));
        assertEquals(Path.of("/Users/u", "Library", "Application Support", "questquill"),
                DataPaths.oldSharedFolders(Map.of(), "Mac OS X", "/Users/u").get(0));
        assertEquals(Path.of("/d", "questquill"), DataPaths.oldSharedFolders(Map.of("XDG_DATA_HOME", "/d"), "Linux", "/h").get(0));
        assertEquals(Path.of("/h", ".local", "share", "questquill"), DataPaths.oldSharedFolders(Map.of(), "Linux", "/h").get(0));
    }

    @Test
    void downloadsMoveIntoTheInstanceAndTheRestIsDeleted(@TempDir Path dir) throws IOException {
        Path old = dir.resolve("AppData/questquill");
        write(old.resolve("models/m.gguf"), "model");
        write(old.resolve("models/m.gguf.verified"), "stamp");
        write(old.resolve("runtime/b1-cpu/llama-server.exe"), "exe");
        write(old.resolve("cache/translations.jsonl"), "{}");
        write(old.resolve("servers/1.json"), "{}");
        write(old.resolve("download-consent.txt"), "yes");
        Path home = dir.resolve("inst/questquill");

        assertTrue(DataPaths.retireOldShared(old, home));

        assertEquals("model", Files.readString(home.resolve("models/m.gguf")));
        assertTrue(Files.isRegularFile(home.resolve("models/m.gguf.verified")));
        assertTrue(Files.isRegularFile(home.resolve("runtime/b1-cpu/llama-server.exe")));
        assertFalse(Files.exists(home.resolve("cache")), "the old cache mixed every instance's text");
        assertFalse(Files.exists(home.resolve("download-consent.txt")));
        assertFalse(Files.exists(old));
    }

    @Test
    void whatTheInstanceAlreadyHasStaysAndTheOldCopyGoes(@TempDir Path dir) throws IOException {
        Path old = dir.resolve("old");
        write(old.resolve("models/a.gguf"), "old a");
        write(old.resolve("models/b.gguf"), "old b");
        Path home = dir.resolve("home");
        write(home.resolve("models/a.gguf"), "new a");

        assertTrue(DataPaths.retireOldShared(old, home));

        assertEquals("new a", Files.readString(home.resolve("models/a.gguf")));
        assertEquals("old b", Files.readString(home.resolve("models/b.gguf")));
        assertFalse(Files.exists(old));
    }

    @Test
    void aCopyCutShortIsNeverKeptAsTheFile(@TempDir Path dir) throws IOException {
        Path old = dir.resolve("old");
        write(old.resolve("models/m.gguf"), "whole model");
        Path home = dir.resolve("home");
        write(home.resolve("models/m.gguf" + DataPaths.PART_SUFFIX), "who"); // the game closed during the copy

        assertTrue(DataPaths.retireOldShared(old, home));

        assertEquals("whole model", Files.readString(home.resolve("models/m.gguf")));
        assertFalse(Files.exists(home.resolve("models/m.gguf" + DataPaths.PART_SUFFIX)));
        assertFalse(Files.exists(old));
    }

    @Test
    void nothingToDo(@TempDir Path dir) {
        assertTrue(DataPaths.retireOldShared(dir.resolve("missing"), dir.resolve("home")));
        assertTrue(DataPaths.retireOldShared(dir, dir), "the folder in use is never deleted");
        assertTrue(Files.isDirectory(dir));
    }

    @Test
    void legacyConfigFolderIsMovedOnceAndNeverOverwrites(@TempDir Path dir) throws IOException {
        Path legacy = dir.resolve(DataPaths.LEGACY_DIR_NAME);
        Path target = dir.resolve(DataPaths.DIR_NAME);
        write(legacy.resolve("overrides/a.json"), "x");

        assertEquals(target, DataPaths.adoptLegacy(legacy, target));
        assertTrue(Files.isRegularFile(target.resolve("overrides/a.json")));
        assertFalse(Files.exists(legacy));

        Files.createDirectories(legacy);
        assertEquals(target, DataPaths.adoptLegacy(legacy, target));
        assertTrue(Files.isDirectory(legacy));
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}

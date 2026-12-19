package dev.ftbqtranslate.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SharedPathsTest {

    @Test
    void windowsUsesLocalAppData() {
        assertEquals(Path.of("C:/u/AppData/Local", "ftbqtranslate"),
                SharedPaths.home(Map.of("LOCALAPPDATA", "C:/u/AppData/Local"), "Windows 11", "C:/u"));
    }

    @Test
    void overrideWins() {
        assertEquals(Path.of("/x/y"),
                SharedPaths.home(Map.of("FTBQTRANSLATE_HOME", "/x/y", "LOCALAPPDATA", "C:/a"), "Windows 11", "C:/u"));
    }

    @Test
    void linuxUsesXdgOrLocalShare() {
        assertEquals(Path.of("/d", "ftbqtranslate"), SharedPaths.home(Map.of("XDG_DATA_HOME", "/d"), "Linux", "/home/u"));
        assertEquals(Path.of("/home/u", ".local", "share", "ftbqtranslate"), SharedPaths.home(Map.of(), "Linux", "/home/u"));
    }

    @Test
    void macUsesApplicationSupport() {
        assertEquals(Path.of("/Users/u", "Library", "Application Support", "ftbqtranslate"),
                SharedPaths.home(Map.of(), "Mac OS X", "/Users/u"));
    }
}

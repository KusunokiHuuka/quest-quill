package dev.ftbqtranslate.core;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * The per-user folder shared by every game instance and Minecraft version: translation cache,
 * and (Phase 3) the llama.cpp runtime and models.
 *
 * <ul>
 *   <li>Windows: {@code %LOCALAPPDATA%\ftbqtranslate}</li>
 *   <li>macOS: {@code ~/Library/Application Support/ftbqtranslate}</li>
 *   <li>other: {@code $XDG_DATA_HOME/ftbqtranslate}, else {@code ~/.local/share/ftbqtranslate}</li>
 * </ul>
 * {@code FTBQTRANSLATE_HOME} overrides all of them.
 */
public final class SharedPaths {
    public static final String DIR_NAME = "ftbqtranslate";

    private SharedPaths() {
    }

    public static Path home() {
        return home(System.getenv(), System.getProperty("os.name", ""), System.getProperty("user.home", "."));
    }

    static Path home(Map<String, String> env, String osName, String userHome) {
        String override = env.get("FTBQTRANSLATE_HOME");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            String local = env.get("LOCALAPPDATA");
            if (local != null && !local.isBlank()) {
                return Path.of(local, DIR_NAME);
            }
            return Path.of(userHome, "AppData", "Local", DIR_NAME);
        }
        if (os.contains("mac")) {
            return Path.of(userHome, "Library", "Application Support", DIR_NAME);
        }
        String xdg = env.get("XDG_DATA_HOME");
        if (xdg != null && !xdg.isBlank()) {
            return Path.of(xdg, DIR_NAME);
        }
        return Path.of(userHome, ".local", "share", DIR_NAME);
    }

    /** The translation cache shared by all instances (JSONL, see {@code TranslationCache}). */
    public static Path cacheFile(Path home) {
        return home.resolve("cache").resolve("translations.jsonl");
    }
}

package dev.questquill.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The per-user folder shared by every game instance and Minecraft version: translation cache,
 * and (Phase 3) the llama.cpp runtime and models.
 *
 * <ul>
 *   <li>Windows: {@code %LOCALAPPDATA%\questquill}</li>
 *   <li>macOS: {@code ~/Library/Application Support/questquill}</li>
 *   <li>other: {@code $XDG_DATA_HOME/questquill}, else {@code ~/.local/share/questquill}</li>
 * </ul>
 * {@code QUESTQUILL_HOME} overrides all of them.
 */
public final class SharedPaths {
    private static final Logger LOG = Logger.getLogger(SharedPaths.class.getName());
    public static final String DIR_NAME = "questquill";
    /** The folder's name before the mod was renamed to Quest Quill. */
    public static final String LEGACY_DIR_NAME = "ftbqtranslate";

    private SharedPaths() {
    }

    /**
     * The folder; a folder left by the mod's old name is moved here first, so the downloaded
     * models (gigabytes) are kept.
     */
    public static Path home() {
        Map<String, String> env = System.getenv();
        Path home = home(env, System.getProperty("os.name", ""), System.getProperty("user.home", "."));
        String override = env.get("QUESTQUILL_HOME");
        if (override != null && !override.isBlank()) {
            return home;
        }
        return adoptLegacy(home.resolveSibling(LEGACY_DIR_NAME), home);
    }

    /**
     * Moves {@code legacy} to {@code target} when only the legacy one exists. Returns the folder
     * to use: the legacy one if it could not be moved (a game with the old version still running
     * it), so nothing is downloaded twice.
     */
    public static Path adoptLegacy(Path legacy, Path target) {
        if (!Files.isDirectory(legacy) || Files.exists(target)) {
            return target;
        }
        try {
            Files.move(legacy, target);
            LOG.info("moved " + legacy + " to " + target);
            return target;
        } catch (IOException e) {
            LOG.log(Level.WARNING, "could not move " + legacy + " to " + target + "; using it where it is", e);
            return legacy;
        }
    }

    static Path home(Map<String, String> env, String osName, String userHome) {
        String override = env.get("QUESTQUILL_HOME");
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

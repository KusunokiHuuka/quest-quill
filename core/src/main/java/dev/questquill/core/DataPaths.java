package dev.questquill.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Where the mod keeps its files: one folder in the game instance, {@code <game dir>/questquill},
 * holding the translation cache, the llama.cpp runtime and the models. Deleting the instance
 * deletes all of it; nothing is left elsewhere on the computer. {@code QUESTQUILL_HOME} overrides
 * the folder (development runs).
 *
 * <p>Up to 0.1.1 the folder was shared by every instance, in the user's application data;
 * {@link #retireOldShared} moves the downloads from there into the instance and deletes the rest.
 */
public final class DataPaths {
    private static final Logger LOG = Logger.getLogger(DataPaths.class.getName());
    public static final String DIR_NAME = "questquill";
    /** The folder's name before the mod was renamed to Quest Quill. */
    public static final String LEGACY_DIR_NAME = "ftbqtranslate";
    /** Kept from the old shared folder: the downloads (gigabytes). Everything else there is dropped. */
    private static final List<String> KEPT = List.of("models", "runtime");
    /** A file being copied across drives, see {@link #moveFile}. */
    static final String PART_SUFFIX = ".part";

    private DataPaths() {
    }

    public static Path home(Path gameDir) {
        return home(System.getenv(), gameDir);
    }

    static Path home(Map<String, String> env, Path gameDir) {
        String override = env.get("QUESTQUILL_HOME");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return gameDir.resolve(DIR_NAME);
    }

    /** True when {@code QUESTQUILL_HOME} picks the folder: the user's own files are then left alone. */
    public static boolean overridden() {
        String override = System.getenv("QUESTQUILL_HOME");
        return override != null && !override.isBlank();
    }

    /** The translation cache (JSONL, see {@code TranslationCache}). */
    public static Path cacheFile(Path home) {
        return home.resolve("cache").resolve("translations.jsonl");
    }

    /** The folders versions up to 0.1.1 shared between instances, under both of the mod's names. */
    public static List<Path> oldSharedFolders() {
        return oldSharedFolders(System.getenv(), System.getProperty("os.name", ""), System.getProperty("user.home", "."));
    }

    static List<Path> oldSharedFolders(Map<String, String> env, String osName, String userHome) {
        Path parent;
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            String local = env.get("LOCALAPPDATA");
            parent = local != null && !local.isBlank() ? Path.of(local) : Path.of(userHome, "AppData", "Local");
        } else if (os.contains("mac")) {
            parent = Path.of(userHome, "Library", "Application Support");
        } else {
            String xdg = env.get("XDG_DATA_HOME");
            parent = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(userHome, ".local", "share");
        }
        return List.of(parent.resolve(DIR_NAME), parent.resolve(LEGACY_DIR_NAME));
    }

    /**
     * Moves the downloads (runtime, models) of an old shared folder into {@code home} where
     * {@code home} has no such file yet, then deletes the old folder with everything else in it
     * (its translation cache mixed every instance's text, so it is not kept).
     *
     * <p>A move within one drive is a rename. Anything that cannot be moved or deleted now (a game
     * still running an old version holds it open) stays and is tried again at the next start.
     *
     * @return true when the old folder is gone (or never existed)
     */
    public static boolean retireOldShared(Path old, Path home) {
        if (!Files.isDirectory(old) || old.toAbsolutePath().normalize().equals(home.toAbsolutePath().normalize())) {
            return true;
        }
        for (String name : KEPT) {
            Path from = old.resolve(name);
            if (Files.isDirectory(from)) {
                try {
                    merge(from, home.resolve(name));
                } catch (IOException | RuntimeException e) {
                    LOG.log(Level.WARNING, "could not move " + from + " to " + home + "; trying again next time", e);
                    return false;
                }
            }
        }
        try {
            deleteTree(old);
            LOG.info("moved the downloads of " + old + " to " + home + " and deleted it");
            return true;
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "could not delete " + old + "; trying again next time", e);
            return false;
        }
    }

    /** Moves what {@code to} lacks from {@code from} into it; what {@code to} already has is left for deletion. */
    private static void merge(Path from, Path to) throws IOException {
        if (!Files.exists(to)) {
            Files.createDirectories(to.getParent());
            try {
                Files.move(from, to); // a rename on the same drive
                return;
            } catch (IOException e) {
                // another drive: a non-empty folder cannot be moved in one go, its files can
                Files.createDirectories(to);
            }
        }
        if (!Files.isDirectory(to)) {
            return;
        }
        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> s = Files.newDirectoryStream(from)) {
            s.forEach(entries::add);
        }
        // a copy cut short is harmless: a model's ".verified" stamp holds its size and time, and
        // the installer checks the hash again when they do not match
        for (Path entry : entries) {
            Path target = to.resolve(entry.getFileName().toString());
            if (entry.getFileName().toString().endsWith(PART_SUFFIX)) {
                continue; // a temporary copy, never one of the downloads
            }
            if (Files.isDirectory(entry)) {
                merge(entry, target);
            } else if (!Files.exists(target)) {
                moveFile(entry, target);
            }
        }
    }

    /**
     * A rename on one drive. Across drives the file is copied under a temporary name and renamed
     * when complete: a copy cut short (the game closed during it) never takes the file's name, so
     * the next start copies it again instead of keeping the broken one and deleting the original.
     */
    static void moveFile(Path from, Path to) throws IOException {
        Path part = to.resolveSibling(to.getFileName() + PART_SUFFIX);
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
            Files.deleteIfExists(part); // left by an earlier copy that was cut short
            return;
        } catch (AtomicMoveNotSupportedException e) {
            // another drive
        }
        Files.copy(from, part, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        Files.move(part, to, StandardCopyOption.ATOMIC_MOVE);
        Files.delete(from);
    }

    private static void deleteTree(Path root) throws IOException {
        List<Path> all;
        try (Stream<Path> s = Files.walk(root)) {
            all = new ArrayList<>(s.toList());
        }
        all.sort(Comparator.reverseOrder()); // children before their folder
        IOException first = null;
        for (Path p : all) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                if (first == null) {
                    first = e;
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    /**
     * Moves {@code legacy} to {@code target} when only the legacy one exists (the config folder
     * under the mod's old id). Returns the folder to use: the legacy one if it could not be moved.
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
}

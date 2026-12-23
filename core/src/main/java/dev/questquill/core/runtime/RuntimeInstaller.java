package dev.questquill.core.runtime;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Installs llama.cpp and the model into the mod's folder in the game instance:
 * <pre>
 *   runtime/&lt;build&gt;-&lt;variant&gt;/   extracted release (+ install.properties)
 *   runtime/dl/                      archives while installing
 *   models/&lt;file&gt;.gguf               model (+ .verified once its hash matched)
 * </pre>
 * Everything is checked against the pinned hashes before it is used.
 */
public final class RuntimeInstaller {
    private static final String MARKER = "install.properties";
    private static final Duration LEFTOVER_AGE = Duration.ofHours(1);

    /** What the installer is doing, for a progress display. */
    public interface Listener {
        void step(Step step, String what, long done, long total);
    }

    public enum Step { DOWNLOADING, VERIFYING, EXTRACTING }

    private final Path home;
    private final Platform platform;
    private final Downloader downloader;

    public RuntimeInstaller(Path home, Platform platform, Downloader downloader) {
        this.home = home;
        this.platform = platform;
        this.downloader = downloader;
    }

    public Path runtimeDir(RuntimeCatalog.RuntimeSpec spec) {
        return home.resolve("runtime").resolve(spec.id());
    }

    public Path modelFile(Artifact model) {
        return home.resolve("models").resolve(model.fileName());
    }

    /** The installed {@code llama-server}, if this exact build is installed. Cheap. */
    public Optional<Path> installedServer(RuntimeCatalog.RuntimeSpec spec) {
        Path dir = runtimeDir(spec);
        Path marker = dir.resolve(MARKER);
        if (!Files.isRegularFile(marker)) {
            return Optional.empty();
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(marker, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            return Optional.empty();
        }
        if (!archiveHashes(spec).equals(p.getProperty("archives"))) {
            return Optional.empty();
        }
        Path exe = dir.resolve(p.getProperty("server", ""));
        return Files.isRegularFile(exe) ? Optional.of(exe) : Optional.empty();
    }

    /** True when the model file has been hash-checked and not changed since. Cheap. */
    public boolean isModelVerified(Artifact model) {
        Path file = modelFile(model);
        Path stamp = stamp(file);
        try {
            if (!Files.isRegularFile(file) || !Files.isRegularFile(stamp) || Files.size(file) != model.size()) {
                return false;
            }
            return Files.readString(stamp, StandardCharsets.UTF_8).strip().equals(stampText(file, model));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Bytes that still have to be downloaded: zero when everything is installed, or present and
     * only needs hashing. Decides whether the player has to agree to a download.
     */
    public long bytesToDownload(RuntimeCatalog.RuntimeSpec spec, Artifact model) {
        long total = 0;
        if (installedServer(spec).isEmpty()) {
            for (Artifact a : spec.archives()) {
                if (!hasFullFile(home.resolve("runtime").resolve("dl").resolve(a.fileName()), a)) {
                    total += a.size();
                }
            }
        }
        if (!hasFullFile(modelFile(model), model)) {
            total += model.size();
        }
        return total;
    }

    private static boolean hasFullFile(Path p, Artifact a) {
        try {
            return Files.isRegularFile(p) && Files.size(p) == a.size();
        } catch (IOException e) {
            return false;
        }
    }

    /** Downloads (if needed), verifies and extracts the runtime. Returns {@code llama-server}. */
    public Path installRuntime(RuntimeCatalog.RuntimeSpec spec, Listener listener, BooleanSupplier cancelled) throws IOException {
        Optional<Path> existing = installedServer(spec);
        if (existing.isPresent()) {
            return existing.get();
        }
        Path dl = home.resolve("runtime").resolve("dl");
        for (Artifact a : spec.archives()) {
            downloader.download(a, dl.resolve(a.fileName()),
                    (d, t) -> listener.step(Step.DOWNLOADING, a.fileName(), d, t), cancelled);
        }
        Path dir = runtimeDir(spec);
        deleteLeftovers(dir.getParent(), spec.id() + ".tmp-");
        Path tmp = dir.resolveSibling(spec.id() + ".tmp-" + UUID.randomUUID().toString().substring(0, 8));
        try {
            for (Artifact a : spec.archives()) {
                listener.step(Step.EXTRACTING, a.fileName(), 0, a.size());
                Archives.extract(dl.resolve(a.fileName()), tmp);
            }
            String exeName = platform.executable("llama-server");
            Path exe;
            try (Stream<Path> s = Files.walk(tmp)) {
                exe = s.filter(p -> p.getFileName().toString().equals(exeName) && Files.isRegularFile(p))
                        .findFirst()
                        .orElseThrow(() -> new IOException(exeName + " not found in " + spec.archives()));
            }
            if (platform.os() != Platform.Os.WINDOWS && !exe.toFile().setExecutable(true)) {
                throw new IOException("cannot make " + exe + " executable");
            }
            Properties p = new Properties();
            p.setProperty("build", RuntimeCatalog.BUILD);
            p.setProperty("archives", archiveHashes(spec));
            p.setProperty("server", tmp.relativize(exe).toString().replace('\\', '/'));
            try (Writer w = Files.newBufferedWriter(tmp.resolve(MARKER), StandardCharsets.UTF_8)) {
                p.store(w, "questquill: installed llama.cpp " + RuntimeCatalog.BUILD);
            }
            // only reached when the folder does not verify (installedServer was empty): nothing to keep
            if (Files.exists(dir)) {
                deleteTree(dir);
            }
            try {
                Files.move(tmp, dir, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, dir);
            }
        } catch (IOException | RuntimeException e) {
            try {
                deleteTree(tmp);
            } catch (IOException ignored) {
                // leftover temp folder, removed next time
            }
            throw e;
        }
        for (Artifact a : spec.archives()) {
            Files.deleteIfExists(dl.resolve(a.fileName()));
        }
        return installedServer(spec).orElseThrow(() -> new IOException("runtime install did not verify: " + dir));
    }

    /** Downloads (if needed) and verifies the model. */
    public Path installModel(Artifact model, Listener listener, BooleanSupplier cancelled) throws IOException {
        Path file = modelFile(model);
        if (isModelVerified(model)) {
            return file;
        }
        if (hasFullFile(file, model)) {
            String sha = Downloader.sha256(file, (d, t) -> listener.step(Step.VERIFYING, model.fileName(), d, t), model.size());
            if (sha.equals(model.sha256())) {
                Files.writeString(stamp(file), stampText(file, model), StandardCharsets.UTF_8);
                return file;
            }
            Files.delete(file);
        }
        downloader.download(model, file, (d, t) -> listener.step(Step.DOWNLOADING, model.fileName(), d, t), cancelled);
        Files.writeString(stamp(file), stampText(file, model), StandardCharsets.UTF_8);
        return file;
    }

    private static Path stamp(Path file) {
        return file.resolveSibling(file.getFileName() + ".verified");
    }

    private static String stampText(Path file, Artifact model) throws IOException {
        return model.sha256() + " " + Files.size(file) + " " + Files.getLastModifiedTime(file).toMillis();
    }

    private static String archiveHashes(RuntimeCatalog.RuntimeSpec spec) {
        List<String> h = spec.archives().stream().map(Artifact::sha256).toList();
        return h.stream().collect(Collectors.joining(","));
    }

    /** Temporary folders of installs that were cut short; a fresh one may be another game's. */
    private static void deleteLeftovers(Path parent, String prefix) {
        if (!Files.isDirectory(parent)) {
            return;
        }
        long old = System.currentTimeMillis() - LEFTOVER_AGE.toMillis();
        try (DirectoryStream<Path> s = Files.newDirectoryStream(parent, prefix + "*")) {
            for (Path p : s) {
                if (Files.getLastModifiedTime(p).toMillis() < old) {
                    deleteTree(p);
                }
            }
        } catch (IOException | DirectoryIteratorException e) {
            // still in use: next time
        }
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}

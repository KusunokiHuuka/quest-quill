package dev.questquill.core.runtime;

import dev.questquill.core.engine.BackendException;
import dev.questquill.core.engine.GenerationOptions;
import dev.questquill.core.engine.LlamaServerBackend;
import dev.questquill.core.engine.Problem;
import dev.questquill.core.engine.TranslationBackend;
import dev.questquill.core.prompt.PfmlPrompt;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A backend that runs its own llama-server: installs llama.cpp and the model on first use (only
 * with the player's consent), starts the server when the first request comes, warms it up, and
 * stops it after an idle period to free VRAM. Requests made while it starts simply wait.
 */
public final class ManagedServerBackend implements TranslationBackend, AutoCloseable {
    private static final Logger LOG = Logger.getLogger(ManagedServerBackend.class.getName());
    private static final Duration RETRY_AFTER_FAILURE = Duration.ofSeconds(10);
    private static final Duration WAIT_FOR_PREVIOUS = Duration.ofSeconds(90);

    /**
     * Completes when every closed backend's server is gone. A new backend (the player changed the
     * model) waits for it before starting, so two servers never hold VRAM or the log at once, even
     * when the old one was closed halfway through its download or start.
     */
    private static CompletableFuture<Void> previousShutdown = CompletableFuture.completedFuture(null);

    public enum Phase { STOPPED, DOWNLOADING, VERIFYING, EXTRACTING, STARTING, READY, FAILED }

    /** For a progress display. {@code detail} is a file name or an error message. */
    public record Status(Phase phase, String detail, long done, long total) {
        static final Status STOPPED = new Status(Phase.STOPPED, "", 0, 0);
    }

    /**
     * @param runtime      the llama.cpp build, or null when this platform has none
     * @param model        the GGUF to run
     * @param options      server flags
     * @param idleStop     stop the server after this long without requests
     * @param startTimeout loading a model from a slow disk can take a while
     */
    public record Config(RuntimeCatalog.RuntimeSpec runtime, Artifact model, LlamaServerProcess.Options options,
                         Duration idleStop, Duration startTimeout) {
    }

    /** Files must be downloaded and the player has not agreed yet. */
    public static final class ConsentRequiredException extends BackendException {
        public final long bytes;

        public ConsentRequiredException(long bytes) {
            super("download of " + bytes + " bytes needs the player's consent");
            this.bytes = bytes;
        }
    }

    /** No llama.cpp build for this OS/CPU: use an external server instead. */
    public static final class UnsupportedPlatformException extends BackendException {
        public UnsupportedPlatformException(String platform) {
            super("no llama.cpp build for " + platform);
        }
    }

    private record Ready(LlamaServerProcess process, LlamaServerBackend backend) {
    }

    private final Config config;
    private final RuntimeInstaller installer;
    private final ServerRegistry registry;
    private final Path log;
    private final BooleanSupplier consented;
    private final String platform;
    private final ExecutorService starter = Executors.newSingleThreadExecutor(r -> daemon(r, "questquill-server-start"));
    private final ScheduledExecutorService idleTimer = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "questquill-server-idle"));
    private final AtomicInteger inflight = new AtomicInteger();

    private CompletableFuture<Ready> ready;
    private long failedAt;
    private volatile long lastUsed = System.nanoTime();
    private volatile Status status = Status.STOPPED;
    private volatile boolean closed;

    public ManagedServerBackend(Config config, RuntimeInstaller installer, ServerRegistry registry, Path log,
                                BooleanSupplier consented, String platform) {
        this.config = config;
        this.installer = installer;
        this.registry = registry;
        this.log = log;
        this.consented = consented;
        this.platform = platform;
        long period = Math.max(1, Math.min(30, config.idleStop().toSeconds() / 4));
        idleTimer.scheduleAtFixedRate(this::stopIfIdle, period, period, TimeUnit.SECONDS);
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    }

    public Status status() {
        return status;
    }

    /** Bytes the next start would download (0 when installed). Cheap; for the consent prompt. */
    public long bytesToDownload() {
        return config.runtime() == null ? 0 : installer.bytesToDownload(config.runtime(), config.model());
    }

    public boolean isSupported() {
        return config.runtime() != null;
    }

    @Override
    public CompletableFuture<String> complete(String prompt, GenerationOptions options) {
        return ready().thenCompose(r -> {
            inflight.incrementAndGet();
            return r.backend.complete(prompt, options).handle((s, err) -> {
                inflight.decrementAndGet();
                lastUsed = System.nanoTime();
                if (err == null) {
                    return s;
                }
                Throwable cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                CompletionException failure = new CompletionException(own(r.process, cause));
                if (!r.process.isAlive()) {
                    LOG.warning("llama-server died: " + r.process.logTail());
                    stop(r);
                }
                throw failure;
            });
        });
    }

    /** The advice for a server of the player's own does not fit the one run here. */
    private static Throwable own(LlamaServerProcess process, Throwable cause) {
        if (!(cause instanceof BackendException b)) {
            return cause;
        }
        return switch (b.problem()) {
            case CONNECT -> new BackendException(process.outOfMemory() ? Problem.OUT_OF_MEMORY : Problem.STOPPED,
                    "llama-server is gone: " + b.getMessage(), b);
            case LOADING, SERVER_ERROR, BAD_RESPONSE -> new BackendException(b.getMessage(), b.getCause());
            default -> cause;
        };
    }

    /** Starts the server ahead of the first request (e.g. when the quest book opens). */
    public void prestart() {
        if (bytesToDownload() == 0 || consented.getAsBoolean()) {
            ready();
        }
    }

    private synchronized CompletableFuture<Ready> ready() {
        if (closed) {
            return CompletableFuture.failedFuture(new BackendException("translation engine is shut down"));
        }
        if (ready != null) {
            if (!ready.isDone()) {
                return ready;
            }
            if (!ready.isCompletedExceptionally()) {
                Ready r = ready.join();
                if (r.process.isAlive()) {
                    return ready;
                }
                stop(r);
            } else if (System.nanoTime() - failedAt < RETRY_AFTER_FAILURE.toNanos()) {
                return ready;
            }
        }
        CompletableFuture<Ready> f = CompletableFuture.supplyAsync(this::startBlocking, starter);
        f.whenComplete((r, err) -> {
            if (err != null) {
                synchronized (this) {
                    failedAt = System.nanoTime();
                }
                Throwable cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                if (!(cause instanceof ConsentRequiredException)) {
                    status = new Status(Phase.FAILED, String.valueOf(cause.getMessage()), 0, 0);
                    LOG.log(Level.WARNING, "could not start llama-server", cause);
                } else {
                    status = Status.STOPPED;
                }
            }
        });
        ready = f;
        return f;
    }

    private Ready startBlocking() {
        if (config.runtime() == null) {
            throw new UnsupportedPlatformException(platform);
        }
        long bytes = installer.bytesToDownload(config.runtime(), config.model());
        if (bytes > 0 && !consented.getAsBoolean()) {
            throw new ConsentRequiredException(bytes);
        }
        try {
            awaitPreviousShutdown();
            if (closed) {
                throw new BackendException("translation engine is shut down");
            }
            int stopped = registry.cleanupStale();
            if (stopped > 0) {
                LOG.info("stopped " + stopped + " llama-server(s) left by a crashed game");
            }
            RuntimeInstaller.Listener listener = (step, what, done, total) ->
                    status = new Status(Phase.valueOf(step.name()), what, done, total);
            Path exe;
            Path model;
            try {
                if (bytes > 0) {
                    checkDiskSpace(bytes);
                }
                exe = installer.installRuntime(config.runtime(), listener, () -> closed);
                model = installer.installModel(config.model(), listener, () -> closed);
            } catch (IOException e) {
                throw notInstalled(e);
            }

            status = new Status(Phase.STARTING, config.model().fileName(), 0, 0);
            LlamaServerProcess.Options o = config.options();
            if (!config.runtime().gpu()) {
                o = new LlamaServerProcess.Options(o.contextSize(), o.parallel(), 0, o.lowPriority());
            }
            LlamaServerProcess process = LlamaServerProcess.start(exe, model, o, log, config.startTimeout(), () -> closed);
            try {
                registry.register(process.pid());
            } catch (IOException e) {
                // only needed to clean up after a crash: the server is still used, and stopped as usual
                LOG.log(Level.WARNING, "could not record the running llama-server", e);
            }
            LlamaServerBackend backend = new LlamaServerBackend(process.baseUri(), LlamaServerBackend.defaultClient());
            warmUp(backend, () -> closed);
            if (closed) {
                process.close();
                registry.unregister();
                throw new BackendException("translation engine is shut down");
            }
            lastUsed = System.nanoTime();
            status = new Status(Phase.READY, config.model().fileName(), 0, 0);
            LOG.info("llama-server ready at " + process.baseUri() + " (pid " + process.pid() + ")");
            return new Ready(process, backend);
        } catch (IOException e) {
            throw new BackendException("could not start the translation engine: " + e.getMessage(), e);
        }
    }

    private Path home() {
        return installer.modelFile(config.model()).getParent().getParent();
    }

    private void checkDiskSpace(long bytes) throws IOException {
        Path home = home();
        java.nio.file.Files.createDirectories(home);
        long free = java.nio.file.Files.getFileStore(home).getUsableSpace();
        long need = bytes + (bytes / 10) + (200L << 20);
        if (free < need) {
            throw diskFull(home, need, free, null);
        }
    }

    private static BackendException diskFull(Path home, long need, long free, IOException cause) {
        return new BackendException(Problem.DISK_FULL, "not enough disk space in " + home + ": " + (need >> 20)
                + " MB needed, " + (free >> 20) + " MB free", cause, gigabytes(need - free), home.toString());
    }

    /** Rounded up, so that freeing this much is enough: "0.1 GB", "2.4 GB". */
    static String gigabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f GB", Math.ceil(bytes * 10.0 / (1L << 30)) / 10);
    }

    /** What kept the engine's files from being installed. */
    private BackendException notInstalled(IOException e) {
        String message = "could not install the translation engine: " + e.getMessage();
        if (e instanceof Downloader.ChecksumException) {
            return new BackendException(Problem.BAD_DOWNLOAD, message, e);
        }
        Path home = home();
        try {
            // the disk filled up while downloading: the system's own message is in its language
            long free = java.nio.file.Files.getFileStore(home).getUsableSpace();
            if (free < 50L << 20) {
                return diskFull(home, bytesToDownload() + (200L << 20), free, e);
            }
        } catch (IOException ignored) {
            // cannot tell
        }
        return e instanceof Downloader.DownloadException
                ? new BackendException(Problem.DOWNLOAD, message, e)
                : new BackendException(Problem.FILES, message, e, home.toString());
    }

    private static void awaitPreviousShutdown() {
        CompletableFuture<Void> previous;
        synchronized (ManagedServerBackend.class) {
            previous = previousShutdown;
        }
        if (previous.isDone()) {
            return;
        }
        try {
            previous.get(WAIT_FOR_PREVIOUS.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendException("interrupted while the previous server stopped");
        } catch (Exception e) {
            LOG.log(Level.WARNING, "the previous llama-server did not stop in time; starting anyway", e);
        }
    }

    /**
     * The first request after start compiles GPU shaders; do it before the player waits on it.
     * Gives up as soon as the backend is closed (at most 60 s otherwise).
     */
    private static void warmUp(LlamaServerBackend backend, BooleanSupplier cancelled) {
        String prompt = PfmlPrompt.build("Hello.", "en", "ja", null, null, List.of());
        CompletableFuture<String> f = backend.complete(prompt, new GenerationOptions(4, 0));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        try {
            while (!cancelled.getAsBoolean() && System.nanoTime() < deadline) {
                try {
                    f.get(500, TimeUnit.MILLISECONDS);
                    return;
                } catch (java.util.concurrent.TimeoutException ignored) {
                    // check for close, then wait on
                }
            }
            f.cancel(true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOG.log(Level.FINE, "warm-up request failed", e);
        }
    }

    private void stopIfIdle() {
        CompletableFuture<Ready> f;
        synchronized (this) {
            f = ready;
        }
        if (f == null || !f.isDone() || f.isCompletedExceptionally()) {
            return;
        }
        if (inflight.get() == 0 && System.nanoTime() - lastUsed > config.idleStop().toNanos()) {
            LOG.info("llama-server idle for " + config.idleStop().toMinutes() + " min, stopping it");
            stop(f.join());
        }
    }

    private void stop(Ready r) {
        synchronized (this) {
            if (ready != null && ready.isDone() && !ready.isCompletedExceptionally() && ready.join() == r) {
                ready = null;
            }
        }
        r.process.close();
        registry.unregister();
        status = Status.STOPPED;
    }

    /**
     * Stops the server, waiting for the process. Safe to call more than once. A server still
     * downloading or starting stops by itself once it sees the close; the next backend waits for
     * that ({@link #previousShutdown}).
     */
    @Override
    public void close() {
        closeAsync(Runnable::run);
    }

    /**
     * Like {@link #close}, but the process is stopped on {@code executor} (stopping waits for it).
     * The next backend waits for the stop from the moment this returns, so it never starts while
     * the old server is still running. If the executor refuses the task, it runs here.
     */
    public void closeAsync(Executor executor) {
        if (closed) {
            return;
        }
        closed = true;
        idleTimer.shutdownNow();
        CompletableFuture<Ready> f;
        synchronized (this) {
            f = ready;
        }
        CompletableFuture<Void> gone = new CompletableFuture<>();
        synchronized (ManagedServerBackend.class) {
            previousShutdown = CompletableFuture.allOf(previousShutdown, gone);
        }
        starter.shutdown();
        if (f == null) {
            gone.complete(null);
            return;
        }
        Executor orHere = task -> {
            try {
                executor.execute(task);
            } catch (RejectedExecutionException e) {
                task.run();
            }
        };
        f.whenCompleteAsync((r, err) -> {
            try {
                if (r != null) {
                    stop(r);
                }
            } finally {
                gone.complete(null);
            }
        }, orHere);
    }

    /** Completes when every closed backend's server is gone (for tests). */
    static CompletableFuture<Void> previousShutdown() {
        synchronized (ManagedServerBackend.class) {
            return previousShutdown;
        }
    }

    @Override
    public String name() {
        return "managed llama-server";
    }
}

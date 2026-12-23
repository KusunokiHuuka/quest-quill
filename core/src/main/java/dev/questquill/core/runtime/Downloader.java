package dev.questquill.core.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Downloads an {@link Artifact} to a file: resumes a partial download ({@code .part}, HTTP Range),
 * verifies size and SHA-256, and only then moves it into place. A stalled connection is dropped
 * and resumed.
 */
public final class Downloader {
    private static final int BUFFER = 1 << 20;
    private static final int ATTEMPTS = 4;

    /** Called with bytes done and the total, from the download thread. */
    public interface Progress {
        void update(long done, long total);
    }

    private final HttpClient client;
    private final Duration stallTimeout;
    /** One thread for every downloader: a new one is made each time the player changes the model. */
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "questquill-download-watchdog");
        t.setDaemon(true);
        return t;
    });

    public Downloader(HttpClient client, Duration stallTimeout) {
        this.client = client;
        this.stallTimeout = stallTimeout;
    }

    private static final HttpClient SHARED = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build();

    /** Shared: one client (and its threads) however often downloaders are made. */
    public static HttpClient defaultClient() {
        return SHARED;
    }

    /**
     * Makes {@code target} hold the artifact. An existing file of the right size is hashed and
     * kept when it matches.
     */
    public void download(Artifact a, Path target, Progress progress, BooleanSupplier cancelled) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        if (Files.isRegularFile(target) && Files.size(target) == a.size()) {
            if (a.sha256().equals(sha256(target, progress, a.size()))) {
                return;
            }
            Files.delete(target);
        }
        Path part = target.resolveSibling(target.getFileName() + ".part");
        IOException last = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            if (cancelled.getAsBoolean()) {
                throw new InterruptedIOException("download cancelled");
            }
            try {
                fetch(a, part, progress, cancelled);
                last = null;
                break;
            } catch (ChecksumException e) {
                Files.deleteIfExists(part);
                throw e;
            } catch (IOException e) {
                last = e;
                if (cancelled.getAsBoolean()) {
                    throw e;
                }
                if (attempt < ATTEMPTS) {
                    sleep(Math.min(8000, 1000L << attempt));
                }
            }
        }
        if (last instanceof FileSystemException) {
            throw last;
        }
        if (last != null) {
            throw new DownloadException(last);
        }
        try {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void fetch(Artifact a, Path part, Progress progress, BooleanSupplier cancelled) throws IOException {
        long have = Files.isRegularFile(part) ? Files.size(part) : 0;
        if (have > a.size()) {
            Files.delete(part);
            have = 0;
        }
        MessageDigest md = digest();
        if (have > 0) {
            try (InputStream in = Files.newInputStream(part)) {
                byte[] buf = new byte[BUFFER];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            }
        }
        if (have < a.size()) {
            HttpRequest.Builder req = HttpRequest.newBuilder(a.url())
                    .timeout(Duration.ofSeconds(60))
                    .header("User-Agent", "questquill-downloader")
                    .GET();
            if (have > 0) {
                req.header("Range", "bytes=" + have + "-");
            }
            HttpResponse<InputStream> resp;
            try {
                resp = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("download interrupted");
            }
            int status = resp.statusCode();
            boolean append;
            if (status == 206 && have > 0) {
                append = true;
            } else if (status == 200) {
                append = false;
                have = 0;
                md.reset();
            } else {
                resp.body().close();
                if (status == 416) {
                    Files.deleteIfExists(part);
                }
                throw new IOException("HTTP " + status + " for " + a.url());
            }
            copy(resp.body(), part, append, md, have, a.size(), progress, cancelled);
        }
        long size = Files.size(part);
        if (size != a.size()) {
            throw new IOException("incomplete download of " + a.fileName() + ": " + size + " of " + a.size() + " bytes");
        }
        String got = HexFormat.of().formatHex(md.digest());
        if (!got.equals(a.sha256())) {
            throw new ChecksumException("SHA-256 mismatch for " + a.fileName() + ": expected " + a.sha256() + ", got " + got);
        }
    }

    private void copy(InputStream body, Path part, boolean append, MessageDigest md, long start, long total,
                      Progress progress, BooleanSupplier cancelled) throws IOException {
        AtomicLong lastProgress = new AtomicLong(System.nanoTime());
        ScheduledFuture<?> dog = WATCHDOG.scheduleAtFixedRate(() -> {
            if (System.nanoTime() - lastProgress.get() > stallTimeout.toNanos() || cancelled.getAsBoolean()) {
                try {
                    body.close();
                } catch (IOException ignored) {
                    // the reader sees the closed stream
                }
            }
        }, 1, 1, TimeUnit.SECONDS);
        StandardOpenOption mode = append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING;
        try (InputStream in = body;
             OutputStream out = Files.newOutputStream(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE, mode)) {
            byte[] buf = new byte[BUFFER];
            long done = start;
            long reported = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                md.update(buf, 0, n);
                done += n;
                lastProgress.set(System.nanoTime());
                if (done - reported >= 4 * BUFFER || done == total) {
                    progress.update(done, total);
                    reported = done;
                }
                if (done > total) {
                    throw new IOException("server sent more than " + total + " bytes");
                }
            }
        } finally {
            dog.cancel(false);
        }
        if (cancelled.getAsBoolean()) {
            throw new InterruptedIOException("download cancelled");
        }
    }

    /** SHA-256 of a file, reporting progress (hashing a 5 GB model takes a while). */
    public static String sha256(Path file, Progress progress, long total) throws IOException {
        MessageDigest md = digest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[BUFFER];
            long done = 0;
            long reported = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                done += n;
                if (done - reported >= 64L * BUFFER) {
                    progress.update(done, total);
                    reported = done;
                }
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long ms) throws InterruptedIOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted");
        }
    }

    /** Not downloaded after every attempt; what arrived is kept, and the next download goes on from there. */
    public static final class DownloadException extends IOException {
        public DownloadException(IOException cause) {
            super(cause.getMessage() != null ? cause.getMessage() : cause.toString(), cause);
        }
    }

    /** The bytes arrived but are not the pinned file: never retried, never used. */
    public static final class ChecksumException extends IOException {
        public ChecksumException(String message) {
            super(message);
        }
    }
}

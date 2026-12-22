package dev.questquill.core.cache;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Translations keyed by {@link CacheKey}, kept in memory and appended to a JSONL file.
 *
 * <p>Each line is {@code {"k":key,"v":translation,"q":quality,"t":epochSeconds}}; a later line
 * for the same key wins, which is how a forced re-translation overwrites. Writes are batched on a
 * background thread. Two games started from one instance share the file: appends and compaction
 * hold an OS lock on a sibling {@code .lock} file, so lines never interleave.
 *
 * <p>Reads ({@link #get}) are a map lookup and safe on the render thread.
 */
public final class TranslationCache implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(TranslationCache.class.getName());
    private static final long FLUSH_DELAY_MS = 2000;

    public enum Quality {
        /** Translated with all markup intact. */
        OK("ok"),
        /** Translated without inner styling, because the tags did not survive. */
        STRIPPED("stripped");

        final String code;

        Quality(String code) {
            this.code = code;
        }

        static Quality of(String code) {
            return "stripped".equals(code) ? STRIPPED : OK;
        }
    }

    public record Entry(String value, Quality quality) {
    }

    private final Path file;
    private final Path lockFile;
    private final Map<String, Entry> map = new ConcurrentHashMap<>();
    /** Keys whose translation failed for good this session ({@link #markFailed}); never written. */
    private final Set<String> failed = ConcurrentHashMap.newKeySet();
    private final List<String> pending = new ArrayList<>();
    private final ScheduledExecutorService writer;
    private final ReentrantLock ioLock = new ReentrantLock();
    private boolean flushScheduled;
    private volatile boolean closed;

    private TranslationCache(Path file) {
        this.file = file;
        this.lockFile = file.resolveSibling(file.getFileName() + ".lock");
        ScheduledThreadPoolExecutor w = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "questquill-cache-writer");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        // close() writes the rest itself: do not sit out the delay of a planned write
        w.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.writer = w;
    }

    /** Loads the file (creating its directory if needed). Blocking: call it off the render thread. */
    public static TranslationCache open(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        TranslationCache cache = new TranslationCache(file);
        cache.load();
        return cache;
    }

    private void load() throws IOException {
        if (!Files.exists(file)) {
            return;
        }
        int lines = 0;
        try (Lock ignored = lock(); BufferedReader r = new BufferedReader(
                // not Files.newBufferedReader: that one fails on a character cut in half by a crash
                new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                lines++;
                try {
                    JsonObject o = JsonParser.parseString(line).getAsJsonObject();
                    map.put(o.get("k").getAsString(),
                            new Entry(o.get("v").getAsString(), Quality.of(o.has("q") ? o.get("q").getAsString() : "ok")));
                } catch (RuntimeException e) {
                    // A torn last line from a crash: skip it, compaction drops it.
                    LOG.log(Level.FINE, "skipping bad cache line", e);
                }
            }
        }
        if (lines > map.size() * 3 / 2 + 1000) {
            compact();
        }
    }

    public Optional<Entry> get(String key) {
        return Optional.ofNullable(map.get(key));
    }

    /**
     * The model could not translate this text (every attempt broke the markup). Remembered until
     * the game closes, so it is not asked again each time; a later {@link #put} takes it back.
     */
    public void markFailed(String key) {
        failed.add(key);
    }

    public boolean isFailed(String key) {
        return failed.contains(key);
    }

    public int size() {
        return map.size();
    }

    public void put(String key, String value, Quality quality) {
        JsonObject o = new JsonObject();
        o.addProperty("k", key);
        o.addProperty("v", value);
        o.addProperty("q", quality.code);
        o.addProperty("t", Instant.now().getEpochSecond());
        synchronized (pending) {
            // checked under the same lock close() sets it with: the writer is never used after shutdown
            if (closed) {
                return;
            }
            map.put(key, new Entry(value, quality));
            failed.remove(key);
            pending.add(o.toString());
            scheduleFlush(FLUSH_DELAY_MS);
        }
    }

    /** Call holding {@code pending}. */
    private void scheduleFlush(long delayMs) {
        if (!flushScheduled && !closed) {
            flushScheduled = true;
            writer.schedule(this::flushQuietly, delayMs, TimeUnit.MILLISECONDS);
        }
    }

    /** Writes pending entries now. Blocking. */
    public void flush() throws IOException {
        synchronized (pending) {
            flushScheduled = false;
            if (pending.isEmpty()) {
                return;
            }
        }
        // the batch is taken under the file lock: a clear() cannot fall between taking and writing it
        try (Lock ignored = lock()) {
            List<String> batch;
            synchronized (pending) {
                if (pending.isEmpty()) {
                    return;
                }
                batch = new ArrayList<>(pending);
                pending.clear();
            }
            try {
                append(batch);
            } catch (IOException | RuntimeException e) {
                // keep the lines for the next try (a file briefly locked by a virus scanner, say).
                // A partly written batch is written again: the file allows a key twice, the last wins.
                synchronized (pending) {
                    pending.addAll(0, batch);
                }
                throw e;
            }
        }
    }

    /** Call holding {@link #lock()}. */
    private void append(List<String> batch) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                     StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
            if (endsWithoutNewline(file)) {
                w.write('\n'); // a torn line from a crash must not swallow the next entry
            }
            for (String line : batch) {
                w.write(line);
                w.write('\n');
            }
        }
    }

    private static boolean endsWithoutNewline(Path file) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size == 0) {
                return false;
            }
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(1);
            ch.read(b, size - 1);
            return b.get(0) != '\n';
        }
    }

    private void flushQuietly() {
        try {
            flush();
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "could not write translation cache " + file + "; retrying", e);
            synchronized (pending) {
                scheduleFlush(FLUSH_DELAY_MS * 15);
            }
        }
    }

    /**
     * Forgets every entry and empties the file. Blocking. Entries put afterwards are kept as
     * usual (a translation that was still running when the player cleared).
     *
     * @return how many entries there were
     */
    public int clear() throws IOException {
        int n;
        try (Lock ignored = lock()) {
            // the file first: when it cannot be emptied, memory and file stay as they were
            Files.write(file, new byte[0]);
            synchronized (pending) {
                n = map.size();
                map.clear();
                failed.clear();
                pending.clear();
            }
        }
        return n;
    }

    /** Rewrites the file with one line per key. Blocking. */
    public void compact() throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (Lock ignored = lock()) {
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                long now = Instant.now().getEpochSecond();
                for (Map.Entry<String, Entry> e : map.entrySet()) {
                    JsonObject o = new JsonObject();
                    o.addProperty("k", e.getKey());
                    o.addProperty("v", e.getValue().value());
                    o.addProperty("q", e.getValue().quality().code);
                    o.addProperty("t", now);
                    w.write(o.toString());
                    w.write('\n');
                }
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Holds the cross-process lock on the sibling {@code .lock} file. */
    private record Lock(ReentrantLock local, FileChannel channel, FileLock lock) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            try {
                lock.release();
            } finally {
                try {
                    channel.close();
                } finally {
                    local.unlock();
                }
            }
        }
    }

    /**
     * Locks this instance's file IO: first within the JVM (a file lock held twice by one JVM throws),
     * then across processes.
     */
    private Lock lock() throws IOException {
        ioLock.lock();
        FileChannel ch = null;
        try {
            ch = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            return new Lock(ioLock, ch, ch.lock());
        } catch (IOException | RuntimeException e) {
            if (ch != null) {
                ch.close();
            }
            ioLock.unlock();
            throw e;
        }
    }

    /** Flushes and stops the writer thread. */
    @Override
    public void close() {
        synchronized (pending) {
            if (closed) {
                return;
            }
            closed = true;
        }
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
            flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

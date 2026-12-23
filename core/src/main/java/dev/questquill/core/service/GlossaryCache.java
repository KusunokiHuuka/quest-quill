package dev.questquill.core.service;

import dev.questquill.core.glossary.GlossaryIndex;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The item/block/... name glossaries, one per {@link Spec}, built off the main thread the first time
 * a translation needs them and dropped when the game's resources change. Where the names come from
 * (the game's language files) is the port's {@link Source}.
 */
public final class GlossaryCache {
    private static final Logger LOG = Logger.getLogger(GlossaryCache.class.getName());

    /**
     * @param sourceLocale language of the quest text, e.g. {@code en_us}
     * @param nameLocale   language the names are given in, e.g. {@code ja_jp}; unused for identity
     * @param identity     names map to themselves (kept as the game shows them)
     * @param keepModNames mod display names are kept exactly as written
     */
    public record Spec(String sourceLocale, String nameLocale, boolean identity, boolean keepModNames) {
        public static Spec identity(String sourceLocale, boolean keepModNames) {
            return new Spec(sourceLocale, sourceLocale, true, keepModNames);
        }
    }

    /** Builds an index from the game's language files. */
    @FunctionalInterface
    public interface Source {
        /**
         * Called on the main thread: takes what it needs from the game (the resource manager) and
         * returns the work that builds the index, which runs on the io thread.
         */
        Supplier<GlossaryIndex> builder(Spec spec);
    }

    private final Source source;
    private final Executor executor;
    /** Enough for a guide with pages in two languages next to the quest book; the oldest goes. */
    private static final int KEPT = 4;

    /** The built indexes, oldest first; replaced as a whole, never changed. */
    private volatile Map<Spec, GlossaryIndex> built = Map.of();
    /** Builds going on. */
    private final Map<Spec, CompletableFuture<GlossaryIndex>> pending = new HashMap<>();
    private int epoch;

    public GlossaryCache(Source source, Executor executor) {
        this.source = source;
        this.executor = executor;
    }

    /** The index for {@code spec} if it is built, else an empty one. Never blocks. */
    public GlossaryIndex current(Spec spec) {
        GlossaryIndex index = built.get(spec);
        return index != null ? index : GlossaryIndex.empty();
    }

    /** True while an index is being built. */
    public synchronized boolean building() {
        return !pending.isEmpty();
    }

    /**
     * Completes when the index for {@code spec} is ready; at once if it is. A failed build
     * completes exceptionally and is tried again on the next call. Call on the main thread.
     */
    public synchronized CompletableFuture<GlossaryIndex> prepare(Spec spec) {
        GlossaryIndex ready = built.get(spec);
        if (ready != null) {
            return CompletableFuture.completedFuture(ready);
        }
        CompletableFuture<GlossaryIndex> running = pending.get(spec);
        if (running != null) {
            return running;
        }
        Supplier<GlossaryIndex> work = source.builder(spec);
        int myEpoch = epoch;
        CompletableFuture<GlossaryIndex> f = new CompletableFuture<>();
        pending.put(spec, f);
        CompletableFuture.supplyAsync(work, executor).whenComplete((index, err) -> {
            synchronized (this) {
                if (epoch == myEpoch) { // else invalidated meanwhile
                    pending.remove(spec);
                    if (index != null) {
                        keep(spec, index);
                    } else {
                        LOG.log(Level.WARNING, "Could not build the name glossary", err);
                    }
                }
            }
            // after it is kept: whoever waited finds it with current()
            if (err != null) {
                f.completeExceptionally(err);
            } else {
                f.complete(index);
            }
        });
        return f;
    }

    private void keep(Spec spec, GlossaryIndex index) {
        Map<Spec, GlossaryIndex> next = new LinkedHashMap<>(built);
        next.put(spec, index);
        while (next.size() > KEPT) {
            next.remove(next.keySet().iterator().next());
        }
        built = Collections.unmodifiableMap(next);
    }

    /** Resources changed: build again on next use. */
    public synchronized void invalidate() {
        epoch++;
        built = Map.of();
        pending.clear();
    }
}

package dev.questquill.core.service;

import dev.questquill.core.glossary.GlossaryIndex;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The item/block/... name glossary for one {@link Spec}, built off the main thread the first time
 * a translation needs it and dropped when the game's resources change. Where the names come from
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
    /** The built index with its spec, published together (one read gives a matching pair). */
    private record Built(Spec spec, GlossaryIndex index) {
    }

    private static final Built NONE = new Built(null, GlossaryIndex.empty());

    private volatile Built built = NONE;
    private Spec pendingSpec;
    private CompletableFuture<GlossaryIndex> pending;
    private int epoch;

    public GlossaryCache(Source source, Executor executor) {
        this.source = source;
        this.executor = executor;
    }

    /** The index for {@code spec} if it is built, else an empty one. Never blocks. */
    public GlossaryIndex current(Spec spec) {
        Built b = built;
        return spec.equals(b.spec()) ? b.index() : GlossaryIndex.empty();
    }

    /** True while an index is being built. */
    public synchronized boolean building() {
        return pending != null && !pending.isDone();
    }

    /**
     * Completes when the index for {@code spec} is ready; at once if it is. A failed build
     * completes exceptionally and is tried again on the next call. Call on the main thread.
     */
    public synchronized CompletableFuture<GlossaryIndex> prepare(Spec spec) {
        Built b = built;
        if (spec.equals(b.spec())) {
            return CompletableFuture.completedFuture(b.index());
        }
        if (pending != null && spec.equals(pendingSpec)) {
            return pending;
        }
        Supplier<GlossaryIndex> work = source.builder(spec);
        int myEpoch = epoch;
        CompletableFuture<GlossaryIndex> f = CompletableFuture.supplyAsync(work, executor);
        pendingSpec = spec;
        pending = f;
        f.whenComplete((index, err) -> {
            synchronized (this) {
                if (epoch != myEpoch || pending != f) {
                    return; // invalidated, or replaced by another spec
                }
                if (index != null) {
                    built = new Built(spec, index);
                } else {
                    LOG.log(Level.WARNING, "Could not build the name glossary", err);
                }
                pending = null;
                pendingSpec = null;
            }
        });
        return f;
    }

    /** Resources changed: build again on next use. */
    public synchronized void invalidate() {
        epoch++;
        built = NONE;
        pending = null;
        pendingSpec = null;
    }
}

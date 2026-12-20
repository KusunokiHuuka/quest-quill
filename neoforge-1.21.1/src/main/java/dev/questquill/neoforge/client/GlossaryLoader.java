package dev.questquill.neoforge.client;

import com.mojang.logging.LogUtils;
import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.prompt.LanguageCodes;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;
import org.slf4j.Logger;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * The item/block/... name glossary, built from the language files of every loaded mod and
 * resource pack (the same files the game reads), off the main thread, the first time a
 * translation needs it. Dropped on a resource reload (resource packs or the game language changed).
 */
public final class GlossaryLoader {
    private static final Logger LOG = LogUtils.getLogger();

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

    private final Executor executor;
    private volatile Spec builtSpec;
    private volatile GlossaryIndex built = GlossaryIndex.empty();
    private Spec pendingSpec;
    private CompletableFuture<GlossaryIndex> pending;
    private int epoch;

    public GlossaryLoader(Executor executor) {
        this.executor = executor;
    }

    /** The index for {@code spec} if it is built, else an empty one. Never blocks. */
    public GlossaryIndex current(Spec spec) {
        GlossaryIndex b = built;
        return spec.equals(builtSpec) ? b : GlossaryIndex.empty();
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
        if (spec.equals(builtSpec)) {
            return CompletableFuture.completedFuture(built);
        }
        if (pending != null && spec.equals(pendingSpec)) {
            return pending;
        }
        ResourceManager rm = Minecraft.getInstance().getResourceManager();
        int myEpoch = epoch;
        CompletableFuture<GlossaryIndex> f = CompletableFuture.supplyAsync(() -> build(rm, spec), executor);
        pendingSpec = spec;
        pending = f;
        f.whenComplete((index, err) -> {
            synchronized (this) {
                if (epoch != myEpoch || pending != f) {
                    return; // invalidated, or replaced by another spec
                }
                if (index != null) {
                    built = index;
                    builtSpec = spec;
                } else {
                    LOG.warn("Could not build the name glossary", err);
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
        builtSpec = null;
        built = GlossaryIndex.empty();
        pending = null;
        pendingSpec = null;
    }

    private static GlossaryIndex build(ResourceManager rm, Spec spec) {
        long t0 = System.nanoTime();
        Map<String, String> source = load(rm, spec.sourceLocale());
        GlossaryIndex index;
        if (spec.identity()) {
            index = GlossaryIndex.buildIdentity(source, GlossaryIndex::isNameKey);
        } else {
            index = GlossaryIndex.build(source, load(rm, spec.nameLocale()), GlossaryIndex::isNameKey,
                    LanguageCodes.fromMinecraft(spec.nameLocale()));
        }
        if (spec.keepModNames()) {
            // they have no official translation: kept as they are, unless translateModNames is on
            index = index.withKeptNames(ModList.get().getMods().stream().map(IModInfo::getDisplayName).toList());
        }
        LOG.info("Name glossary {}: {} terms from {} {} entries in {} ms", spec, index.size(), source.size(),
                spec.sourceLocale(), (System.nanoTime() - t0) / 1_000_000);
        return index;
    }

    /** One language from every namespace, later packs overriding earlier ones (as the game does). */
    static Map<String, String> load(ResourceManager rm, String locale) {
        Map<String, String> out = new HashMap<>();
        String path = "lang/" + locale + ".json";
        for (String ns : List.copyOf(rm.getNamespaces())) {
            ResourceLocation loc = ResourceLocation.tryBuild(ns, path);
            if (loc == null) {
                continue;
            }
            for (Resource r : rm.getResourceStack(loc)) {
                try (InputStream in = r.open()) {
                    Language.loadFromJson(in, out::put);
                } catch (Exception e) {
                    // a broken language file: the game logs and skips it too
                    LOG.debug("Skipping {} from {}: {}", loc, r.sourcePackId(), e.toString());
                }
            }
        }
        return out;
    }
}

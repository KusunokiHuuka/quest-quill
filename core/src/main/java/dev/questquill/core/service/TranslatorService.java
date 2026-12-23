package dev.questquill.core.service;

import dev.questquill.core.DataPaths;
import dev.questquill.core.LineTranslator;
import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.TranslatorSettings;
import dev.questquill.core.cache.TranslationCache;
import dev.questquill.core.engine.BackendException;
import dev.questquill.core.engine.LlamaServerBackend;
import dev.questquill.core.engine.OpenAiChatBackend;
import dev.questquill.core.engine.Problem;
import dev.questquill.core.engine.TranslationBackend;
import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.markup.TagSyntax;
import dev.questquill.core.prompt.Languages;
import dev.questquill.core.runtime.Artifact;
import dev.questquill.core.runtime.Consent;
import dev.questquill.core.runtime.Downloader;
import dev.questquill.core.runtime.LlamaServerProcess;
import dev.questquill.core.runtime.ManagedServerBackend;
import dev.questquill.core.runtime.ModelCatalog;
import dev.questquill.core.runtime.Platform;
import dev.questquill.core.runtime.RuntimeCatalog;
import dev.questquill.core.runtime.RuntimeInstaller;
import dev.questquill.core.runtime.ServerRegistry;
import dev.questquill.core.schedule.TranslationScheduler;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Owns the translation cache, the name glossary, the overrides, the backend and the
 * {@link QuestTextTranslator}. Shared by every port: the game side gives it its settings
 * ({@link ServiceSettings}) and the names from its language files ({@link GlossaryCache.Source}).
 *
 * <p>Nothing is loaded until it is needed: the cache file is read off-thread on first use, the
 * glossary is built off-thread before the first translation, and the backend is only contacted
 * when a translation is requested.
 */
public final class TranslatorService {
    private static final Logger LOG = Logger.getLogger(TranslatorService.class.getName());
    /** Glossary terms per line; Phase 0 saw at most a handful in real quest text. */
    private static final int GLOSSARY_LIMIT = 16;

    private final Path home;
    private final Path cacheFile;
    private final Path serverLog;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "questquill-io");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    /** Old servers' stops handed to {@link #io} and not run yet: {@link #close} runs what is left. */
    private final Set<Runnable> pendingStops = ConcurrentHashMap.newKeySet();
    private final Executor stopper = task -> {
        pendingStops.add(task);
        try {
            io.execute(() -> {
                if (pendingStops.remove(task)) {
                    task.run();
                }
            });
        } catch (RejectedExecutionException e) {
            pendingStops.remove(task);
            throw e;
        }
    };

    private final GlossaryCache glossaries;
    private final ServiceSettings config;
    private final Overrides overrides;
    private CompletableFuture<TranslationCache> loading;
    private volatile TranslationCache cache;
    private volatile Built built;

    /** One backend + scheduler, and the translator for one set of {@link TranslatorSettings}. */
    private record Built(String backendKey, TranslationScheduler scheduler, TranslationBackend backend,
                         TranslatorSettings settings, List<String> otherModels, GlossaryCache.Spec glossary,
                         QuestTextTranslator quests) {
    }

    /**
     * @param home      the mod's folder in the game instance (cache, runtime, models)
     * @param serverLog llama-server output
     * @param overrides the player's own translations
     * @param config    the port's settings
     * @param names     the port's name glossary source
     */
    public TranslatorService(Path home, Path serverLog, Path overrides, ServiceSettings config,
                             GlossaryCache.Source names) {
        this.home = home;
        this.cacheFile = DataPaths.cacheFile(home);
        this.serverLog = serverLog;
        this.overrides = new Overrides(overrides);
        this.config = config;
        this.glossaries = new GlossaryCache(names, io);
    }

    public static TranslatorService createDefault(Path gameDir, ServiceSettings config, GlossaryCache.Source names) {
        TranslatorService service = new TranslatorService(DataPaths.home(gameDir),
                gameDir.resolve("logs").resolve("questquill-llama-server.log"),
                gameDir.resolve("config").resolve("questquill").resolve("overrides"), config, names);
        if (!DataPaths.overridden()) {
            // before anything else on the io thread: the cache loads after it, and the engine is
            // only installed once the cache is loaded, so nothing is downloaded that could be moved
            service.io.execute(() -> DataPaths.oldSharedFolders().forEach(old -> DataPaths.retireOldShared(old, service.home)));
        }
        return service;
    }

    public Overrides overrides() {
        return overrides;
    }

    /** The mod's folder in the game instance (cache, runtime, models). */
    public Path home() {
        return home;
    }

    /** The mod-run server of the current config, if the translator was built in MANAGED mode. */
    @Nullable
    public ManagedServerBackend managed() {
        Built b = built;
        return b != null && b.backend instanceof ManagedServerBackend m ? m : null;
    }

    /**
     * Starts loading the cache (once). The future completes on the io thread. After a failure
     * (a file locked for a moment) the next call tries again.
     */
    public synchronized CompletableFuture<TranslationCache> load() {
        if (loading == null) {
            CompletableFuture<TranslationCache> f = CompletableFuture.supplyAsync(() -> {
                long t0 = System.nanoTime();
                try {
                    TranslationCache c = TranslationCache.open(cacheFile);
                    LOG.info("Translation cache: " + c.size() + " entries from " + cacheFile + " in "
                            + (System.nanoTime() - t0) / 1_000_000 + " ms");
                    cache = c;
                    return c;
                } catch (IOException e) {
                    throw new UncheckedIOException("cannot open translation cache " + cacheFile, e);
                }
            }, io);
            loading = f;
            f.whenComplete((c, err) -> {
                if (err != null) {
                    synchronized (this) {
                        if (loading == f) {
                            loading = null;
                        }
                    }
                }
            });
            return f;
        }
        return loading;
    }

    public boolean isLoaded() {
        return cache != null;
    }

    /**
     * Deletes every saved translation of this instance (the settings screen's button). Loads the
     * cache first if needed, so the count is right. Completes on the io thread with that count.
     */
    public CompletableFuture<Integer> clearCache() {
        return load().thenApplyAsync(c -> {
            try {
                int n = c.clear();
                LOG.info("Translation cache cleared: " + n + " entries");
                return n;
            } catch (IOException e) {
                throw new UncheckedIOException("cannot clear translation cache " + cacheFile, e);
            }
        }, io);
    }

    /**
     * The translator for the current config and the given languages, or null while the cache is
     * not loaded. Cheap when nothing changed.
     */
    @Nullable
    public QuestTextTranslator translator(Langs langs) {
        TranslationCache c = cache;
        if (c == null) {
            return null;
        }
        ServiceSettings.Engine engine = config.engine();
        boolean keepNames = config.keepItemNames(langs);
        boolean modNames = config.translateModNames();
        TranslatorSettings settings = new TranslatorSettings(cacheModel(engine), langs.sourceLang(),
                langs.targetLang(), config.form(), TagSyntax.ANGLE, GLOSSARY_LIMIT, keepNames, modNames);
        GlossaryCache.Spec spec = glossarySpec(langs, keepNames, modNames);
        String backendKey = backendKey(engine, langs.targetLang());
        List<String> others = otherModels(engine);
        Built b = built;
        if (b != null && b.settings.equals(settings) && b.otherModels.equals(others) && b.glossary.equals(spec)
                && b.backendKey.equals(backendKey)) {
            return b.quests;
        }
        synchronized (this) {
            b = built;
            if (b != null && b.settings.equals(settings) && b.otherModels.equals(others) && b.glossary.equals(spec)
                    && b.backendKey.equals(backendKey)) {
                return b.quests;
            }
            TranslationScheduler scheduler;
            TranslationBackend backend;
            if (b != null && b.backendKey.equals(backendKey)) {
                scheduler = b.scheduler;
                backend = b.backend;
            } else {
                if (b != null) {
                    retire(b);
                }
                scheduler = new TranslationScheduler(engine.maxConcurrent());
                backend = createBackend(engine, langs.targetLang());
            }
            LineTranslator lines = new LineTranslator(backend, scheduler, c, () -> glossaries.current(spec), settings, others);
            Built nb = new Built(backendKey, scheduler, backend, settings, others, spec, new QuestTextTranslator(lines));
            built = nb;
            return nb.quests;
        }
    }

    /**
     * The settings changed: stops the engine if they no longer use it, also in the middle of its
     * download, instead of when the next text is looked up. What was downloaded stays, so
     * changing back goes on from there.
     *
     * @param enabled the mod still translates at all
     */
    public synchronized void releaseUnused(boolean enabled) {
        Built b = built;
        if (b != null && !(enabled && b.backendKey.equals(backendKey(config.engine(), b.settings.targetLang())))) {
            built = null;
            retire(b);
        }
    }

    private void retire(Built b) {
        b.scheduler.close();
        // stopping a server waits for the process: never on the render thread. The managed one
        // marks itself as stopping right away, so the new server waits
        TranslationBackend old = b.backend;
        if (old instanceof ManagedServerBackend managed) {
            managed.closeAsync(stopper);
        } else {
            io.execute(() -> closeBackend(old));
        }
    }

    /**
     * Builds the name glossary for these languages if needed. Translations should wait for it:
     * the glossary is not part of the cache key, so a line translated without it stays that way.
     */
    public CompletableFuture<GlossaryIndex> prepareGlossary(Langs langs) {
        return glossaries.prepare(glossarySpec(langs, config.keepItemNames(langs), config.translateModNames()));
    }

    public boolean glossaryBuilding() {
        return glossaries.building();
    }

    /** Resource packs or the game language changed: names may have changed. */
    public void onResourcesReloaded() {
        glossaries.invalidate();
    }

    private static GlossaryCache.Spec glossarySpec(Langs langs, boolean keepNames, boolean translateModNames) {
        boolean keepModNames = !translateModNames;
        return keepNames ? GlossaryCache.Spec.identity(langs.sourceLocale(), keepModNames)
                : new GlossaryCache.Spec(langs.sourceLocale(), langs.targetLocale(), false, keepModNames);
    }

    /**
     * The model part of the cache key: the managed size, or for an own server the model asked for
     * (llama-server's own API names none). An own server's translations never pass for the
     * managed model's, and the other way round.
     */
    static String cacheModel(ServiceSettings.Engine e) {
        if (e.managed()) {
            return ModelCatalog.modelId(e.model());
        }
        String m = e.api() == ServiceSettings.Api.OPENAI ? e.serverModel().strip() : "";
        return m.isEmpty() ? "external" : "external:" + m;
    }

    /**
     * The other models whose saved translations are shown while the chosen one has none: the managed
     * sizes, the largest first, then an own server's.
     */
    static List<String> otherModels(ServiceSettings.Engine e) {
        List<String> out = new ArrayList<>();
        for (String size : ModelCatalog.SIZES) {
            out.add(0, ModelCatalog.modelId(size));
        }
        out.add("external");
        if (!e.serverModel().isBlank()) {
            out.add("external:" + e.serverModel().strip());
        }
        out.remove(cacheModel(e));
        return List.copyOf(out);
    }

    /** Changes when the backend has to be recreated (for the managed server: restarted). */
    static String backendKey(ServiceSettings.Engine e, String targetLang) {
        if (e.managed()) {
            return "managed|" + e.model() + "|" + e.accelerator() + "|" + e.gpuLayers() + "|" + e.idleMinutes() + "|"
                    + e.maxConcurrent() + "|" + Languages.contextPerSlot(targetLang);
        }
        return e.api() + "|" + e.serverUrl().strip() + "|" + e.serverModel().strip() + "|" + e.maxConcurrent();
    }

    private TranslationBackend createBackend(ServiceSettings.Engine e, String targetLang) {
        return e.managed() ? createManaged(e, targetLang) : createExternal(e);
    }

    private ManagedServerBackend createManaged(ServiceSettings.Engine e, String targetLang) {
        Platform platform = Platform.current();
        Artifact model = ModelCatalog.find(e.model()).orElseThrow();
        RuntimeCatalog.RuntimeSpec runtime = RuntimeCatalog.find(platform, e.accelerator()).orElse(null);
        int parallel = e.maxConcurrent();
        ManagedServerBackend.Config config = new ManagedServerBackend.Config(runtime, model,
                // per slot: the largest prompt in a whole modpack plus a long line's output in this language
                new LlamaServerProcess.Options(Languages.contextPerSlot(targetLang) * parallel, parallel,
                        e.gpuLayers(), true),
                Duration.ofMinutes(e.idleMinutes()), Duration.ofMinutes(3));
        RuntimeInstaller installer = new RuntimeInstaller(home, platform,
                new Downloader(Downloader.defaultClient(), Duration.ofSeconds(60)));
        return new ManagedServerBackend(config, installer, new ServerRegistry(home),
                serverLog, () -> Consent.isGiven(home), platform.toString());
    }

    private static TranslationBackend createExternal(ServiceSettings.Engine e) {
        String url = e.serverUrl().strip();
        URI uri;
        try {
            uri = URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                throw new IllegalArgumentException("not an http URL");
            }
        } catch (IllegalArgumentException ex) {
            return new BrokenBackend(url);
        }
        return switch (e.api()) {
            case LLAMA_SERVER -> new LlamaServerBackend(uri, LlamaServerBackend.defaultClient());
            case OPENAI -> new OpenAiChatBackend(uri, e.serverModel().strip(), OpenAiChatBackend.defaultClient());
        };
    }

    /** Cancels queued (not yet sent) requests of one group, e.g. a quest. */
    public void cancel(Object group) {
        Built b = built;
        if (b != null) {
            b.scheduler.cancelGroup(group);
        }
    }

    /** Stops the server and flushes the cache. Called when the game shuts down. */
    public synchronized void close() {
        Built b = built;
        built = null;
        if (b != null) {
            b.scheduler.close();
            closeBackend(b.backend);
        }
        TranslationCache c = cache;
        if (c != null) {
            try {
                c.close();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Could not flush the translation cache", e);
            }
        }
        io.shutdownNow();
        // a server whose stop was still queued would be left running
        for (Runnable stop : List.copyOf(pendingStops)) {
            if (pendingStops.remove(stop)) {
                stop.run();
            }
        }
    }

    private static void closeBackend(TranslationBackend backend) {
        if (backend instanceof AutoCloseable c) {
            try {
                c.close();
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Could not stop the translation backend", e);
            }
        }
    }

    /** Fails every request with a configuration error, so the overlay can show it. */
    private record BrokenBackend(String url) implements TranslationBackend {
        @Override
        public CompletableFuture<String> complete(String prompt, dev.questquill.core.engine.GenerationOptions options) {
            return CompletableFuture.failedFuture(new BackendException(Problem.BAD_URL,
                    "serverUrl is not a valid URL: " + url, null, url));
        }

        @Override
        public String name() {
            return "invalid";
        }
    }
}

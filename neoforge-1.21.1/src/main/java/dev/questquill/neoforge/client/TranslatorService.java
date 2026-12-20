package dev.questquill.neoforge.client;

import com.mojang.logging.LogUtils;
import dev.questquill.core.LineTranslator;
import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.DataPaths;
import dev.questquill.core.TranslatorSettings;
import dev.questquill.core.cache.TranslationCache;
import dev.questquill.core.engine.LlamaServerBackend;
import dev.questquill.core.engine.OpenAiChatBackend;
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
import dev.questquill.neoforge.TranslateConfig;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns the translation cache, the name glossary, the overrides, the backend and the
 * {@link QuestTextTranslator}.
 *
 * <p>Nothing is loaded until it is needed: the cache file is read off-thread on first use, the
 * glossary is built off-thread before the first translation, and the backend is only contacted
 * when a translation is requested.
 */
public final class TranslatorService {
    private static final Logger LOG = LogUtils.getLogger();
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

    private final GlossaryLoader glossaries = new GlossaryLoader(io);
    private final Overrides overrides;
    private CompletableFuture<TranslationCache> loading;
    private volatile TranslationCache cache;
    private volatile Built built;

    /** One backend + scheduler, and the translator for one set of {@link TranslatorSettings}. */
    private record Built(String backendKey, TranslationScheduler scheduler, TranslationBackend backend,
                         TranslatorSettings settings, GlossaryLoader.Spec glossary, QuestTextTranslator quests) {
    }

    /**
     * @param home      the mod's folder in the game instance (cache, runtime, models)
     * @param serverLog llama-server output
     * @param overrides the player's own translations
     */
    public TranslatorService(Path home, Path serverLog, Path overrides) {
        this.home = home;
        this.cacheFile = DataPaths.cacheFile(home);
        this.serverLog = serverLog;
        this.overrides = new Overrides(overrides);
    }

    public static TranslatorService createDefault(Path gameDir) {
        TranslatorService service = new TranslatorService(DataPaths.home(gameDir),
                gameDir.resolve("logs").resolve("questquill-llama-server.log"),
                gameDir.resolve("config").resolve("questquill").resolve("overrides"));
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

    /** Starts loading the cache (once). The future completes on the io thread. */
    public synchronized CompletableFuture<TranslationCache> load() {
        if (loading == null) {
            loading = CompletableFuture.supplyAsync(() -> {
                long t0 = System.nanoTime();
                try {
                    TranslationCache c = TranslationCache.open(cacheFile);
                    LOG.info("Translation cache: {} entries from {} in {} ms", c.size(), cacheFile,
                            (System.nanoTime() - t0) / 1_000_000);
                    cache = c;
                    return c;
                } catch (IOException e) {
                    throw new UncheckedIOException("cannot open translation cache " + cacheFile, e);
                }
            }, io);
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
                LOG.info("Translation cache cleared: {} entries", n);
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
        boolean keepNames = keepNames(langs);
        TranslatorSettings settings = new TranslatorSettings(TranslateConfig.modelId(), langs.sourceLang(), langs.targetLang(),
                TranslateConfig.FORM.get().name().toLowerCase(Locale.ROOT), TagSyntax.ANGLE, GLOSSARY_LIMIT, keepNames,
                TranslateConfig.TRANSLATE_MOD_NAMES.get());
        GlossaryLoader.Spec spec = glossarySpec(langs, keepNames);
        String backendKey = backendKey(langs.targetLang());
        Built b = built;
        if (b != null && b.settings.equals(settings) && b.glossary.equals(spec) && b.backendKey.equals(backendKey)) {
            return b.quests;
        }
        synchronized (this) {
            b = built;
            if (b != null && b.settings.equals(settings) && b.glossary.equals(spec) && b.backendKey.equals(backendKey)) {
                return b.quests;
            }
            TranslationScheduler scheduler;
            TranslationBackend backend;
            if (b != null && b.backendKey.equals(backendKey)) {
                scheduler = b.scheduler;
                backend = b.backend;
            } else {
                if (b != null) {
                    b.scheduler.close();
                    // stopping a server waits for the process: never on the render thread
                    TranslationBackend old = b.backend;
                    io.execute(() -> closeBackend(old));
                }
                scheduler = new TranslationScheduler(TranslateConfig.MAX_CONCURRENT.get());
                backend = createBackend(langs.targetLang());
            }
            LineTranslator lines = new LineTranslator(backend, scheduler, c, () -> glossaries.current(spec), settings);
            Built nb = new Built(backendKey, scheduler, backend, settings, spec, new QuestTextTranslator(lines));
            built = nb;
            return nb.quests;
        }
    }

    /**
     * Builds the name glossary for these languages if needed. Translations should wait for it:
     * the glossary is not part of the cache key, so a line translated without it stays that way.
     */
    public CompletableFuture<GlossaryIndex> prepareGlossary(Langs langs) {
        return glossaries.prepare(glossarySpec(langs, keepNames(langs)));
    }

    public boolean glossaryBuilding() {
        return glossaries.building();
    }

    /** Resource packs or the game language changed: names may have changed. */
    public void onResourcesReloaded() {
        glossaries.invalidate();
    }

    /** Item names stay as written in the quest text ({@code translateItemNames} OFF, or AUTO resolving to OFF). */
    static boolean keepNames(Langs langs) {
        return switch (TranslateConfig.TRANSLATE_ITEM_NAMES.get()) {
            case ON -> false;
            case OFF -> true;
            // the game shows the source language's names (JEI, tooltips): keep the quest's names to match
            case AUTO -> langs.sourceLocale().equalsIgnoreCase(
                    net.minecraft.client.Minecraft.getInstance().getLanguageManager().getSelected());
        };
    }

    private static GlossaryLoader.Spec glossarySpec(Langs langs, boolean keepNames) {
        boolean keepModNames = !TranslateConfig.TRANSLATE_MOD_NAMES.get();
        return keepNames ? GlossaryLoader.Spec.identity(langs.sourceLocale(), keepModNames)
                : new GlossaryLoader.Spec(langs.sourceLocale(), langs.targetLocale(), false, keepModNames);
    }

    /** Changes when the backend has to be recreated (for the managed server: restarted). */
    private static String backendKey(String targetLang) {
        if (TranslateConfig.MODE.get() == TranslateConfig.Mode.MANAGED) {
            return "managed|" + TranslateConfig.MODEL.get() + "|" + TranslateConfig.ACCELERATOR.get() + "|"
                    + TranslateConfig.GPU_LAYERS.get() + "|" + TranslateConfig.IDLE_MINUTES.get() + "|"
                    + TranslateConfig.MAX_CONCURRENT.get() + "|" + Languages.contextPerSlot(targetLang);
        }
        return TranslateConfig.SERVER_API.get() + "|" + TranslateConfig.SERVER_URL.get().strip() + "|"
                + TranslateConfig.SERVER_MODEL.get().strip() + "|" + TranslateConfig.MAX_CONCURRENT.get();
    }

    private TranslationBackend createBackend(String targetLang) {
        if (TranslateConfig.MODE.get() == TranslateConfig.Mode.MANAGED) {
            return createManaged(targetLang);
        }
        return createExternal();
    }

    private ManagedServerBackend createManaged(String targetLang) {
        Platform platform = Platform.current();
        String size = TranslateConfig.MODEL.get();
        Artifact model = ModelCatalog.find(size).orElseThrow();
        RuntimeCatalog.RuntimeSpec runtime = RuntimeCatalog.find(platform, TranslateConfig.ACCELERATOR.get()).orElse(null);
        int parallel = TranslateConfig.MAX_CONCURRENT.get();
        ManagedServerBackend.Config config = new ManagedServerBackend.Config(runtime, model,
                // per slot: the largest prompt in a whole modpack plus a long line's output in this language
                new LlamaServerProcess.Options(Languages.contextPerSlot(targetLang) * parallel, parallel,
                        TranslateConfig.GPU_LAYERS.get(), true),
                Duration.ofMinutes(TranslateConfig.IDLE_MINUTES.get()), Duration.ofMinutes(3));
        RuntimeInstaller installer = new RuntimeInstaller(home, platform,
                new Downloader(Downloader.defaultClient(), Duration.ofSeconds(60)));
        return new ManagedServerBackend(config, installer, new ServerRegistry(home),
                serverLog, () -> Consent.isGiven(home), platform.toString());
    }

    private static TranslationBackend createExternal() {
        String url = TranslateConfig.SERVER_URL.get().strip();
        URI uri;
        try {
            uri = URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                throw new IllegalArgumentException("not an http URL");
            }
        } catch (IllegalArgumentException e) {
            return new BrokenBackend("serverUrl is not a valid URL: " + url);
        }
        return switch (TranslateConfig.SERVER_API.get()) {
            case LLAMA_SERVER -> new LlamaServerBackend(uri, LlamaServerBackend.defaultClient());
            case OPENAI -> new OpenAiChatBackend(uri, TranslateConfig.SERVER_MODEL.get().strip(),
                    OpenAiChatBackend.defaultClient());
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
                LOG.warn("Could not flush the translation cache", e);
            }
        }
        io.shutdownNow();
    }

    private static void closeBackend(TranslationBackend backend) {
        if (backend instanceof AutoCloseable c) {
            try {
                c.close();
            } catch (Exception e) {
                LOG.warn("Could not stop the translation backend", e);
            }
        }
    }

    /** Fails every request with a configuration error, so the overlay can show it. */
    private record BrokenBackend(String message) implements TranslationBackend {
        @Override
        public CompletableFuture<String> complete(String prompt, dev.questquill.core.engine.GenerationOptions options) {
            return CompletableFuture.failedFuture(new dev.questquill.core.engine.BackendException(message));
        }

        @Override
        public String name() {
            return "invalid";
        }
    }
}

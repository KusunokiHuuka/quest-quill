package dev.ftbqtranslate.neoforge.client;

import com.mojang.logging.LogUtils;
import dev.ftbqtranslate.core.LineTranslator;
import dev.ftbqtranslate.core.QuestTextTranslator;
import dev.ftbqtranslate.core.SharedPaths;
import dev.ftbqtranslate.core.TranslatorSettings;
import dev.ftbqtranslate.core.cache.TranslationCache;
import dev.ftbqtranslate.core.engine.LlamaServerBackend;
import dev.ftbqtranslate.core.engine.OpenAiChatBackend;
import dev.ftbqtranslate.core.engine.TranslationBackend;
import dev.ftbqtranslate.core.glossary.GlossaryIndex;
import dev.ftbqtranslate.core.markup.TagSyntax;
import dev.ftbqtranslate.core.prompt.LanguageCodes;
import dev.ftbqtranslate.core.prompt.Languages;
import dev.ftbqtranslate.core.runtime.Artifact;
import dev.ftbqtranslate.core.runtime.Consent;
import dev.ftbqtranslate.core.runtime.Downloader;
import dev.ftbqtranslate.core.runtime.LlamaServerProcess;
import dev.ftbqtranslate.core.runtime.ManagedServerBackend;
import dev.ftbqtranslate.core.runtime.ModelCatalog;
import dev.ftbqtranslate.core.runtime.Platform;
import dev.ftbqtranslate.core.runtime.RuntimeCatalog;
import dev.ftbqtranslate.core.runtime.RuntimeInstaller;
import dev.ftbqtranslate.core.runtime.ServerRegistry;
import dev.ftbqtranslate.core.schedule.TranslationScheduler;
import dev.ftbqtranslate.neoforge.TranslateConfig;
import net.minecraft.client.Minecraft;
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
        Thread t = new Thread(r, "ftbqtranslate-io");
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
     * @param home      shared folder (cache, runtime, models)
     * @param serverLog llama-server output; per game instance, since several may run a server
     * @param overrides the player's own translations (per game instance)
     */
    public TranslatorService(Path home, Path serverLog, Path overrides) {
        this.home = home;
        this.cacheFile = SharedPaths.cacheFile(home);
        this.serverLog = serverLog;
        this.overrides = new Overrides(overrides);
    }

    public static TranslatorService createDefault(Path gameDir) {
        return new TranslatorService(SharedPaths.home(), gameDir.resolve("logs").resolve("ftbqtranslate-llama-server.log"),
                gameDir.resolve("config").resolve("ftbqtranslate").resolve("overrides"));
    }

    public Overrides overrides() {
        return overrides;
    }

    /** The shared folder (cache, runtime, models). */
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
     * The translator for the current config and the given languages, or null while the cache is
     * not loaded. Cheap when nothing changed.
     */
    @Nullable
    public QuestTextTranslator translator(QuestTextHook.Langs langs) {
        TranslationCache c = cache;
        if (c == null) {
            return null;
        }
        boolean keepNames = keepNames(langs);
        TranslatorSettings settings = new TranslatorSettings(TranslateConfig.modelId(), langs.sourceLang(), langs.targetLang(),
                TranslateConfig.FORM.get().name().toLowerCase(Locale.ROOT), TagSyntax.ANGLE, GLOSSARY_LIMIT, keepNames);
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
    public CompletableFuture<GlossaryIndex> prepareGlossary(QuestTextHook.Langs langs) {
        return glossaries.prepare(glossarySpec(langs, keepNames(langs)));
    }

    public boolean glossaryBuilding() {
        return glossaries.building();
    }

    /** Resource packs or the game language changed: names may have changed. */
    public void onResourcesReloaded() {
        glossaries.invalidate();
    }

    /**
     * {@code itemNames = GAME} with the game in the quest's own language (English, usually) and a
     * different target: names stay as the game shows them.
     */
    static boolean keepNames(QuestTextHook.Langs langs) {
        return TranslateConfig.ITEM_NAMES.get() == TranslateConfig.ItemNames.GAME
                && LanguageCodes.fromMinecraft(Minecraft.getInstance().options.languageCode).equals(langs.sourceLang());
    }

    private static GlossaryLoader.Spec glossarySpec(QuestTextHook.Langs langs, boolean keepNames) {
        return keepNames ? GlossaryLoader.Spec.identity(langs.sourceLocale())
                : new GlossaryLoader.Spec(langs.sourceLocale(), langs.targetLocale(), false);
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
        public CompletableFuture<String> complete(String prompt, dev.ftbqtranslate.core.engine.GenerationOptions options) {
            return CompletableFuture.failedFuture(new dev.ftbqtranslate.core.engine.BackendException(message));
        }

        @Override
        public String name() {
            return "invalid";
        }
    }
}

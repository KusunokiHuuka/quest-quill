package dev.questquill.core.runtime;

import dev.questquill.core.schedule.TranslationScheduler;
import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.cache.TranslationCache;
import dev.questquill.core.TranslatorSettings;
import dev.questquill.core.LineTranslator;
import dev.questquill.core.engine.GenerationOptions;
import dev.questquill.core.prompt.PfmlPrompt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Against a real llama-server. Runs only with {@code -Pftbq.home=<shared folder>} holding an
 * installed runtime and the 2B model (e.g. after one in-game run), and never downloads.
 */
@EnabledIfSystemProperty(named = "ftbq.home", matches = ".+")
class ManagedServerIT {
    // Windows releases the server's log handle a moment after the process ends: clean up ourselves
    @TempDir(cleanup = CleanupMode.NEVER)
    Path tmp;

    @AfterEach
    void cleanUp() throws InterruptedException {
        for (int i = 0; i < 20; i++) {
            try {
                RuntimeInstaller.deleteTree(tmp);
                return;
            } catch (java.io.IOException e) {
                Thread.sleep(250);
            }
        }
    }

    private static final Path HOME = Path.of(System.getProperty("ftbq.home", "."));

    private ManagedServerBackend backend(Duration idle, ServerRegistry registry) {
        Platform platform = Platform.current();
        RuntimeCatalog.RuntimeSpec rt = RuntimeCatalog.find(platform, Accelerator.AUTO).orElseThrow();
        Artifact model = ModelCatalog.find("2b").orElseThrow();
        RuntimeInstaller installer = new RuntimeInstaller(HOME, platform,
                new Downloader(Downloader.defaultClient(), Duration.ofSeconds(30)));
        assertEquals(0, installer.bytesToDownload(rt, model), "runtime and model must be installed in " + HOME);
        return new ManagedServerBackend(new ManagedServerBackend.Config(rt, model,
                new LlamaServerProcess.Options(2048, 2, 99, true), idle, Duration.ofMinutes(2)),
                installer, registry, tmp.resolve("server.log"), () -> false, platform.toString());
    }

    private static String translate(ManagedServerBackend b, String text) throws Exception {
        String prompt = PfmlPrompt.build(text, "en", "ja", "polite", null, List.of());
        return b.complete(prompt, new GenerationOptions(64, 0)).get(3, TimeUnit.MINUTES);
    }

    @Test
    void startsTranslatesStopsWhenIdleAndRestarts() throws Exception {
        ServerRegistry registry = new ServerRegistry(tmp.resolve("servers"), ProcessHandle.current().pid());
        try (ManagedServerBackend b = backend(Duration.ofSeconds(4), registry)) {
            assertEquals(ManagedServerBackend.Phase.STOPPED, b.status().phase());
            String out = translate(b, "Craft a furnace.");
            assertFalse(out.isBlank());
            assertEquals(ManagedServerBackend.Phase.READY, b.status().phase());
            assertEquals(1, countPidFiles());

            waitFor(() -> b.status().phase() == ManagedServerBackend.Phase.STOPPED, 30);
            assertEquals(0, countPidFiles(), "idle stop unregisters the server");

            assertFalse(translate(b, "Mine some iron ore.").isBlank(), "starts again on demand");
            assertEquals(ManagedServerBackend.Phase.READY, b.status().phase());
        }
        assertEquals(0, countPidFiles(), "close stops the server");
    }

    @Test
    void serverLeftByACrashedGameIsStopped() throws Exception {
        Path servers = tmp.resolve("servers");
        // a "game" that has crashed: its pid file stays, its server keeps running
        ServerRegistry crashed = new ServerRegistry(servers, 999_999_999L);
        RuntimeCatalog.RuntimeSpec rt = RuntimeCatalog.find(Platform.current(), Accelerator.AUTO).orElseThrow();
        Path exe = new RuntimeInstaller(HOME, Platform.current(), null).installedServer(rt).orElseThrow();
        Path model = HOME.resolve("models").resolve(ModelCatalog.find("0.8b").filter(a -> Files.exists(HOME.resolve("models").resolve(a.fileName())))
                .orElse(ModelCatalog.find("2b").orElseThrow()).fileName());
        LlamaServerProcess orphan = LlamaServerProcess.start(exe, model, new LlamaServerProcess.Options(512, 1, 0, true),
                tmp.resolve("orphan.log"), Duration.ofMinutes(2), () -> false);
        crashed.register(orphan.pid());

        int stopped = new ServerRegistry(servers, ProcessHandle.current().pid()).cleanupStale();
        assertEquals(1, stopped);
        waitFor(() -> !orphan.isAlive(), 10);
        assertEquals(0, countPidFiles());
        orphan.close();
    }

    private long countPidFiles() throws Exception {
        Path dir = tmp.resolve("servers");
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (var s = Files.list(dir)) {
            return s.count();
        }
    }


    private static void waitFor(java.util.function.BooleanSupplier cond, int seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within " + seconds + " s");
            }
            Thread.sleep(200);
        }
    }

    @Test
    void lineBreaksSurviveTheRealModel() throws Exception {
        ServerRegistry registry = new ServerRegistry(tmp.resolve("servers"), ProcessHandle.current().pid());
        try (ManagedServerBackend b = backend(Duration.ofMinutes(1), registry);
             TranslationScheduler scheduler = new TranslationScheduler(2);
             TranslationCache cache = TranslationCache.open(tmp.resolve("cache.jsonl"))) {
            LineTranslator t = new LineTranslator(b, scheduler, cache, GlossaryIndex::empty,
                    TranslatorSettings.defaults(ModelCatalog.modelId("2b")));
            for (String line : List.of(
                    "Welcome to the pack!\n\nStart by punching a tree to get some wood.",
                    "Build a &aBlast Furnace&r first.\nIt smelts ores twice as fast.\nYou will need it for steel.",
                    "[\"The reactor needs cooling.\\n\\nPlace water around it, or it will explode.\"]")) {
                LineTranslator.Result r = t.translate(line, null, TranslationScheduler.Priority.INTERACTIVE, null, false)
                        .get(3, TimeUnit.MINUTES);
                System.out.println(r);
                assertEquals(LineTranslator.Outcome.TRANSLATED, r.outcome(), r.text());
                assertEquals(breaks(line), breaks(r.text()), r.text());
            }
        }
    }

    private static int breaks(String s) {
        return s.replace("\\n", "\n").split("\n", -1).length;
    }
}

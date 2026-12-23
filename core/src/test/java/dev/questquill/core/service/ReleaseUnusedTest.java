package dev.questquill.core.service;

import dev.questquill.core.QuestTextTranslator;
import dev.questquill.core.engine.GenerationOptions;
import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.runtime.Accelerator;
import dev.questquill.core.runtime.ManagedServerBackend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A changed setting stops an engine nobody uses any more at once, so its download does not go on
 * unseen. Without the player's consent nothing is downloaded or started here.
 */
class ReleaseUnusedTest {
    private static final Langs JA = new Langs("en_us", "ja_jp", "en", "ja");

    @TempDir
    Path dir;
    private final Settings settings = new Settings();
    private TranslatorService service;

    private static final class Settings implements ServiceSettings {
        boolean managed = true;
        String model = "2b";
        String form = "polite";

        @Override
        public Engine engine() {
            return new Engine(managed, model, Accelerator.CPU, 0, 5, 2, Api.LLAMA_SERVER, "http://127.0.0.1:9", "");
        }

        @Override
        public String form() {
            return form;
        }

        @Override
        public boolean keepItemNames(Langs langs) {
            return false;
        }

        @Override
        public boolean translateModNames() {
            return false;
        }
    }

    @BeforeEach
    void open() {
        service = new TranslatorService(dir.resolve("home"), dir.resolve("server.log"), dir.resolve("overrides"),
                settings, spec -> GlossaryIndex::empty);
        service.load().join();
    }

    @AfterEach
    void close() {
        service.close();
    }

    private ManagedServerBackend engine() {
        assertNotNull(service.translator(JA));
        ManagedServerBackend m = service.managed();
        assertNotNull(m);
        assertFalse(isClosed(m));
        return m;
    }

    private static boolean isClosed(ManagedServerBackend m) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> m.complete("x", new GenerationOptions(1, 0)).get());
        return e.getCause().getMessage().contains("shut down");
    }

    @Test
    void anotherModelStopsTheOldEngine() {
        ManagedServerBackend old = engine();
        settings.model = "0.8b";
        service.releaseUnused(true);
        assertTrue(isClosed(old));
        assertNull(service.managed());
        assertNotSame(old, engine());
    }

    @Test
    void anOwnServerStopsTheEngine() {
        ManagedServerBackend old = engine();
        settings.managed = false;
        service.releaseUnused(true);
        assertTrue(isClosed(old));
    }

    @Test
    void turningTheModOffStopsTheEngine() {
        ManagedServerBackend old = engine();
        service.releaseUnused(false);
        assertTrue(isClosed(old));
    }

    @Test
    void otherSettingsKeepTheEngine() {
        ManagedServerBackend m = engine();
        QuestTextTranslator before = service.translator(JA);
        settings.form = "plain";
        service.releaseUnused(true);
        assertSame(m, service.managed());
        assertNotSame(before, service.translator(JA));
        assertSame(m, engine());
    }

    @Test
    void nothingBuiltYet() {
        service.releaseUnused(true);
        service.releaseUnused(false);
        assertNull(service.managed());
    }
}

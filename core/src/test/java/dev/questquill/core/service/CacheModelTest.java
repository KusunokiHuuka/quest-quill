package dev.questquill.core.service;

import dev.questquill.core.runtime.Accelerator;
import dev.questquill.core.runtime.ModelCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CacheModelTest {

    private static ServiceSettings.Engine engine(boolean managed, ServiceSettings.Api api, String serverModel) {
        return new ServiceSettings.Engine(managed, "2b", Accelerator.AUTO, -1, 10, 2, api,
                "http://127.0.0.1:8080", serverModel);
    }

    @Test
    void managedUsesTheModelSize() {
        assertEquals(ModelCatalog.modelId("2b"),
                TranslatorService.cacheModel(engine(true, ServiceSettings.Api.OPENAI, "other")));
    }

    @Test
    void ownServerNeverSharesTheManagedKey() {
        // the managed size setting means nothing for an own server
        assertEquals("external", TranslatorService.cacheModel(engine(false, ServiceSettings.Api.LLAMA_SERVER, "")));
        // llama-server's own API sends no model name: the setting is ignored there
        assertEquals("external", TranslatorService.cacheModel(engine(false, ServiceSettings.Api.LLAMA_SERVER, "x")));
        assertEquals("external:plamo-8b", TranslatorService.cacheModel(engine(false, ServiceSettings.Api.OPENAI, " plamo-8b ")));
        assertEquals("external", TranslatorService.cacheModel(engine(false, ServiceSettings.Api.OPENAI, "  ")));
    }
}

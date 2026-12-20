package dev.questquill.neoforge.client;

import dev.questquill.core.service.Langs;
import dev.questquill.core.service.ServiceSettings;
import dev.questquill.neoforge.TranslateConfig;
import net.minecraft.client.Minecraft;

import java.util.Locale;

/** {@link ServiceSettings} from {@code config/questquill-client.toml}. */
public final class ConfigSettings implements ServiceSettings {

    @Override
    public Engine engine() {
        return new Engine(TranslateConfig.MODE.get() == TranslateConfig.Mode.MANAGED, TranslateConfig.MODEL.get(),
                TranslateConfig.ACCELERATOR.get(), TranslateConfig.GPU_LAYERS.get(), TranslateConfig.IDLE_MINUTES.get(),
                TranslateConfig.MAX_CONCURRENT.get(),
                TranslateConfig.SERVER_API.get() == TranslateConfig.ServerApi.OPENAI ? Api.OPENAI : Api.LLAMA_SERVER,
                TranslateConfig.SERVER_URL.get(), TranslateConfig.SERVER_MODEL.get());
    }

    @Override
    public String form() {
        return TranslateConfig.FORM.get().name().toLowerCase(Locale.ROOT);
    }

    /** {@code translateItemNames} OFF, or AUTO resolving to OFF. */
    @Override
    public boolean keepItemNames(Langs langs) {
        return switch (TranslateConfig.TRANSLATE_ITEM_NAMES.get()) {
            case ON -> false;
            case OFF -> true;
            // the game shows the source language's names (JEI, tooltips): keep the quest's names to match
            case AUTO -> langs.sourceLocale().equalsIgnoreCase(Minecraft.getInstance().getLanguageManager().getSelected());
        };
    }

    @Override
    public boolean translateModNames() {
        return TranslateConfig.TRANSLATE_MOD_NAMES.get();
    }
}

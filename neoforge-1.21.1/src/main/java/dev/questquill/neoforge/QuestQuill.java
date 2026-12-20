package dev.questquill.neoforge;

import com.mojang.logging.LogUtils;
import dev.questquill.core.SharedPaths;
import dev.questquill.neoforge.client.QuestTextHook;
import dev.questquill.neoforge.client.TranslateController;
import dev.questquill.neoforge.client.TranslatorService;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Client-only mod (formerly FTB Quest Translate, mod id {@code ftbqtranslate}): translates FTB Quests text in the quest book with a local PLaMo 3 Translate. */
@Mod(value = QuestQuill.MOD_ID, dist = Dist.CLIENT)
public final class QuestQuill {
    public static final String MOD_ID = "questquill";

    public QuestQuill(IEventBus modBus, ModContainer container) {
        adoptLegacyConfig();
        container.registerConfig(ModConfig.Type.CLIENT, TranslateConfig.SPEC);
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);

        TranslatorService service = TranslatorService.createDefault(FMLPaths.GAMEDIR.get());
        QuestTextHook.init(service);
        TranslateController controller = new TranslateController(service);

        modBus.addListener(RegisterKeyMappingsEvent.class, e -> {
            e.register(TranslateController.TRANSLATE_KEY);
            e.register(TranslateController.CHAPTER_KEY);
            e.register(TranslateController.RETRANSLATE_KEY);
        });
        // resource packs or the game language changed: the name glossary is built again on next use
        modBus.addListener(RegisterClientReloadListenersEvent.class, e -> e.registerReloadListener(
                (ResourceManagerReloadListener) rm -> service.onResourcesReloaded()));
        modBus.addListener(ModConfigEvent.Reloading.class, e -> {
            if (e.getConfig().getSpec() == TranslateConfig.SPEC) {
                Minecraft.getInstance().execute(controller::onConfigChanged);
            }
        });

        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener(ScreenEvent.KeyPressed.Pre.class, controller::onKeyPressed);
        bus.addListener(ScreenEvent.Opening.class, controller::onScreenOpening);
        bus.addListener(ScreenEvent.Render.Post.class, controller::onScreenRender);
        bus.addListener(ClientTickEvent.Post.class, controller::onClientTick);
        bus.addListener(ClientPlayerNetworkEvent.LoggingIn.class, controller::onLoggingIn);
        bus.addListener(ClientPlayerNetworkEvent.LoggingOut.class, controller::onLoggingOut);
        bus.addListener(GameShuttingDownEvent.class, e -> service.close());

        // Development only: scripted in-game check (src/devtest, not in the release jar).
        if (Boolean.getBoolean("questquill.devtest")) {
            try {
                Class.forName("dev.questquill.neoforge.devtest.DevTest")
                        .getMethod("install", TranslateController.class)
                        .invoke(null, controller);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("devtest requested but not on the classpath", e);
            }
        }
    }

    /** Settings and overrides written under the mod's old id are taken over. */
    private static void adoptLegacyConfig() {
        Path config = FMLPaths.CONFIGDIR.get();
        Path oldToml = config.resolve("ftbqtranslate-client.toml");
        Path newToml = config.resolve(MOD_ID + "-client.toml");
        try {
            if (Files.isRegularFile(oldToml) && !Files.exists(newToml)) {
                Files.move(oldToml, newToml);
            }
        } catch (IOException e) {
            LogUtils.getLogger().warn("Could not take over {}", oldToml, e);
        }
        SharedPaths.adoptLegacy(config.resolve(SharedPaths.LEGACY_DIR_NAME),
                config.resolve(MOD_ID));
    }
}

package dev.questquill.neoforge;

import com.mojang.logging.LogUtils;
import dev.questquill.core.CoreLog;
import dev.questquill.core.DataPaths;
import dev.questquill.core.service.TranslatorService;
import dev.questquill.neoforge.client.ConfigSettings;
import dev.questquill.neoforge.client.FtbQuestsSupport;
import dev.questquill.neoforge.client.GlossaryLoader;
import dev.questquill.neoforge.client.QuillConfigScreen;
import dev.questquill.neoforge.client.TranslateController;
import dev.questquill.neoforge.client.TranslateUi;
import dev.questquill.neoforge.client.UpdateNotice;
import dev.questquill.neoforge.client.guide.GuideSupport;
import dev.questquill.neoforge.mixin.QuillMixinPlugin;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

/**
 * Client-only mod (formerly FTB Quest Translate, mod id {@code ftbqtranslate}): translates FTB Quests
 * quest books and GuideME guides with a local PLaMo 3 Translate. Both book mods are optional.
 */
@Mod(value = QuestQuill.MOD_ID, dist = Dist.CLIENT)
public final class QuestQuill {
    public static final String MOD_ID = "questquill";

    public QuestQuill(IEventBus modBus, ModContainer container) {
        CoreLog.forwardTo(QuestQuill::coreLog);
        adoptLegacyConfig();
        container.registerConfig(ModConfig.Type.CLIENT, TranslateConfig.SPEC);

        TranslatorService service = TranslatorService.createDefault(FMLPaths.GAMEDIR.get(), new ConfigSettings(), new GlossaryLoader());
        TranslateUi ui = new TranslateUi(service);
        List<Runnable> onConfigChanged = new ArrayList<>();
        List<Runnable> onResourcesReloaded = new ArrayList<>();

        // the settings screen's "delete saved translations". Queued batch requests are dropped
        // first, so a chapter being translated does not fill the cache again; then what is shown
        // goes back to the original
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> QuillConfigScreen.create(mod, parent,
                () -> {
                    ui.resetProgress();
                    return service.clearCache().thenApplyAsync(n -> {
                        onConfigChanged.forEach(Runnable::run);
                        return n;
                    }, Minecraft.getInstance());
                }));

        modBus.addListener(RegisterKeyMappingsEvent.class, e -> {
            e.register(TranslateUi.TRANSLATE_KEY);
            e.register(TranslateUi.BATCH_KEY);
            e.register(TranslateUi.RETRANSLATE_KEY);
        });
        // resource packs or the game language changed: the name glossary is built again on next use
        modBus.addListener(RegisterClientReloadListenersEvent.class, e -> e.registerReloadListener(
                (ResourceManagerReloadListener) rm -> {
                    service.onResourcesReloaded();
                    onResourcesReloaded.forEach(Runnable::run);
                }));
        modBus.addListener(ModConfigEvent.Loading.class, e -> {
            if (e.getConfig().getSpec() == TranslateConfig.SPEC) {
                TranslateConfig.translatingChanged(); // remembers the settings the game starts with
            }
        });
        modBus.addListener(ModConfigEvent.Reloading.class, e -> {
            if (e.getConfig().getSpec() == TranslateConfig.SPEC) {
                Minecraft.getInstance().execute(() -> {
                    if (!TranslateConfig.translatingChanged()) {
                        return;
                    }
                    ui.resetProgress();
                    service.releaseUnused(TranslateConfig.ENABLED.get());
                    onConfigChanged.forEach(Runnable::run);
                });
            }
        });

        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener(ScreenEvent.Render.Post.class, ui::onScreenRender);
        bus.addListener(RenderGuiEvent.Post.class, e -> ui.onHudRender(e.getGuiGraphics()));
        bus.addListener(ClientTickEvent.Post.class, e -> ui.onTick());
        UpdateNotice updates = new UpdateNotice();
        bus.addListener(ClientTickEvent.Post.class, e -> updates.onTick());
        bus.addListener(ClientPlayerNetworkEvent.LoggingOut.class, e -> ui.resetProgress());
        bus.addListener(GameShuttingDownEvent.class, e -> service.close());

        // Each book mod is optional: its glue (and its classes) only when it is loaded.
        Object questController = null;
        if (ModList.get().isLoaded("ftbquests")) {
            TranslateController controller = FtbQuestsSupport.init(ui);
            onConfigChanged.add(controller::onConfigChanged);
            questController = controller;
        }
        if (ModList.get().isLoaded("guideme")) {
            if (QuillMixinPlugin.guideSupported()) {
                GuideSupport.Hooks guides = GuideSupport.init(ui);
                onConfigChanged.add(guides.onConfigChanged());
                onResourcesReloaded.add(guides.onResourcesReloaded());
            } else {
                LogUtils.getLogger().warn("GuideME {} is not a version Quest Quill supports ({}): guides are not translated",
                        ModList.get().getModContainerById("guideme").map(c -> c.getModInfo().getVersion().toString()).orElse("?"),
                        QuillMixinPlugin.GUIDEME_RANGE);
            }
        }

        // Development only: scripted in-game check (src/devtest, not in the release jar).
        if (Boolean.getBoolean("questquill.devtest")) {
            try {
                // DevTest drives the quest book; without FTB Quests only the startup is checked
                Class.forName(questController != null ? "dev.questquill.neoforge.devtest.DevTest"
                                : "dev.questquill.neoforge.devtest.BareCheck")
                        .getMethod("install", TranslateUi.class, Object.class)
                        .invoke(null, ui, questController);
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
        DataPaths.adoptLegacy(config.resolve(DataPaths.LEGACY_DIR_NAME),
                config.resolve(MOD_ID));
    }

    /** core's {@code java.util.logging} records, into the game's log. */
    private static void coreLog(Level level, String loggerName, String message, Throwable error) {
        Logger log = LoggerFactory.getLogger(loggerName);
        int v = level.intValue();
        if (v >= Level.SEVERE.intValue()) {
            log.error(message, error);
        } else if (v >= Level.WARNING.intValue()) {
            log.warn(message, error);
        } else if (v >= Level.INFO.intValue()) {
            log.info(message, error);
        } else {
            log.debug(message, error);
        }
    }
}

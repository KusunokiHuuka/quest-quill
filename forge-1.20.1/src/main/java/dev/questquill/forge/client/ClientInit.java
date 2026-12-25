package dev.questquill.forge.client;

import dev.questquill.core.CoreLog;
import dev.questquill.core.service.TranslatorService;
import dev.questquill.forge.client.guide.GuideSupport;
import dev.questquill.forge.TranslateConfig;
import dev.questquill.forge.mixin.QuillMixinPlugin;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

/**
 * The client setup. A class of its own, so the mod's entry class names no client-only class:
 * on a dedicated server, loading it would fail on them.
 */
public final class ClientInit {
    private ClientInit() {
    }

    @SuppressWarnings("removal") // FMLJavaModLoadingContext.get(), as in QuestQuill
    public static void init(ModLoadingContext context) {
        CoreLog.forwardTo(ClientInit::coreLog);
        context.registerConfig(ModConfig.Type.CLIENT, TranslateConfig.SPEC);
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();

        TranslatorService service = TranslatorService.createDefault(FMLPaths.GAMEDIR.get(), new ConfigSettings(), new GlossaryLoader());
        TranslateUi ui = new TranslateUi(service);
        List<Runnable> onConfigChanged = new ArrayList<>();
        List<Runnable> onResourcesReloaded = new ArrayList<>();
        // new settings: progress is dropped and what is shown follows them
        Runnable configChanged = () -> {
            if (!TranslateConfig.translatingChanged()) {
                return;
            }
            ui.resetProgress();
            service.releaseUnused(TranslateConfig.ENABLED.get());
            onConfigChanged.forEach(Runnable::run);
        };

        // the settings screen's "delete saved translations". Queued batch requests are dropped
        // first, so a chapter being translated does not fill the cache again; then what is shown
        // goes back to the original
        context.registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class, () -> new ConfigScreenHandler.ConfigScreenFactory(
                (mc, parent) -> QuillConfigScreen.create(parent, () -> {
                    ui.resetProgress();
                    return service.clearCache().thenApplyAsync(n -> {
                        onConfigChanged.forEach(Runnable::run);
                        return n;
                    }, Minecraft.getInstance());
                }, configChanged)));

        Events.on(modBus, RegisterKeyMappingsEvent.class, e -> {
            e.register(TranslateUi.TRANSLATE_KEY);
            e.register(TranslateUi.BATCH_KEY);
            e.register(TranslateUi.RETRANSLATE_KEY);
        });
        // resource packs or the game language changed: the name glossary and the quest lang
        // tables are read again on next use
        Events.on(modBus, RegisterClientReloadListenersEvent.class, e -> e.registerReloadListener(
                (ResourceManagerReloadListener) rm -> {
                    service.onResourcesReloaded();
                    QuestLang.invalidate();
                    onResourcesReloaded.forEach(Runnable::run);
                }));
        Events.on(modBus, ModConfigEvent.Loading.class, e -> {
            if (e.getConfig().getSpec() == TranslateConfig.SPEC) {
                TranslateConfig.translatingChanged(); // remembers the settings the game starts with
            }
        });
        Events.on(modBus, ModConfigEvent.Reloading.class, e -> {
            if (e.getConfig().getSpec() == TranslateConfig.SPEC) {
                Minecraft.getInstance().execute(configChanged);
            }
        });

        Events.on(ScreenEvent.Render.Post.class, ui::onScreenRender);
        Events.on(RenderGuiEvent.Post.class, e -> ui.onHudRender(e.getGuiGraphics()));
        Events.onClientTick(ui::onTick);
        Events.onClientTick(new UpdateNotice()::onTick);
        Events.on(ClientPlayerNetworkEvent.LoggingOut.class, e -> ui.resetProgress());
        Events.on(GameShuttingDownEvent.class, e -> service.close());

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
                LoggerFactory.getLogger(ClientInit.class).warn(
                        "GuideME {} is not a version Quest Quill supports ({}): guides are not translated",
                        ModList.get().getModContainerById("guideme").map(c -> c.getModInfo().getVersion().toString()).orElse("?"),
                        QuillMixinPlugin.GUIDEME_RANGE);
            }
        }

        // Development only: scripted in-game check (src/devtest, not in the release jar).
        if (Boolean.getBoolean("questquill.devtest")) {
            try {
                // DevTest drives the quest book; without FTB Quests only the startup is checked
                Class.forName(questController != null ? "dev.questquill.forge.devtest.DevTest"
                                : "dev.questquill.forge.devtest.BareCheck")
                        .getMethod("install", TranslateUi.class, Object.class)
                        .invoke(null, ui, questController);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("devtest requested but not on the classpath", e);
            }
        }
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

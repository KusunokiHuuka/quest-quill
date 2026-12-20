package dev.questquill.neoforge.client;

import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.bus.api.IEventBus;

/** Quest book translation. Only touched when FTB Quests is loaded (its classes are needed). */
public final class FtbQuestsSupport {
    private FtbQuestsSupport() {
    }

    public static TranslateController init(TranslateUi ui) {
        QuestTextHook.init(ui.service());
        TranslateController controller = new TranslateController(ui);
        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener(ScreenEvent.KeyPressed.Pre.class, controller::onKeyPressed);
        bus.addListener(ScreenEvent.Opening.class, controller::onScreenOpening);
        bus.addListener(ClientTickEvent.Post.class, controller::onClientTick);
        bus.addListener(ClientPlayerNetworkEvent.LoggingIn.class, controller::onLoggingIn);
        bus.addListener(ClientPlayerNetworkEvent.LoggingOut.class, controller::onLoggingOut);
        return controller;
    }
}

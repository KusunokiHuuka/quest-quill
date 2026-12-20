package dev.questquill.forge.client;

import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ScreenEvent;

/** Quest book translation. Only touched when FTB Quests is loaded (its classes are needed). */
public final class FtbQuestsSupport {
    private FtbQuestsSupport() {
    }

    public static TranslateController init(TranslateUi ui) {
        QuestTextHook.init(ui.service());
        TranslateController controller = new TranslateController(ui);
        QuestLang.onLoaded(controller::onLangLoaded);
        Events.on(ScreenEvent.KeyPressed.Pre.class, controller::onKeyPressed);
        Events.on(ScreenEvent.Opening.class, controller::onScreenOpening);
        Events.onClientTick(controller::onClientTick);
        Events.on(ClientPlayerNetworkEvent.LoggingOut.class, controller::onLoggingOut);
        return controller;
    }
}

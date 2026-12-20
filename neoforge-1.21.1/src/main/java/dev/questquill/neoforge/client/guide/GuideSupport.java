package dev.questquill.neoforge.client.guide;

import dev.questquill.neoforge.client.TranslateUi;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

/** GuideME guide translation. Only touched when GuideME is loaded (its classes are needed). */
public final class GuideSupport {
    private GuideSupport() {
    }

    /** What the mod calls on the guide side. */
    public record Hooks(Runnable onConfigChanged, Runnable onResourcesReloaded) {
    }

    /** Wires the guide keys and refreshing. */
    public static Hooks init(TranslateUi ui) {
        GuideHook.init(ui.service());
        GuideController controller = new GuideController(ui);
        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener(ScreenEvent.KeyPressed.Pre.class, controller::onKeyPressed);
        bus.addListener(ScreenEvent.Opening.class, controller::onScreenOpening);
        bus.addListener(ClientTickEvent.Post.class, controller::onClientTick);
        return new Hooks(controller::onConfigChanged, controller::onResourcesReloaded);
    }
}

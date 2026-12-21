package dev.questquill.forge.client.guide;

import dev.questquill.forge.client.Events;
import dev.questquill.forge.client.TranslateUi;
import net.minecraftforge.client.event.ScreenEvent;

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
        Events.on(ScreenEvent.KeyPressed.Pre.class, controller::onKeyPressed);
        Events.on(ScreenEvent.Opening.class, controller::onScreenOpening);
        Events.onClientTick(controller::onClientTick);
        return new Hooks(controller::onConfigChanged, controller::onResourcesReloaded);
    }
}

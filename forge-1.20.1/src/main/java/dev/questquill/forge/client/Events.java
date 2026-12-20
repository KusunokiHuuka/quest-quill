package dev.questquill.forge.client;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;

import java.util.function.Consumer;

/**
 * Listener registration with the event type given: Forge 1.20.1's bus cannot read it from a
 * lambda.
 */
public final class Events {
    private Events() {
    }

    /** On the game bus. */
    public static <T extends Event> void on(Class<T> type, Consumer<T> listener) {
        on(MinecraftForge.EVENT_BUS, type, listener);
    }

    public static <T extends Event> void on(IEventBus bus, Class<T> type, Consumer<T> listener) {
        bus.addListener(EventPriority.NORMAL, false, type, listener);
    }

    /** At the end of every client tick (NeoForge's {@code ClientTickEvent.Post}). */
    public static void onClientTick(Runnable listener) {
        on(TickEvent.ClientTickEvent.class, e -> {
            if (e.phase == TickEvent.Phase.END) {
                listener.run();
            }
        });
    }
}

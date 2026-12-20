package dev.questquill.neoforge.mixin.client;

import net.minecraft.client.StringSplitter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Character widths, for the line break finder that {@link LineBreakFinderMixin} takes over. */
@Mixin(StringSplitter.class)
public interface StringSplitterAccessor {
    @Accessor("widthProvider")
    StringSplitter.WidthProvider questquill$widthProvider();
}

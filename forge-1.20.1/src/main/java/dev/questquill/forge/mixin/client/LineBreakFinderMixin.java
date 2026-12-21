package dev.questquill.forge.mixin.client;

import dev.questquill.core.display.LineBreaks;
import dev.questquill.forge.client.LineWrap;
import net.minecraft.client.StringSplitter;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Wraps Japanese and Chinese text between characters instead of only at spaces, keeping Latin
 * names such as "Iron Ingot" on one line ({@link LineBreaks}). This is where FTB Quests' quest
 * text (and every other {@code Font.split}) finds its line ends; GuideME lays out its own text
 * with Java's line breaker and is not affected.
 *
 * <p>The method is the game's own, with only the break position chosen differently; text
 * without CJK characters wraps exactly as before. Off together with the mod's "Enabled".
 */
@Mixin(targets = "net.minecraft.client.StringSplitter$LineBreakFinder")
abstract class LineBreakFinderMixin {
    // The annotation processor warns that it cannot find this synthetic field; it still maps it
    // (build/mixin/*.mappings.tsrg), and the release jar names it f_92460_.
    @Shadow
    @Final
    StringSplitter this$0;
    @Shadow
    @Final
    private float maxWidth;
    @Shadow
    private boolean hadNonZeroWidthChar;
    @Shadow
    private float width;
    @Shadow
    private int nextChar;
    @Shadow
    private int offset;

    /** 0: not decided yet, 1: this mod finds the breaks, 2: the game does. */
    @Unique
    private byte questquill$mode;
    @Unique
    private LineBreaks.Finder<Style> questquill$finder;

    @Shadow
    private boolean finishIteration(int index, Style style) {
        throw new AssertionError();
    }

    @Inject(method = "accept", at = @At("HEAD"), cancellable = true)
    private void questquill$accept(int position, Style style, int codePoint, CallbackInfoReturnable<Boolean> cir) {
        if (questquill$mode == 0) {
            questquill$mode = LineWrap.active() ? (byte) 1 : (byte) 2;
            if (questquill$mode == 1) {
                questquill$finder = new LineBreaks.Finder<>();
            }
        }
        if (questquill$mode != 1 || codePoint == '\n') {
            return;
        }
        int index = position + offset;
        questquill$finder.accept(index, codePoint, style);
        float w = ((StringSplitterAccessor) this$0).questquill$widthProvider().getWidth(codePoint, style);
        width += w;
        if (!hadNonZeroWidthChar || !(width > maxWidth)) {
            hadNonZeroWidthChar |= w != 0.0F;
            nextChar = index + Character.charCount(codePoint);
            cir.setReturnValue(true);
            return;
        }
        int at = questquill$finder.breakAt();
        cir.setReturnValue(at != -1
                ? finishIteration(at, questquill$finder.breakStyle())
                : finishIteration(index, style));
    }
}

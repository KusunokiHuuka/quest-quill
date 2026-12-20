package dev.questquill.neoforge.mixin.guideme;

import guideme.compiler.ParsedGuidePage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A page's markdown source, to parse a fresh tree for the translated copy. */
@Mixin(value = ParsedGuidePage.class, remap = false)
public interface ParsedGuidePageAccessor {
    @Accessor("source")
    String questquill$source();
}

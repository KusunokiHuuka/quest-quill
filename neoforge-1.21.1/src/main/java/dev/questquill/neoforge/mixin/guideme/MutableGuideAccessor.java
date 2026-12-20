package dev.questquill.neoforge.mixin.guideme;

import guideme.compiler.ParsedGuidePage;
import guideme.internal.MutableGuide;
import guideme.navigation.NavigationTree;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Map;

/** Rebuilding a guide's sidebar after its titles were translated. */
@Mixin(value = MutableGuide.class, remap = false)
public interface MutableGuideAccessor {
    @Accessor("pages")
    Map<ResourceLocation, ParsedGuidePage> questquill$pages();

    @Accessor("navigationTree")
    void questquill$setNavigationTree(NavigationTree tree);

    @Invoker("buildNavigation")
    NavigationTree questquill$buildNavigation();
}

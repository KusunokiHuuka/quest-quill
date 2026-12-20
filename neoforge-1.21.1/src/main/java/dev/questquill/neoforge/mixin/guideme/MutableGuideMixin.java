package dev.questquill.neoforge.mixin.guideme;

import dev.questquill.neoforge.client.guide.GuideHook;
import guideme.compiler.ParsedGuidePage;
import guideme.internal.MutableGuide;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;

/**
 * Every page a guide shows is fetched through {@code getParsedPage}, and its sidebar is built from
 * the pages handed to {@code NavigationTree.build}. {@link GuideHook} swaps in translated pages
 * and titles where it has them; otherwise GuideME runs as usual.
 */
@Mixin(value = MutableGuide.class, remap = false)
public abstract class MutableGuideMixin {

    @Inject(method = "getParsedPage", at = @At("RETURN"), cancellable = true)
    private void questquill$page(ResourceLocation id, CallbackInfoReturnable<ParsedGuidePage> cir) {
        ParsedGuidePage original = cir.getReturnValue();
        ParsedGuidePage shown = GuideHook.page(((MutableGuide) (Object) this).getId(), original);
        if (shown != original) {
            cir.setReturnValue(shown);
        }
    }

    @ModifyArg(method = "buildNavigation", at = @At(value = "INVOKE",
            target = "Lguideme/navigation/NavigationTree;build(Ljava/util/Collection;)Lguideme/navigation/NavigationTree;"))
    private Collection<ParsedGuidePage> questquill$navigation(Collection<ParsedGuidePage> pages) {
        return GuideHook.navigationPages(((MutableGuide) (Object) this).getId(), pages);
    }
}

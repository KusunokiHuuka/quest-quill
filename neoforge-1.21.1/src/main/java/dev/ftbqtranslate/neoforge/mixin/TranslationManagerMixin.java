package dev.ftbqtranslate.neoforge.mixin;

import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.translation.TranslationKey;
import dev.ftb.mods.ftbquests.quest.translation.TranslationManager;
import dev.ftbqtranslate.neoforge.client.QuestTextHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;

/**
 * Every quest title, subtitle and description is read through these two methods. When
 * {@link QuestTextHook} has something to show (a translation, the pack's own target-language
 * text, or the original), it replaces the result; otherwise FTB Quests runs as usual.
 */
@Mixin(value = TranslationManager.class, remap = false)
public abstract class TranslationManagerMixin {

    @Inject(method = "getStringTranslation", at = @At("HEAD"), cancellable = true)
    private void ftbqtranslate$string(QuestObjectBase object, String locale, TranslationKey subKey,
                                      CallbackInfoReturnable<Optional<String>> cir) {
        Optional<String> r = QuestTextHook.string((TranslationManager) (Object) this, object, locale, subKey);
        if (r != null) {
            cir.setReturnValue(r);
        }
    }

    @Inject(method = "getStringListTranslation", at = @At("HEAD"), cancellable = true)
    private void ftbqtranslate$list(QuestObjectBase object, String locale, TranslationKey subKey,
                                    CallbackInfoReturnable<Optional<List<String>>> cir) {
        Optional<List<String>> r = QuestTextHook.list((TranslationManager) (Object) this, object, locale, subKey);
        if (r != null) {
            cir.setReturnValue(r);
        }
    }
}

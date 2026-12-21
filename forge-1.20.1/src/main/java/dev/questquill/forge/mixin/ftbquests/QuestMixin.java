package dev.questquill.forge.mixin.ftbquests;

import dev.ftb.mods.ftbquests.quest.Quest;
import dev.questquill.forge.client.QuestTextHook;
import dev.questquill.forge.client.QuestTextHook.TextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * A quest's subtitle and description. The quest panel cuts the description into pages from the
 * raw lines ({@code buildDescriptionIndex}) and shows the parsed ones ({@code getDescription}):
 * both read the same lines here, so the pages match also when an override has more or fewer lines.
 */
@Mixin(value = Quest.class, remap = false)
public abstract class QuestMixin {

    @ModifyArg(method = "getSubtitle", at = @At(value = "INVOKE",
            target = "Ldev/ftb/mods/ftbquests/util/TextUtils;parseRawText(Ljava/lang/String;)Lnet/minecraft/network/chat/Component;"))
    private String questquill$subtitle(String raw) {
        return QuestTextHook.string((Quest) (Object) this, TextField.QUEST_SUBTITLE, raw);
    }

    @Redirect(method = "getDescription", at = @At(value = "FIELD",
            target = "Ldev/ftb/mods/ftbquests/quest/Quest;rawDescription:Ljava/util/List;"))
    private List<String> questquill$description(Quest quest) {
        return QuestTextHook.list(quest, TextField.QUEST_DESC, quest.getRawDescription());
    }

    /**
     * The lines {@code buildDescriptionIndex} works on, worked out once per call: it reads the
     * field for every line (the loop test and the body), and each read would resolve them all.
     */
    @Unique
    private List<String> questquill$pageLines;

    @Inject(method = "buildDescriptionIndex", at = @At("HEAD"))
    private void questquill$pagesStart(CallbackInfoReturnable<?> cir) {
        Quest quest = (Quest) (Object) this;
        questquill$pageLines = QuestTextHook.list(quest, TextField.QUEST_DESC, quest.getRawDescription());
    }

    @Redirect(method = "buildDescriptionIndex", at = @At(value = "FIELD",
            target = "Ldev/ftb/mods/ftbquests/quest/Quest;rawDescription:Ljava/util/List;"))
    private List<String> questquill$pages(Quest quest) {
        List<String> lines = questquill$pageLines;
        return lines != null ? lines : QuestTextHook.list(quest, TextField.QUEST_DESC, quest.getRawDescription());
    }

    @Inject(method = "buildDescriptionIndex", at = @At("RETURN"))
    private void questquill$pagesEnd(CallbackInfoReturnable<?> cir) {
        questquill$pageLines = null;
    }
}

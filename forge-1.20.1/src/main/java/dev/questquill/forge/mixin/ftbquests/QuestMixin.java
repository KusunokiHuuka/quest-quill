package dev.questquill.forge.mixin.ftbquests;

import dev.ftb.mods.ftbquests.quest.Quest;
import dev.questquill.forge.client.QuestTextHook;
import dev.questquill.forge.client.QuestTextHook.TextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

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

    @Redirect(method = "buildDescriptionIndex", at = @At(value = "FIELD",
            target = "Ldev/ftb/mods/ftbquests/quest/Quest;rawDescription:Ljava/util/List;"))
    private List<String> questquill$pages(Quest quest) {
        return QuestTextHook.list(quest, TextField.QUEST_DESC, quest.getRawDescription());
    }
}

package dev.questquill.forge.mixin.ftbquests;

import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.questquill.forge.client.QuestTextHook;
import dev.questquill.forge.client.QuestTextHook.TextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Every quest object's title (chapters, quests, tasks, rewards), right before it is parsed. */
@Mixin(value = QuestObjectBase.class, remap = false)
public abstract class QuestObjectBaseMixin {

    @ModifyArg(method = "getTitle", at = @At(value = "INVOKE",
            target = "Ldev/ftb/mods/ftbquests/util/TextUtils;parseRawText(Ljava/lang/String;)Lnet/minecraft/network/chat/Component;"))
    private String questquill$title(String raw) {
        return QuestTextHook.string((QuestObjectBase) (Object) this, TextField.TITLE, raw);
    }
}

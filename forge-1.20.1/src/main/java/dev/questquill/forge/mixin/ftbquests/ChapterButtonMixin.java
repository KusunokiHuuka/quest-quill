package dev.questquill.forge.mixin.ftbquests;

import dev.ftb.mods.ftbquests.client.gui.quests.ChapterPanel;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.questquill.forge.client.QuestTextHook;
import dev.questquill.forge.client.QuestTextHook.TextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;

/** A chapter's subtitle, which the chapter list parses itself (its tooltip). */
@Mixin(value = ChapterPanel.ChapterButton.class, remap = false)
public abstract class ChapterButtonMixin {

    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Ldev/ftb/mods/ftbquests/quest/Chapter;getRawSubtitle()Ljava/util/List;"))
    private List<String> questquill$subtitle(Chapter chapter) {
        return QuestTextHook.list(chapter, TextField.CHAPTER_SUBTITLE, chapter.getRawSubtitle());
    }
}

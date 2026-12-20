package dev.questquill.forge.mixin.ftbquests;

import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import dev.ftb.mods.ftbquests.quest.Chapter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** FTB Quests 2001.x has no getter for the selected chapter. */
@Mixin(value = QuestScreen.class, remap = false)
public interface QuestScreenAccessor {
    @Accessor("selectedChapter")
    Chapter questquill$selectedChapter();
}

package dev.questquill.neoforge.mixin.ftbquests;

import dev.ftb.mods.ftbquests.quest.translation.TranslationManager;
import dev.ftb.mods.ftbquests.quest.translation.TranslationTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** Read access to FTB Quests' per-locale translation tables. */
@Mixin(value = TranslationManager.class, remap = false)
public interface TranslationManagerAccessor {
    @Accessor("map")
    Map<String, TranslationTable> questquill$map();
}

package dev.questquill.neoforge.mixin.ftbquests;

import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.Widget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets the key handler see whether a text box (search, ...) has focus. */
@Mixin(value = BaseScreen.class, remap = false)
public interface BaseScreenAccessor {
    @Accessor("focusedWidget")
    Widget questquill$focusedWidget();
}

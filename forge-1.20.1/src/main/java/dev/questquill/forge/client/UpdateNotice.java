package dev.questquill.forge.client;

import dev.questquill.forge.TranslateConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.VersionChecker;
import net.minecraftforge.forgespi.language.IModInfo;

/**
 * Tells in the chat, once per game start, that a newer version is out. The mod loader looks that up
 * while the game starts ({@code updateJSONURL}, the repository's {@code update.json}; its own
 * {@code versionCheck} setting turns it off for all mods); this only says what it found. Always in
 * English.
 */
public final class UpdateNotice {
    /** Not among the messages every mod writes when a world is joined. */
    private static final int TICKS_IN_WORLD = 100;
    private static final int TICKS_BETWEEN_LOOKS = 20;

    private int ticks;
    private boolean done;

    /** Every client tick. */
    public void onTick() {
        Minecraft mc = Minecraft.getInstance();
        if (done || mc.player == null) {
            ticks = 0;
            return;
        }
        // the loader asks for one mod after the other: the answer may come late
        if (++ticks < TICKS_IN_WORLD || ticks % TICKS_BETWEEN_LOOKS != 0 || mc.screen != null
                || !TranslateConfig.SPEC.isLoaded() || !TranslateConfig.ENABLED.get() || !TranslateConfig.UPDATE_NOTICE.get()) {
            return;
        }
        IModInfo mod = ModList.get().getModContainerById("questquill").orElseThrow().getModInfo();
        VersionChecker.CheckResult result = VersionChecker.getResult(mod);
        if (result.status() == VersionChecker.Status.PENDING) {
            return;
        }
        done = true;
        if (result.status() == VersionChecker.Status.OUTDATED || result.status() == VersionChecker.Status.BETA_OUTDATED) {
            mc.gui.getChat().addMessage(message(String.valueOf(result.target()), mod.getVersion().toString(), result.url()));
        }
    }

    private static Component message(String latest, String installed, String url) {
        MutableComponent text = Component.literal("[Quest Quill] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal("Version " + latest + " is available (you have " + installed + "). ")
                        .withStyle(ChatFormatting.WHITE));
        if (url != null && !url.isBlank()) {
            text.append(Component.literal("[Download]").withStyle(s -> s.withColor(ChatFormatting.GREEN).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(url)))));
        }
        return text;
    }
}

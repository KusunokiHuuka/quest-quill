package dev.questquill.forge;

import dev.questquill.forge.client.ClientInit;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

/**
 * Client-only mod: translates FTB Quests quest books and GuideME guides with a local PLaMo 3
 * Translate. Both book mods are optional. On a dedicated server it does nothing.
 */
@Mod(QuestQuill.MOD_ID)
public final class QuestQuill {
    public static final String MOD_ID = "questquill";

    // ModLoadingContext.get(): the constructor parameter that replaces it is not in every 47.x
    @SuppressWarnings("removal")
    public QuestQuill() {
        ModLoadingContext context = ModLoadingContext.get();
        // client-only: a server without the mod is fine, and so is a server with it
        context.registerExtensionPoint(IExtensionPoint.DisplayTest.class, () -> new IExtensionPoint.DisplayTest(
                () -> IExtensionPoint.DisplayTest.IGNORESERVERONLY, (remote, fromServer) -> true));
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }
        ClientInit.init(context);
    }
}

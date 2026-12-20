package dev.questquill.neoforge.devtest;

import com.mojang.logging.LogUtils;
import dev.questquill.neoforge.client.TranslateUi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Devtest without FTB Quests ({@code -Pdevtest.without=ftbquests,...}): the game reaches the title
 * screen with the mod loaded, the settings screen opens, then it quits. {@link DevTest} needs FTB
 * Quests, so this runs instead.
 */
public final class BareCheck {
    private static final Logger LOG = LogUtils.getLogger();
    private static int step;
    private static int wait;

    private BareCheck() {
    }

    public static void install(TranslateUi ui, Object questController) {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
    }

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (wait > 0) {
            wait--;
            return;
        }
        if (step == 0 && mc.screen instanceof TitleScreen) {
            var mod = ModList.get().getModContainerById("questquill").orElseThrow();
            mc.setScreen(mod.getCustomExtension(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class)
                    .orElseThrow().createScreen(mod, mc.screen));
            step = 1;
            wait = 20;
        } else if (step == 1) {
            List<String> report = new ArrayList<>();
            report.add("PASS title screen reached; ftbquests loaded: " + ModList.get().isLoaded("ftbquests")
                    + ", guideme loaded: " + ModList.get().isLoaded("guideme"));
            report.add((mc.screen != null && !(mc.screen instanceof TitleScreen) ? "PASS" : "FAIL")
                    + " settings screen open: " + (mc.screen == null ? null : mc.screen.getClass().getSimpleName()));
            // not DevTest.shot: DevTest needs FTB Quests classes
            net.minecraft.client.Screenshot.grab(mc.gameDirectory,
                    System.getProperty("questquill.devtest.label", "run") + "-bare.png", mc.getMainRenderTarget(), msg -> {
                    });
            Path out = mc.gameDirectory.toPath().resolve("devtest")
                    .resolve(System.getProperty("questquill.devtest.label", "run") + "-report.txt");
            try {
                Files.createDirectories(out.getParent());
                Files.write(out, report, StandardCharsets.UTF_8);
            } catch (IOException e) {
                LOG.error("[devtest] cannot write report", e);
            }
            step = 2;
            mc.stop();
        }
    }
}

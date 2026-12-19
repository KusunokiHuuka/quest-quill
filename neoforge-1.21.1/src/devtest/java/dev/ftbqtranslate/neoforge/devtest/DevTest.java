package dev.ftbqtranslate.neoforge.devtest;

import com.mojang.logging.LogUtils;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import dev.ftbqtranslate.neoforge.client.DownloadConsentScreen;
import dev.ftbqtranslate.neoforge.client.QuestTextHook;
import dev.ftbqtranslate.neoforge.client.TranslateController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Scripted in-game check, run with {@code -Dftbqtranslate.devtest=true} (see the {@code devtest}
 * run in build.gradle). Opens a flat creative world, then for each test quest: opens it, takes a
 * screenshot, presses G like a player, waits for the translation, screenshots again, presses G
 * again, and writes what the quest book shows to {@code devtest/report.txt}. Then quits.
 *
 * <p>Properties: {@code ftbqtranslate.devtest.quests} (comma-separated hex ids, default: the
 * first quests with a description), {@code ftbqtranslate.devtest.count} (default 3),
 * {@code ftbqtranslate.devtest.label} (report/screenshot prefix).
 */
public final class DevTest {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String WORLD = "ftbqt-devtest";
    private static final int TIMEOUT_TICKS = 20 * 600;

    private final TranslateController controller;
    private final String label = System.getProperty("ftbqtranslate.devtest.label", "run");
    private final List<String> report = new ArrayList<>();
    private List<Quest> quests;
    private int questIndex;
    private int step;
    private int wait;
    private int waited;
    private boolean worldStarted;

    private DevTest(TranslateController controller) {
        this.controller = controller;
    }

    public static void install(TranslateController controller) {
        DevTest t = new DevTest(controller);
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> t.tick());
        LOG.info("[devtest] installed");
    }

    private void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (!worldStarted) {
            if (mc.screen instanceof TitleScreen) {
                worldStarted = true;
                startWorld(mc);
            }
            return;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        try {
            run(mc);
        } catch (RuntimeException e) {
            LOG.error("[devtest] failed", e);
            report.add("FAILED: " + e);
            finish(mc);
        }
    }

    private void run(Minecraft mc) {
        if (quests == null) {
            if (mc.player == null || !ClientQuestFile.exists()) {
                return;
            }
            quests = pickQuests(ClientQuestFile.INSTANCE);
            report.add("game language: " + mc.options.languageCode + ", target: " + QuestTextHook.targetLocale());
            report.add("quests: " + quests.size());
            wait = 60;
            return;
        }
        if (questIndex >= quests.size()) {
            finish(mc);
            return;
        }
        Quest q = quests.get(questIndex);
        String name = label + "-" + QuestObjectBase.getCodeString(q);
        switch (step) {
            case 0 -> {
                ClientQuestFile.openBookToQuestObject(q.id);
                step = 1;
                wait = 40;
            }
            case 1 -> {
                dump("BEFORE " + QuestObjectBase.getCodeString(q), q);
                shot(mc, name + "-0-before");
                pressG(mc);
                step = 2;
                waited = 0;
                wait = 10;
            }
            case 2 -> {
                if (mc.screen instanceof DownloadConsentScreen consent) {
                    shot(mc, name + "-0a-consent");
                    Button accept = consent.children().stream()
                            .filter(c -> c instanceof Button).map(c -> (Button) c).findFirst().orElseThrow();
                    report.add("consent screen shown; accepting");
                    accept.onPress();
                    wait = 10;
                    return;
                }
                if (waited == 40 || waited == 400) {
                    shot(mc, name + "-0b-progress-" + waited);
                }
                if (controller.busy() && waited++ < TIMEOUT_TICKS) {
                    return;
                }
                if (waited >= TIMEOUT_TICKS) {
                    report.add("TIMEOUT waiting for translation");
                }
                step = 3;
                wait = 20;
            }
            case 3 -> {
                dump("AFTER G (state " + QuestTextHook.state(q.id) + ")", q);
                shot(mc, name + "-1-after-g");
                pressG(mc);
                step = 4;
                wait = 20;
            }
            case 4 -> {
                dump("AFTER 2nd G (state " + QuestTextHook.state(q.id) + ")", q);
                shot(mc, name + "-2-after-2nd-g");
                step = 0;
                questIndex++;
                wait = 10;
            }
            default -> throw new IllegalStateException();
        }
    }

    private static List<Quest> pickQuests(ClientQuestFile file) {
        String ids = System.getProperty("ftbqtranslate.devtest.quests", "").strip();
        List<Quest> out = new ArrayList<>();
        if (!ids.isEmpty()) {
            for (String id : ids.split(",")) {
                Quest q = file.getQuest(QuestObjectBase.parseCodeString(id.strip()));
                if (q != null) {
                    out.add(q);
                } else {
                    LOG.warn("[devtest] no quest {}", id);
                }
            }
            return out;
        }
        int count = Integer.getInteger("ftbqtranslate.devtest.count", 3);
        List<Quest> all = new ArrayList<>();
        file.forAllQuests(all::add);
        all.sort(Comparator.comparingInt((Quest q) -> q.getChapter().getIndex()).thenComparingLong(q -> q.id));
        for (Quest q : all) {
            if (q.getRawDescription().stream().filter(l -> !l.isBlank()).count() >= 3) {
                out.add(q);
                if (out.size() >= count) {
                    break;
                }
            }
        }
        return out;
    }

    private void dump(String title, Quest q) {
        report.add("== " + title);
        report.add("title:    " + q.getTitle().getString());
        String sub = q.getSubtitle().getString();
        if (!sub.isEmpty()) {
            report.add("subtitle: " + sub);
        }
        for (String l : q.getRawDescription()) {
            report.add("  | " + l);
        }
        for (Task t : q.getTasks()) {
            report.add("task:     " + t.getTitle().getString());
        }
        for (Reward r : q.getRewards()) {
            report.add("reward:   " + r.getTitle().getString());
        }
    }

    private static void pressG(Minecraft mc) {
        long window = mc.getWindow().getWindow();
        int scan = GLFW.glfwGetKeyScancode(GLFW.GLFW_KEY_G);
        mc.keyboardHandler.keyPress(window, GLFW.GLFW_KEY_G, scan, GLFW.GLFW_PRESS, 0);
        mc.keyboardHandler.keyPress(window, GLFW.GLFW_KEY_G, scan, GLFW.GLFW_RELEASE, 0);
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, name.toLowerCase(Locale.ROOT) + ".png", mc.getMainRenderTarget(),
                msg -> LOG.info("[devtest] {}", msg.getString()));
    }

    private void startWorld(Minecraft mc) {
        if (mc.getLevelSource().levelExists(WORLD)) {
            mc.createWorldOpenFlows().openWorld(WORLD, () -> mc.setScreen(new TitleScreen()));
            return;
        }
        LevelSettings settings = new LevelSettings(WORLD, GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                new GameRules(), WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(WORLD, settings, new WorldOptions(1L, false, false),
                reg -> reg.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                        .createWorldDimensions(),
                new TitleScreen());
    }

    private void finish(Minecraft mc) {
        Path out = mc.gameDirectory.toPath().resolve("devtest").resolve(label + "-report.txt");
        try {
            Files.createDirectories(out.getParent());
            Files.write(out, report, StandardCharsets.UTF_8);
            LOG.info("[devtest] report written to {}", out);
        } catch (IOException e) {
            LOG.error("[devtest] cannot write report", e);
        }
        quests = List.of();
        questIndex = Integer.MAX_VALUE;
        wait = Integer.MAX_VALUE;
        mc.stop();
    }
}

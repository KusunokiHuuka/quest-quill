package dev.ftbqtranslate.neoforge.devtest;

import com.mojang.logging.LogUtils;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import dev.ftb.mods.ftbquests.quest.translation.TranslationKey;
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
 * {@code ftbqtranslate.devtest.label} (report/screenshot prefix),
 * {@code ftbqtranslate.devtest.script}: {@code quests} (default, the G walk above) or {@code p4}
 * (override file, Ctrl+G, Shift+G on a small chapter, Shift+G again, Shift+G cancel on a big one).
 */
public final class DevTest {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String WORLD = "ftbqt-devtest";
    private static final int TIMEOUT_TICKS = 20 * 600;

    private final TranslateController controller;
    private final String label = System.getProperty("ftbqtranslate.devtest.label", "run");
    private final String script = System.getProperty("ftbqtranslate.devtest.script", "quests");
    private static final String OVERRIDE_TITLE = "【上書き】テスト用タイトル";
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
            report.add("game language: " + mc.options.languageCode + ", target: " + QuestTextHook.targetLocale()
                    + ", langs: " + QuestTextHook.langs(ClientQuestFile.INSTANCE)
                    + ", unsupported: " + QuestTextHook.unsupportedLocale(ClientQuestFile.INSTANCE));
            report.add("quests: " + quests.size() + ", script: " + script);
            if (script.equals("p4")) {
                writeOverride(mc, quests.get(0));
            }
            wait = 60;
            return;
        }
        if (script.equals("p4")) {
            runP4(mc);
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

    // ---- Phase 4 script ----

    private Chapter chapter;

    private void runP4(Minecraft mc) {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        Quest q = quests.get(0);
        String id = QuestObjectBase.getCodeString(q);
        switch (step) {
            case 0 -> {
                ClientQuestFile.openBookToQuestObject(q.id);
                step = 1;
                wait = 40;
            }
            case 1 -> {
                dump("OVERRIDE " + id, q);
                check("override title shown", OVERRIDE_TITLE.equals(q.getTitle().getString()));
                shot(mc, label + "-p4-0-override");
                press(mc, GLFW.GLFW_MOD_CONTROL);
                step = 2;
                waited = 0;
                wait = 2;
            }
            case 2 -> {
                if (waited == 0) {
                    check("Ctrl+G sent requests", controller.busy());
                    shot(mc, label + "-p4-1-ctrl-g-progress");
                }
                if (awaitIdle()) {
                    return;
                }
                dump("AFTER CTRL+G (state " + QuestTextHook.state(q.id) + ")", q);
                // the smallest chapter with a few quests, for Shift+G
                chapter = file.getAllChapters().stream()
                        .filter(c -> c.getQuests().size() >= 3)
                        .min(Comparator.comparingInt(c -> c.getQuests().size())).orElseThrow();
                report.add("== SHIFT+G chapter " + chapter.getTitle().getString() + " (" + chapter.getQuests().size() + " quests)");
                ClientQuestFile.openBookToQuestObject(chapter.id);
                step = 3;
                wait = 40;
            }
            case 3 -> {
                shot(mc, label + "-p4-2-chapter-before");
                report.add("translated before: " + translatedCount(chapter) + "/" + chapter.getQuests().size());
                press(mc, GLFW.GLFW_MOD_SHIFT);
                step = 4;
                waited = 0;
                wait = 2;
            }
            case 4 -> {
                if (waited == 10) {
                    shot(mc, label + "-p4-3-chapter-progress");
                }
                if (awaitIdle()) {
                    return;
                }
                report.add("chapter title: " + chapter.getTitle().getString());
                for (Quest cq : chapter.getQuests()) {
                    report.add("  " + QuestObjectBase.getCodeString(cq) + " " + cq.getTitle().getString()
                            + " [" + QuestTextHook.state(cq.id) + "]");
                }
                int n = translatedCount(chapter);
                int titled = titledCount(chapter);
                check("every quest title in the chapter translated (" + n + "/" + titled + ")", n == titled && titled > 0);
                shot(mc, label + "-p4-4-chapter-after");
                press(mc, GLFW.GLFW_MOD_SHIFT); // again: everything cached -> "already translated"
                step = 5;
                wait = 5;
            }
            case 5 -> {
                check("second Shift+G sent nothing", !controller.busy());
                shot(mc, label + "-p4-5-chapter-again");
                // the biggest chapter, to cancel
                chapter = file.getAllChapters().stream()
                        .max(Comparator.comparingInt(c -> c.getQuests().size())).orElseThrow();
                report.add("== SHIFT+G cancel on " + chapter.getTitle().getString() + " (" + chapter.getQuests().size() + " quests)");
                report.add("translated before: " + translatedCount(chapter));
                ClientQuestFile.openBookToQuestObject(chapter.id);
                step = 6;
                wait = 40;
            }
            case 6 -> {
                press(mc, GLFW.GLFW_MOD_SHIFT);
                step = 7;
                wait = 60;
            }
            case 7 -> {
                shot(mc, label + "-p4-6-cancel-progress");
                press(mc, GLFW.GLFW_MOD_SHIFT); // stop
                step = 8;
                waited = 0;
                wait = 2;
            }
            case 8 -> {
                if (awaitIdle()) {
                    return;
                }
                shot(mc, label + "-p4-7-cancelled");
                int n = translatedCount(chapter);
                report.add("translated after cancel: " + n + "/" + titledCount(chapter));
                check("cancel left part of the chapter untranslated", n < titledCount(chapter));
                finish(mc);
            }
            default -> throw new IllegalStateException();
        }
    }

    /** True while translations are still running (and the timeout is not reached). */
    private boolean awaitIdle() {
        if (controller.busy() && waited++ < TIMEOUT_TICKS) {
            return true;
        }
        if (waited >= TIMEOUT_TICKS) {
            report.add("TIMEOUT waiting for translation");
        }
        return false;
    }

    private void check(String what, boolean ok) {
        report.add((ok ? "PASS " : "FAIL ") + what);
        LOG.info("[devtest] {} {}", ok ? "PASS" : "FAIL", what);
    }

    /** Quests with a title of their own whose shown title differs from the source text, in any language. */
    private static int translatedCount(Chapter c) {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        QuestTextHook.Langs langs = QuestTextHook.langs(file);
        var tables = QuestTextHook.tables(file.getTranslationManager());
        int n = 0;
        for (Quest q : c.getQuests()) {
            String src = langs == null ? "" : QuestTextHook.sourceString(tables, langs, QuestTextHook.key(q, TranslationKey.TITLE))
                    .orElse("").replaceAll("[&\u00a7][0-9a-fk-or]", "").strip();
            if (!src.isEmpty() && !q.getTitle().getString().strip().equals(src)) {
                n++;
            }
        }
        return n;
    }

    private static int titledCount(Chapter c) {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        QuestTextHook.Langs langs = QuestTextHook.langs(file);
        var tables = QuestTextHook.tables(file.getTranslationManager());
        return langs == null ? 0 : (int) c.getQuests().stream()
                .filter(q -> QuestTextHook.sourceString(tables, langs, QuestTextHook.key(q, TranslationKey.TITLE))
                        .filter(t -> !t.isBlank()).isPresent())
                .count();
    }

    private void writeOverride(Minecraft mc, Quest q) {
        Path f = mc.gameDirectory.toPath().resolve("config/ftbqtranslate/overrides")
                .resolve(QuestTextHook.targetLocale() + ".snbt");
        try {
            Files.createDirectories(f.getParent());
            Files.writeString(f, "{\n\tquest." + QuestObjectBase.getCodeString(q) + ".title: \"" + OVERRIDE_TITLE + "\"\n}\n",
                    StandardCharsets.UTF_8);
            report.add("override written: " + f);
        } catch (IOException e) {
            throw new IllegalStateException(e);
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
        press(mc, 0);
    }

    /** G with modifier bits ({@code GLFW_MOD_*}), the way GLFW reports a real key press. */
    private static void press(Minecraft mc, int mods) {
        long window = mc.getWindow().getWindow();
        int scan = GLFW.glfwGetKeyScancode(GLFW.GLFW_KEY_G);
        mc.keyboardHandler.keyPress(window, GLFW.GLFW_KEY_G, scan, GLFW.GLFW_PRESS, mods);
        mc.keyboardHandler.keyPress(window, GLFW.GLFW_KEY_G, scan, GLFW.GLFW_RELEASE, mods);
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

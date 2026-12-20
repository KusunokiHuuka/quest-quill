package dev.questquill.forge.devtest;

import com.mojang.logging.LogUtils;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import dev.questquill.core.service.Langs;
import dev.questquill.forge.client.Events;
import dev.questquill.forge.client.DownloadConsentScreen;
import dev.questquill.forge.client.QuestTextHook;
import dev.questquill.forge.client.QuestTextHook.Line;
import dev.questquill.forge.client.QuestTextHook.TextField;
import dev.questquill.forge.client.TargetLanguage;
import dev.questquill.forge.client.TranslateController;
import dev.questquill.forge.client.TranslateUi;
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
 * Scripted in-game check, run with {@code -Dquestquill.devtest=true} (see the {@code devtest}
 * run in build.gradle). Opens a flat creative world, then for each test quest: opens it, takes a
 * screenshot, presses G like a player, waits for the translation, screenshots again, presses G
 * again, and writes what the quest book shows to {@code devtest/report.txt}. Then quits.
 *
 * <p>Properties: {@code questquill.devtest.quests} (comma-separated hex ids, default: the
 * first quests with a description), {@code questquill.devtest.count} (default 3),
 * {@code questquill.devtest.label} (report/screenshot prefix),
 * {@code questquill.devtest.script}: {@code quests} (default, the G walk above) or {@code p4}
 * (override file, Ctrl+G, Shift+G on a small chapter, Shift+G again, Shift+G cancel on a big one).
 */
public final class DevTest {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String WORLD = "ftbqt-devtest";
    private static final int TIMEOUT_TICKS = 20 * 600;

    private final TranslateController controller;
    final String label = System.getProperty("questquill.devtest.label", "run");
    private final String script = System.getProperty("questquill.devtest.script", "quests");
    private static final String OVERRIDE_TITLE = "【上書き】テスト用タイトル";
    final List<String> report = new ArrayList<>();
    private List<Quest> quests;
    private int questIndex;
    int step;
    int wait;
    int waited;
    private boolean worldStarted;

    private final TranslateUi ui;

    private DevTest(TranslateUi ui, TranslateController controller) {
        this.ui = ui;
        this.controller = controller;
    }

    public static void install(TranslateUi ui, Object questController) {
        DevTest t = new DevTest(ui, (TranslateController) questController);
        Events.onClientTick(t::tick);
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
                    + ", langs: " + TargetLanguage.langs(QuestTextHook.SOURCE_LOCALE)
                    + ", unsupported: " + QuestTextHook.unsupportedLocale());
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
                if (ui.busy() && waited++ < TIMEOUT_TICKS) {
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
                String src = sourceTitle(q);
                check(QuestObjectBase.getCodeString(q) + " title translated after G", !q.getTitle().getString().strip().equals(src));
                check(QuestObjectBase.getCodeString(q) + " description translated after G", descriptionTranslated(q));
                shot(mc, name + "-1-after-g");
                pressG(mc);
                step = 4;
                wait = 20;
            }
            case 4 -> {
                dump("AFTER 2nd G (state " + QuestTextHook.state(q.id) + ")", q);
                check(QuestObjectBase.getCodeString(q) + " second G shows the source title",
                        q.getTitle().getString().strip().equals(sourceTitle(q)));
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
                check("every quest in the chapter translated (" + n + "/" + titled + ")", n == titled && titled > 0);
                shot(mc, label + "-p4-4-chapter-after");
                press(mc, GLFW.GLFW_MOD_SHIFT); // again: everything cached -> "already translated"
                step = 5;
                wait = 5;
            }
            case 5 -> {
                check("second Shift+G sent nothing", !controller.busy());
                shot(mc, label + "-p4-5-chapter-again");
                // the chapter with the most to translate, to cancel
                chapter = file.getAllChapters().stream()
                        .max(Comparator.comparingInt(this::titledCount)).orElseThrow();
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
    boolean awaitIdle() {
        if (ui.busy() && waited++ < TIMEOUT_TICKS) {
            return true;
        }
        if (waited >= TIMEOUT_TICKS) {
            report.add("TIMEOUT waiting for translation");
        }
        return false;
    }

    void check(String what, boolean ok) {
        report.add((ok ? "PASS " : "FAIL ") + what);
        LOG.info("[devtest] {} {}", ok ? "PASS" : "FAIL", what);
    }

    /** Quests whose every machine-translatable line (title, subtitle, description, tasks) is translated. */
    private int translatedCount(Chapter c) {
        int n = 0;
        for (Quest q : c.getQuests()) {
            List<String> todo = translatable(q);
            if (!todo.isEmpty() && todo.stream().allMatch(l -> cached(l) != null)) {
                n++;
            }
        }
        return n;
    }

    /** Quests with something to machine translate. */
    private int titledCount(Chapter c) {
        return (int) c.getQuests().stream().filter(q -> !translatable(q).isEmpty()).count();
    }

    private static List<String> translatable(Quest q) {
        Langs langs = TargetLanguage.langs(QuestTextHook.SOURCE_LOCALE);
        List<String> raw = new ArrayList<>();
        raw.add(q.getRawTitle());
        raw.add(q.getRawSubtitle());
        raw.addAll(q.getRawDescription());
        q.getTasks().forEach(t -> raw.add(t.getRawTitle()));
        List<Line> lines = langs == null ? null : QuestTextHook.resolve(raw, langs);
        List<String> out = new ArrayList<>();
        if (lines != null) {
            for (Line l : lines) {
                if (l.translatable() && !dev.questquill.core.markup.Markup.plainTextOf(l.source(),
                        dev.questquill.core.markup.TagSyntax.ANGLE).isBlank()) {
                    out.add(l.source());
                }
            }
        }
        return out;
    }

    private String cached(String line) {
        Langs langs = TargetLanguage.langs(QuestTextHook.SOURCE_LOCALE);
        var qt = langs == null ? null : ui.service().translator(langs);
        return qt == null ? null : qt.lineTranslator().cached(line).orElse(null);
    }

    /** The quest's title in the source language, without formatting codes (a key's en_us text). */
    private static String sourceTitle(Quest q) {
        Langs langs = TargetLanguage.langs(QuestTextHook.SOURCE_LOCALE);
        List<Line> lines = langs == null ? null : QuestTextHook.resolve(List.of(q.getRawTitle()), langs);
        String src = lines == null || lines.get(0).source() == null ? q.getRawTitle() : lines.get(0).source();
        return src.replaceAll("[&\u00a7][0-9a-fk-or]", "").strip();
    }

    /** Some description line shows other text than its source. */
    private static boolean descriptionTranslated(Quest q) {
        Langs langs = TargetLanguage.langs(QuestTextHook.SOURCE_LOCALE);
        List<Line> lines = langs == null ? null : QuestTextHook.resolve(q.getRawDescription(), langs);
        List<net.minecraft.network.chat.Component> shown = q.getDescription();
        if (lines == null || shown.size() != lines.size()) {
            return false;
        }
        for (int i = 0; i < lines.size(); i++) {
            String src = lines.get(i).source() == null ? lines.get(i).raw() : lines.get(i).source();
            String plain = src.replaceAll("[&\u00a7][0-9a-fk-or]", "").strip();
            if (!plain.isEmpty() && !shown.get(i).getString().strip().equals(plain)) {
                return true;
            }
        }
        return false;
    }

    private void writeOverride(Minecraft mc, Quest q) {
        Path f = mc.gameDirectory.toPath().resolve("config/questquill/overrides")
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
        String ids = System.getProperty("questquill.devtest.quests", "").strip();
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
        int count = Integer.getInteger("questquill.devtest.count", 3);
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
        for (net.minecraft.network.chat.Component l : q.getDescription()) {
            report.add("  | " + l.getString());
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
    static void press(Minecraft mc, int mods) {
        long window = mc.getWindow().getWindow();
        int scan = GLFW.glfwGetKeyScancode(GLFW.GLFW_KEY_G);
        mc.keyboardHandler.keyPress(window, GLFW.GLFW_KEY_G, scan, GLFW.GLFW_PRESS, mods);
        mc.keyboardHandler.keyPress(window, GLFW.GLFW_KEY_G, scan, GLFW.GLFW_RELEASE, mods);
    }

    static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, name.toLowerCase(Locale.ROOT) + ".png", mc.getMainRenderTarget(),
                msg -> LOG.info("[devtest] {}", msg.getString()));
    }

    private void startWorld(Minecraft mc) {
        if (mc.getLevelSource().levelExists(WORLD)) {
            mc.createWorldOpenFlows().loadLevel(new TitleScreen(), WORLD);
            return;
        }
        LevelSettings settings = new LevelSettings(WORLD, GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                new GameRules(), WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(WORLD, settings, new WorldOptions(1L, false, false),
                reg -> reg.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                        .createWorldDimensions());
    }

    void finish(Minecraft mc) {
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

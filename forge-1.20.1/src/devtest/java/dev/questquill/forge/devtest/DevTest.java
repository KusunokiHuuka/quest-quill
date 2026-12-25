package dev.questquill.forge.devtest;

import com.mojang.logging.LogUtils;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import dev.questquill.core.service.Langs;
import dev.questquill.forge.TranslateConfig;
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
 * {@code questquill.devtest.script}: {@code quests} (default, the G walk above), {@code p4}
 * (override file, Ctrl+G, Shift+G on a small chapter, Shift+G again, Shift+G cancel on a big one),
 * {@code book} (Shift+G for the remaining chapters, see {@link BookScript}),
 * {@code config} (the settings screen, from the title screen; run it with its own
 * {@code devtest.home}: it deletes the saved translations), {@code wrap} (Japanese line breaks)
 * or {@code guide} (a GuideME guide, see {@link GuideScript}).
 * {@code again}: G, Ctrl+G twice, then Ctrl+G with a server that is not there.
 */
public final class DevTest {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String WORLD = "ftbqt-devtest";
    private static final int TIMEOUT_TICKS = 20 * 600;

    final TranslateController controller;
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
    /** A batch group "running" while the settings are saved: applying them stops it. */
    private static final Object PROBE = new Object();

    final TranslateUi ui;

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
        if (script.equals("config")) {
            if (wait > 0) {
                wait--;
                return;
            }
            if ((mc.screen instanceof TitleScreen && mc.getOverlay() == null) || step > 0) {
                runConfig(mc);
            }
            return;
        }
        if (script.equals("wrap")) {
            if (mc.screen instanceof TitleScreen && step == 0) {
                step = 1;
                runWrap(mc);
            }
            return;
        }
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
            if (script.equals("guide")) {
                if (mc.player != null) {
                    GuideScript.run(this, mc);
                }
                return;
            }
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
        if (script.equals("book")) {
            BookScript.run(this, mc);
            return;
        }
        if (script.equals("download")) {
            BookScript.runDownload(this, mc);
            return;
        }
        if (script.equals("update")) {
            runUpdate(mc);
            return;
        }
        if (script.equals("pack")) {
            runPack(mc);
            return;
        }
        if (script.equals("again")) {
            runAgain(mc);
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

    // ---- "again": Ctrl+G gives other translations; a server that is not there is explained ----

    private List<String> textBefore;

    private void runAgain(Minecraft mc) {
        Quest q = quests.get(0);
        switch (step) {
            case 0 -> {
                ClientQuestFile.openBookToQuestObject(q.id);
                step = 1;
                wait = 40;
            }
            case 1 -> {
                press(mc, 0);
                step = 2;
                waited = 0;
                wait = 5;
            }
            case 2, 3, 4 -> {
                if (awaitIdle()) {
                    return;
                }
                List<String> text = new ArrayList<>();
                text.add(q.getTitle().getString());
                q.getDescription().forEach(c -> text.add(c.getString()));
                dump(step == 2 ? "AFTER G" : "AFTER CTRL+G " + (step - 2), q);
                if (step > 2) {
                    check("Ctrl+G " + (step - 2) + " changed the text", !text.equals(textBefore));
                }
                textBefore = text;
                shot(mc, label + "-again-" + (step - 2));
                if (step == 4) {
                    dev.questquill.forge.TranslateConfig.SERVER_URL.set("http://127.0.0.1:9");
                    dev.questquill.forge.TranslateConfig.MODE.set(dev.questquill.forge.TranslateConfig.Mode.EXTERNAL);
                    step = 7; // the changed file is noticed a moment later, which stops what runs
                    wait = 60;
                    return;
                }
                press(mc, GLFW.GLFW_MOD_CONTROL);
                step++;
                waited = 0;
                wait = 5;
            }
            case 7 -> {
                press(mc, GLFW.GLFW_MOD_CONTROL);
                mc.setScreen(null); // the failure must be told outside the book as well
                step = 5;
                waited = 0;
                wait = 5;
            }
            case 5 -> {
                if (awaitIdle()) {
                    return;
                }
                step = 6;
                wait = 10;
            }
            case 6 -> {
                Object error;
                try {
                    var f = TranslateUi.class.getDeclaredField("error");
                    f.setAccessible(true);
                    error = f.get(ui);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                String shown = error == null ? "" : ((net.minecraft.network.chat.Component) error).getString();
                report.add("error shown: " + shown);
                check("the failure is told outside the book", BookScript.toastShown(mc));
                check("the error names the server", shown.contains("http://127.0.0.1:9") && !shown.contains("questquill."));
                shot(mc, label + "-again-3-no-server");
                dev.questquill.forge.TranslateConfig.MODE.set(dev.questquill.forge.TranslateConfig.Mode.MANAGED);
                dev.questquill.forge.TranslateConfig.SERVER_URL.set("http://127.0.0.1:8080");
                finish(mc);
            }
            default -> throw new IllegalStateException();
        }
    }

    // ---- "pack": the pack's own translation has characters the game cannot draw ----

    /** Puts the text into the loaded table of the target language, as if a resource pack had it. */
    @SuppressWarnings("unchecked")
    private static void usePackText(Quest q, String title, String description) {
        try {
            var f = dev.questquill.forge.client.QuestLang.class.getDeclaredField("TABLES");
            f.setAccessible(true);
            var tables = (java.util.Map<String, java.util.concurrent.CompletableFuture<java.util.Map<String, String>>>) f.get(null);
            String locale = QuestTextHook.targetLocale();
            dev.questquill.forge.client.QuestLang.table(locale);
            java.util.Map<String, String> table = new java.util.HashMap<>(tables.get(locale).join());
            table.put(dev.questquill.forge.client.QuestLang.keyOf(q.getRawTitle()), title);
            table.put(q.getRawDescription().stream().map(dev.questquill.forge.client.QuestLang::keyOf)
                    .filter(java.util.Objects::nonNull).findFirst().orElseThrow(), description);
            tables.put(locale, java.util.concurrent.CompletableFuture.completedFuture(table));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A quest with a title and a description, and zero width spaces in the pack's translation of both. */
    private void runPack(Minecraft mc) {
        Quest q = quests.get(1); // the first one may have an override left by p4
        switch (step) {
            case 0 -> {
                usePackText(q, "クラ\u200B\u200Bフトの説明", "Extended Crafting: E\u200B\u200Bxpanded Reforked を使用\u2060します。");
                QuestTextHook.setState(q.id, dev.questquill.core.display.DisplayState.DEFAULT);
                q.clearCachedData();
                ClientQuestFile.openBookToQuestObject(q.id);
                step = 1;
                wait = 40;
            }
            case 1 -> {
                dump("PACK", q);
                shot(mc, label + "-pack-0");
                check("the pack's title without zero width spaces", "クラフトの説明".equals(q.getTitle().getString()));
                check("the pack's description without zero width spaces",
                        q.getDescription().stream().map(net.minecraft.network.chat.Component::getString).anyMatch("Extended Crafting: Expanded Reforked を使用します。"::equals));
                QuestTextHook.setState(q.id, dev.questquill.core.display.DisplayState.ORIGINAL);
                q.clearCachedData();
                ClientQuestFile.openBookToQuestObject(q.id);
                step = 2;
                wait = 20;
            }
            case 2 -> {
                dump("ORIGINAL (state " + QuestTextHook.state(q.id) + ")", q);
                shot(mc, label + "-pack-1-original");
                check("the original is not the pack's text", !q.getTitle().getString().contains("クラフトの説明")
                        && q.getDescription().stream().map(net.minecraft.network.chat.Component::getString).noneMatch(l -> l.contains("Reforked")));
                finish(mc);
            }
            default -> throw new IllegalStateException();
        }
    }

    // ---- "update": a newer version is out (run with -Pupdate_json_url=<a test file with one>) ----

    private void runUpdate(Minecraft mc) {
        switch (step) {
            case 0 -> {
                TranslateConfig.UPDATE_NOTICE.set(false);
                step = 1;
                wait = 160;
            }
            case 1 -> {
                var mod = net.minecraftforge.fml.ModList.get().getModContainerById("questquill").orElseThrow().getModInfo();
                report.add("loader's answer: " + net.minecraftforge.fml.VersionChecker.getResult(mod));
                check("nothing said while the setting is off", updateMessages(mc).isEmpty());
                TranslateConfig.UPDATE_NOTICE.set(true);
                step = 2;
                wait = 160;
            }
            case 2 -> {
                List<net.minecraft.network.chat.Component> said = updateMessages(mc);
                said.forEach(c -> report.add("  " + c.getString() + " -> " + c.getSiblings().get(c.getSiblings().size() - 1).getStyle().getClickEvent()));
                check("said once", said.size() == 1);
                shot(mc, label + "-update");
                step = 3;
                wait = 20;
            }
            default -> finish(mc);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<net.minecraft.network.chat.Component> updateMessages(Minecraft mc) {
        try {
            var f = net.minecraft.client.gui.components.ChatComponent.class.getDeclaredField("allMessages");
            f.setAccessible(true);
            return ((List<net.minecraft.client.GuiMessage>) f.get(mc.gui.getChat())).stream()
                    .map(net.minecraft.client.GuiMessage::content)
                    .filter(c -> c.getString().startsWith("[Quest Quill] Version ")).toList();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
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
                check("second Shift+G offers the other chapters", mc.screen instanceof net.minecraft.client.gui.screens.ConfirmScreen);
                shot(mc, label + "-p4-5-chapter-again");
                mc.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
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

    // ---- config screen script: the settings screen, its sections and the language list ----

    private void runConfig(Minecraft mc) {
        switch (step) {
            case 0 -> {
                var mod = net.minecraftforge.fml.ModList.get().getModContainerById("questquill").orElseThrow();
                mc.setScreen(mod.getCustomExtension(net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory.class)
                        .orElseThrow().screenFunction().apply(mc, mc.screen));
                report.add("game language: " + mc.options.languageCode + ", model: " + TranslateConfig.MODEL.get());
                step = 1;
                wait = 10;
            }
            case 1 -> {
                shot(mc, label + "-config-0-top");
                check("translation section", press(mc, "翻訳..."));
                step = 2;
                wait = 10;
            }
            case 2 -> {
                shot(mc, label + "-config-1-translation");
                check("language button", press(mc, "自動:"));
                step = 3;
                wait = 10;
            }
            case 3 -> {
                shot(mc, label + "-config-2-languages");
                report.add("language screen: " + mc.screen.getClass().getSimpleName());
                check("language list", mc.screen.getClass().getSimpleName().equals("LanguagePickScreen"));
                mc.screen.onClose();
                step = 4;
                wait = 10;
            }
            case 4 -> {
                mc.screen.onClose(); // back to the first screen
                step = 5;
                wait = 10;
            }
            case 5 -> {
                check("engine section", press(mc, "翻訳エンジン..."));
                step = 6;
                wait = 10;
            }
            case 6 -> {
                shot(mc, label + "-config-3-engine");
                check("model size cycles", press(mc, "2B"));
                shot(mc, label + "-config-4-model-8b");
                check("not saved while the section is open", "2b".equals(TranslateConfig.MODEL.get()));
                // a number out of range is not kept, one in range is
                var idle = findBox(mc.screen, "5");
                check("idle minutes box", idle != null);
                if (idle != null) {
                    idle.setValue("0");
                    idle.setValue("7");
                }
                ui.startBatch(PROBE);
                mc.screen.onClose(); // saves
                check("model saved as 8b", "8b".equals(TranslateConfig.MODEL.get()));
                check("idle minutes saved as 7", TranslateConfig.IDLE_MINUTES.get() == 7);
                check("new settings applied at once", !ui.batchRunning(PROBE));
                step = 7;
                wait = 5;
            }
            case 7 -> {
                check("engine section again", press(mc, "翻訳エンジン..."));
                step = 8;
                wait = 10;
            }
            case 8 -> {
                press(mc, "8B"); // the list wraps: 8b -> 0.8b -> 2b
                press(mc, "0.8B");
                var idle = findBox(mc.screen, "7");
                if (idle != null) {
                    idle.setValue("x"); // not a number: not kept
                }
                mc.screen.onClose();
                step = 9;
                wait = 5;
            }
            case 9 -> {
                check("model back to 2b", "2b".equals(TranslateConfig.MODEL.get()));
                check("a bad number is not saved", TranslateConfig.IDLE_MINUTES.get() == 7);
                TranslateConfig.IDLE_MINUTES.set(5);
                TranslateConfig.SPEC.save();
                shot(mc, label + "-config-5-top-again");
                check("delete-translations button", press(mc, "すべて削除"));
                step = 10;
                wait = 10;
            }
            case 10 -> {
                shot(mc, label + "-config-6-confirm");
                check("confirm screen", mc.screen instanceof net.minecraft.client.gui.screens.ConfirmScreen);
                check("delete confirmed", press(mc, "削除"));
                step = 11;
                waited = 0;
                wait = 10;
            }
            case 11 -> {
                var done = findButton(mc.screen, "削除しました");
                if (done == null && waited++ < 200) {
                    return; // still deleting
                }
                shot(mc, label + "-config-7-deleted");
                report.add("button after delete: " + (done == null ? null : done.getMessage().getString()));
                check("delete reports how many", done != null);
                Path cache = Path.of(System.getenv("QUESTQUILL_HOME"), "cache", "translations.jsonl");
                try {
                    check("cache file empty", !Files.exists(cache) || Files.size(cache) == 0);
                } catch (IOException e) {
                    check("cache file readable", false);
                }
                mc.screen.onClose();
                step = 12;
                wait = 5;
            }
            default -> finish(mc);
        }
    }

    /** Presses the first button on the screen whose text contains {@code text}. */
    private static boolean press(Minecraft mc, String text) {
        var b = findButton(mc.screen, text);
        if (b == null) {
            LOG.warn("[devtest] no button with {}", text);
            return false;
        }
        b.onPress();
        return true;
    }

    private static net.minecraft.client.gui.components.AbstractButton findButton(
            net.minecraft.client.gui.components.events.ContainerEventHandler parent, String text) {
        for (var child : parent.children()) {
            if (child instanceof net.minecraft.client.gui.components.AbstractButton b && b.getMessage().getString().contains(text)) {
                return b;
            }
            if (child instanceof net.minecraft.client.gui.components.events.ContainerEventHandler c) {
                var found = findButton(c, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The first text box on the screen holding {@code value}. */
    private static net.minecraft.client.gui.components.EditBox findBox(
            net.minecraft.client.gui.components.events.ContainerEventHandler parent, String value) {
        for (var child : parent.children()) {
            if (child instanceof net.minecraft.client.gui.components.EditBox b && b.getValue().equals(value)) {
                return b;
            }
            if (child instanceof net.minecraft.client.gui.components.events.ContainerEventHandler c) {
                var found = findBox(c, value);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // ---- wrap script: Japanese text with English names through the game's own Font.split ----

    private void runWrap(Minecraft mc) {
        String text = "鉄の原石を精錬すると Iron Ingot が手に入ります。かまどの隣に Creosote Coated Charcoal Block を置いて、"
                + "「Modern Industrialization」の機械に燃料を入れてください。";
        boolean nameKept = true;
        boolean kinsoku = true;
        for (int width = 60; width <= 300; width += 7) {
            List<String> lines = new java.util.ArrayList<>();
            for (net.minecraft.network.chat.FormattedText line : mc.font.getSplitter()
                    .splitLines(net.minecraft.network.chat.Component.literal(text), width, net.minecraft.network.chat.Style.EMPTY)) {
                lines.add(line.getString());
            }
            if (width % 49 == 4) {
                report.add(width + ": " + lines);
            }
            // a name split only when it is wider than the line
            boolean longFits = width >= mc.font.width("「Modern Industrialization」の");
            boolean shortFits = width >= mc.font.width("Iron Ingot が");
            for (String l : lines) {
                boolean kept = !(shortFits && (l.endsWith("Iron") || l.startsWith("Ingot")))
                        && !(longFits && (l.endsWith("Modern") || l.startsWith("Industrialization")));
                // narrower than "Industrialization」" there is nowhere else to break
                boolean rule = width < mc.font.width("Industrialization」") || !(l.startsWith("。") || l.startsWith("、") || l.startsWith("」") || l.endsWith("「"));
                if (!kept || !rule) {
                    report.add("  bad @" + width + ": [" + l + "] in " + lines);
                }
                nameKept &= kept;
                kinsoku &= rule;
            }
        }
        check("names stay on one line", nameKept);
        check("no 。、」 at a line start, no 「 at a line end", kinsoku);
        String english = "Place a Furnace next to your base and feed it coal or charcoal. Smelting raw iron gives you an Iron Ingot.";
        List<String> en = new java.util.ArrayList<>();
        mc.font.getSplitter().splitLines(net.minecraft.network.chat.Component.literal(english), 120,
                net.minecraft.network.chat.Style.EMPTY).forEach(l -> en.add(l.getString()));
        report.add("english @120: " + en);
        check("english breaks at spaces only", en.stream().allMatch(l -> !l.startsWith(" ")
                && english.contains(l)) && String.join(" ", en).equals(english));
        finish(mc);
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

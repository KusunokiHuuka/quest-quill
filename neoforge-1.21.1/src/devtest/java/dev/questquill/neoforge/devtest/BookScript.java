package dev.questquill.neoforge.devtest;

import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.questquill.neoforge.TranslateConfig;
import dev.questquill.neoforge.client.DownloadConsentScreen;
import dev.questquill.neoforge.client.QuestTextHook;
import dev.questquill.neoforge.client.TranslateController;
import dev.questquill.neoforge.client.TranslateUi;
import dev.questquill.core.service.Langs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The {@code book} devtest script: Shift+G on a chapter that is done offers the remaining ones;
 * they go on while a quest is read (without scrolling it back) and while the book is closed (the
 * progress is on the game screen), Shift+G stops them, another model keeps the text shown, and the
 * end is told outside the book. Edit mode in the middle of a batch stops
 * it, and turning the mod off stops the engine.
 */
final class BookScript {
    private static Chapter chapter;
    private static Quest longest;
    private static String title;
    private static List<Chapter> lastTwo;

    private BookScript() {
    }

    static void run(DevTest t, Minecraft mc) {
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        Object book = field(TranslateController.class, "BOOK", null);
        switch (t.step) {
            case 0 -> {
                chapter = file.getVisibleChapters(file.selfTeamData).stream()
                        .filter(c -> c.getQuests().size() >= 3)
                        .min(Comparator.comparingInt(c -> c.getQuests().size())).orElseThrow();
                longest = chapter.getQuests().stream()
                        .max(Comparator.comparingInt(q -> q.getRawDescription().size())).orElseThrow();
                ClientQuestFile.openBookToQuestObject(chapter.id);
                next(t, 40);
            }
            case 1 -> {
                DevTest.press(mc, GLFW.GLFW_MOD_SHIFT);
                next(t, 5);
            }
            case 2 -> {
                if (!t.awaitIdle()) {
                    next(t, 10);
                }
            }
            case 3 -> {
                int left = left(t, chapter).size();
                long t0 = System.nanoTime();
                DevTest.press(mc, GLFW.GLFW_MOD_SHIFT);
                t.report.add("chapters left: " + left + ", offered after " + (System.nanoTime() - t0) / 1_000_000 + " ms");
                t.check("Shift+G on a chapter that is done asks", mc.screen instanceof ConfirmScreen);
                next(t, 40);
            }
            case 4 -> {
                DevTest.shot(mc, t.label + "-book-0-ask");
                mc.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
                t.check("cancel goes back to the book and sends nothing",
                        !(mc.screen instanceof ConfirmScreen) && mc.screen != null && !t.ui.busy() && !t.ui.batchRunning(book));
                DevTest.press(mc, GLFW.GLFW_MOD_SHIFT);
                ((Button) mc.screen.children().stream().filter(c -> c instanceof Button).findFirst().orElseThrow()).onPress();
                t.check("accepting starts", t.ui.batchRunning(book));
                next(t, 60);
            }
            case 5 -> {
                t.report.add("in the book: " + lines(t, true));
                DevTest.shot(mc, t.label + "-book-1-running");
                ClientQuestFile.openBookToQuestObject(longest.id);
                next(t, 30);
            }
            case 6 -> {
                file.getQuestScreen().orElseThrow().viewQuestPanel.setScrollY(7);
                next(t, 100);
            }
            case 7 -> {
                t.check("still running", t.ui.batchRunning(book));
                double y = file.getQuestScreen().orElseThrow().viewQuestPanel.getScrollY();
                t.check("the quest being read stays where it is (" + y + ")", y == 7);
                mc.setScreen(null);
                next(t, 40);
            }
            case 8 -> {
                t.report.add("outside the book: " + lines(t, false));
                t.check("progress outside the book", !lines(t, false).isEmpty());
                DevTest.shot(mc, t.label + "-book-2-outside");
                TranslateConfig.SHOW_PROGRESS.set(false);
                TranslateConfig.SPEC.save();
                next(t, 60);
            }
            case 9 -> {
                DevTest.shot(mc, t.label + "-book-3-outside-off");
                t.check("turning the progress off does not stop it", t.ui.batchRunning(book));
                TranslateConfig.SHOW_PROGRESS.set(true);
                TranslateConfig.SPEC.save();
                next(t, 40);
            }
            case 10 -> {
                ClientQuestFile.openBookToQuestObject(chapter.id);
                next(t, 20);
            }
            case 11 -> {
                t.check("still running before the stop", t.ui.batchRunning(book));
                DevTest.press(mc, GLFW.GLFW_MOD_SHIFT);
                t.check("Shift+G stops it", !t.ui.batchRunning(book));
                next(t, 5);
            }
            case 12 -> {
                if (t.awaitIdle()) {
                    return;
                }
                DevTest.shot(mc, t.label + "-book-4-stopped");
                t.report.add("chapters left after the stop: " + left(t, chapter).size());
                title = text(longest);
                TranslateConfig.MODEL.set("8b");
                TranslateConfig.SPEC.save();
                next(t, 60);
            }
            case 13 -> {
                DevTest.shot(mc, t.label + "-book-5-other-model");
                t.check("another model keeps the translation shown",
                        title.equals(text(longest)));
                t.check("another model has the chapter to do", left(t, chapter).contains(chapter));
                TranslateConfig.MODEL.set("2b");
                TranslateConfig.SPEC.save();
                next(t, 60);
            }
            case 14 -> {
                t.check("the first model has nothing to do", !left(t, chapter).contains(chapter));
                lastTwo = left(t, chapter).stream().sorted(Comparator.comparingInt(c -> c.getQuests().size())).limit(2).toList();
                call(t.controller, "translateChapters", lastTwo.stream().map(c -> c.id).toList());
                t.check("two chapters started", t.ui.batchRunning(book));
                mc.setScreen(null);
                next(t, 5);
            }
            case 15 -> {
                if (!t.ui.batchRunning(book) || t.waited++ > 20 * 300) {
                    next(t, 10);
                }
            }
            case 16 -> {
                t.report.add("notice: " + ((Component) field(TranslateUi.class, "notice", t.ui)).getString());
                t.check("both chapters are done", left(t, chapter).stream().noneMatch(lastTwo::contains));
                t.check("the end is told outside the book", toastShown(mc));
                DevTest.shot(mc, t.label + "-book-6-finished");
                // edit mode in the middle: the chapters not reached must not count as translated
                lastTwo = left(t, chapter).stream().sorted(Comparator.comparingInt(c -> c.getQuests().size())).limit(2).toList();
                call(t.controller, "translateChapters", lastTwo.stream().map(c -> c.id).toList());
                editMode(mc, true);
                t.check("two more chapters started, then edit mode", t.ui.batchRunning(book) && file.canEdit());
                t.waited = 0;
                next(t, 5);
            }
            case 17 -> {
                if (!t.ui.batchRunning(book) || t.waited++ > 20 * 300) {
                    next(t, 10);
                }
            }
            case 18 -> {
                editMode(mc, false);
                String notice = ((Component) field(TranslateUi.class, "notice", t.ui)).getString();
                t.report.add("notice: " + notice);
                t.check("edit mode stops the batch and says so",
                        notice.equals(Component.translatable("questquill.msg.book_cancelled").getString()));
                t.check("the second chapter was not translated", left(t, chapter).contains(lastTwo.get(1)));
                t.check("the engine is there", t.ui.service().managed() != null);
                TranslateConfig.ENABLED.set(false);
                TranslateConfig.SPEC.save();
                next(t, 60);
            }
            case 19 -> {
                t.check("turning the mod off stops the engine", t.ui.service().managed() == null);
                TranslateConfig.ENABLED.set(true);
                TranslateConfig.SPEC.save();
                next(t, 40);
            }
            case 20 -> t.finish(mc);
            default -> throw new IllegalStateException();
        }
    }

    /** {@code setPlayerEditMode}, called {@code setCanEdit} in the older FTB Quests versions. */
    private static void editMode(Minecraft mc, boolean on) {
        Object team = ClientQuestFile.INSTANCE.selfTeamData;
        try {
            for (Method m : team.getClass().getMethods()) {
                if (m.getName().equals("setPlayerEditMode") || m.getName().equals("setCanEdit")) {
                    m.invoke(team, mc.player, on);
                    return;
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("no way to set edit mode");
    }

    /** Without the styles: a rainbow colour changes by itself. */
    private static String text(Quest q) {
        return q.getTitle().getString() + q.getRawDescription();
    }

    static boolean toastShown(Minecraft mc) {
        return mc.getToasts().getToast(SystemToast.class, field(TranslateUi.class, "TOAST", null)) != null;
    }

    private static final Set<String> SEEN = new LinkedHashSet<>();

    /** The {@code download} script, with a {@code devtest.home} without the engine: G, then the book is closed. */
    static void runDownload(DevTest t, Minecraft mc) {
        switch (t.step) {
            case 0 -> {
                ClientQuestFile.openBookToQuestObject(ClientQuestFile.INSTANCE.getVisibleChapters(
                        ClientQuestFile.INSTANCE.selfTeamData).stream().flatMap(c -> c.getQuests().stream())
                        .filter(q -> q.getRawDescription().size() > 2).findFirst().orElseThrow().id);
                next(t, 40);
            }
            case 1 -> {
                DevTest.press(mc, 0);
                next(t, 20);
            }
            case 2 -> {
                t.check("asks before downloading", mc.screen instanceof DownloadConsentScreen);
                ((Button) mc.screen.children().stream().filter(c -> c instanceof Button).findFirst().orElseThrow()).onPress();
                mc.setScreen(null);
                next(t, 1);
            }
            case 3 -> {
                for (String l : lines(t, false)) {
                    if (SEEN.add(l.replaceAll("[0-9.]+ ?[KMG]?B?", "#")) || t.waited % 40 == 0) {
                        t.report.add("  " + l);
                        DevTest.shot(mc, t.label + "-download-" + t.report.size());
                    }
                }
                if (toastShown(mc) || t.waited++ > 20 * 240) {
                    next(t, 15);
                }
            }
            case 4 -> {
                t.check("progress of the download outside the book", !SEEN.isEmpty());
                t.check("told when the engine is ready", toastShown(mc));
                DevTest.shot(mc, t.label + "-download-ready");
                next(t, 10);
            }
            default -> t.finish(mc);
        }
    }

    private static void next(DevTest t, int wait) {
        t.step++;
        t.wait = wait;
        t.waited = 0;
    }

    @SuppressWarnings("unchecked")
    private static List<Chapter> left(DevTest t, Chapter from) {
        Langs langs = QuestTextHook.activeLangs(from);
        return (List<Chapter>) call(null, "chaptersLeft", from, langs, t.ui.service().translator(langs));
    }

    @SuppressWarnings("unchecked")
    private static List<String> lines(DevTest t, boolean keyStops) {
        try {
            Method m = TranslateUi.class.getDeclaredMethod("progressLines", boolean.class);
            m.setAccessible(true);
            return ((List<Component>) m.invoke(t.ui, keyStops)).stream().map(Component::getString).toList();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object call(TranslateController c, String name, Object... args) {
        try {
            for (Method m : TranslateController.class.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    return m.invoke(c, args);
                }
            }
            throw new IllegalStateException(name);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object field(Class<?> type, String name, Object of) {
        try {
            Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(of);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}

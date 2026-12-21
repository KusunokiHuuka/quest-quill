package dev.questquill.forge.devtest;

import dev.questquill.forge.client.DownloadConsentScreen;
import guideme.PageAnchor;
import guideme.compiler.ParsedGuidePage;
import guideme.internal.GuideRegistry;
import guideme.internal.MutableGuide;
import guideme.internal.screen.GuideScreen;
import guideme.libs.mdast.MdAstVisitor;
import guideme.libs.mdast.mdx.model.MdxJsxTextElement;
import guideme.libs.mdast.model.MdAstNode;
import guideme.navigation.NavigationNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * The {@code guide} devtest script: opens a GuideME guide, presses G on its start page, checks
 * the page and its navigation title came back translated with the inline elements intact, presses
 * G again (original), then Shift+G for the whole guide and looks at another page.
 */
final class GuideScript {
    private static MutableGuide guide;
    private static ResourceLocation start;
    private static String originalText;
    private static int originalItemLinks;
    private static String originalTitle;
    private static boolean cachedChecked;

    private GuideScript() {
    }

    static void run(DevTest t, Minecraft mc) {
        switch (t.step) {
            case 0 -> {
                ResourceLocation id = ResourceLocation.tryParse(System.getProperty("questquill.devtest.guide", "questquill:devtest"));
                guide = GuideRegistry.getById(id);
                if (guide == null) {
                    t.report.add("FAILED: no guide " + id + "; guides: " + GuideRegistry.getAll().stream().map(MutableGuide::getId).toList());
                    t.finish(mc);
                    return;
                }
                start = guide.getStartPage();
                mc.setScreen(GuideScreen.openNew(guide, PageAnchor.page(start)));
                t.step = 1;
                t.wait = 40;
            }
            case 1 -> {
                if (!cachedChecked && hasCjk(navTitle(start))) {
                    // translated in an earlier run and shown from the cache: G first goes back to the original
                    cachedChecked = true;
                    t.report.add("start page shown translated from the cache: " + navTitle(start));
                    t.check("cached translation shown without a key press", hasCjk(text(start)));
                    DevTest.press(mc, 0);
                    t.wait = 20;
                    return;
                }
                cachedChecked = true;
                originalText = text(start);
                originalItemLinks = itemLinks(start);
                originalTitle = navTitle(start);
                t.report.add("guide: " + guide.getId() + ", start page: " + start + ", game language: " + mc.options.languageCode);
                dump(t, "BEFORE");
                DevTest.shot(mc, t.label + "-guide-0-before");
                DevTest.press(mc, 0);
                t.step = 2;
                t.waited = 0;
                t.wait = 10;
            }
            case 2 -> {
                if (consent(t, mc) || t.awaitIdle()) {
                    return;
                }
                t.step = 3;
                t.wait = 20;
            }
            case 3 -> {
                dump(t, "AFTER G");
                DevTest.shot(mc, t.label + "-guide-1-after-g");
                String now = text(start);
                t.check("page text translated", !now.equals(originalText) && hasCjk(now));
                t.check("item links kept (" + originalItemLinks + ")", itemLinks(start) == originalItemLinks);
                t.check("navigation title translated", hasCjk(navTitle(start)));
                t.report.add("AST: " + json(start));
                DevTest.press(mc, 0);
                t.step = 4;
                t.wait = 20;
            }
            case 4 -> {
                dump(t, "AFTER 2nd G");
                DevTest.shot(mc, t.label + "-guide-2-after-2nd-g");
                t.check("second G shows the original", text(start).equals(originalText));
                String page = System.getProperty("questquill.devtest.page");
                if (page != null && mc.screen instanceof GuideScreen gs) {
                    // a big guide: one more page instead of the whole guide
                    gs.navigateTo(ResourceLocation.tryParse(page));
                    t.step = 10;
                    t.wait = 30;
                    return;
                }
                DevTest.press(mc, GLFW.GLFW_MOD_SHIFT);
                t.step = 5;
                t.waited = 0;
                t.wait = 10;
            }
            case 5 -> {
                if (consent(t, mc) || t.awaitIdle()) {
                    return;
                }
                t.step = 6;
                t.wait = 20;
            }
            case 6 -> {
                int translated = 0;
                int total = 0;
                for (ParsedGuidePage p : guide.getPages()) {
                    total++;
                    if (hasCjk(guide.getParsedPage(p.getId()).getAstRoot().toText())) {
                        translated++;
                    }
                }
                t.report.add("pages translated after Shift+G: " + translated + "/" + total);
                t.check("Shift+G translated every page", translated == total);
                List<String> titles = new ArrayList<>();
                collectTitles(guide.getNavigationTree().getRootNodes(), titles);
                t.report.add("navigation: " + titles);
                t.check("every navigation title translated", titles.stream().allMatch(GuideScript::hasCjk));
                dump(t, "START PAGE AFTER Shift+G");
                DevTest.shot(mc, t.label + "-guide-3-after-shift-g");
                if (mc.screen instanceof GuideScreen gs) {
                    ResourceLocation other = guide.getPages().stream().map(ParsedGuidePage::getId)
                            .filter(id -> !id.equals(start)).findFirst().orElse(start);
                    gs.navigateTo(other);
                    t.report.add("navigated to " + other);
                }
                t.step = 7;
                t.wait = 30;
            }
            case 7 -> {
                if (mc.screen instanceof GuideScreen gs) {
                    t.report.add("== PAGE " + gs.getCurrentPageId());
                    t.report.add(text(gs.getCurrentPageId()));
                }
                DevTest.shot(mc, t.label + "-guide-4-other-page");
                t.finish(mc);
            }
            case 10 -> {
                ResourceLocation page = ((GuideScreen) mc.screen).getCurrentPageId();
                t.report.add("== PAGE " + page + " BEFORE");
                t.report.add(text(page));
                DevTest.shot(mc, t.label + "-guide-5-page-before");
                DevTest.press(mc, 0);
                t.step = 11;
                t.waited = 0;
                t.wait = 10;
            }
            case 11 -> {
                if (consent(t, mc) || t.awaitIdle()) {
                    return;
                }
                t.step = 12;
                t.wait = 20;
            }
            case 12 -> {
                ResourceLocation page = ((GuideScreen) mc.screen).getCurrentPageId();
                t.report.add("== PAGE " + page + " AFTER G, title: " + navTitle(page));
                t.report.add(text(page));
                t.check("page translated", hasCjk(text(page)));
                DevTest.shot(mc, t.label + "-guide-6-page-after");
                t.finish(mc);
            }
            default -> t.finish(mc);
        }
    }

    private static String json(ResourceLocation page) {
        java.io.StringWriter w = new java.io.StringWriter();
        try {
            guide.getParsedPage(page).getAstRoot().toJson(new com.google.gson.stream.JsonWriter(w));
        } catch (java.io.IOException e) {
            return e.toString();
        }
        String s = w.toString().replaceAll(",\"position\":\\{[^}]*\\{[^}]*\\}[^}]*\\{[^}]*\\}\\}", "");
        return s.length() > 4000 ? s.substring(0, 4000) + "..." : s;
    }

    private static boolean consent(DevTest t, Minecraft mc) {
        if (mc.screen instanceof DownloadConsentScreen consent) {
            Button accept = consent.children().stream()
                    .filter(c -> c instanceof Button).map(c -> (Button) c).findFirst().orElseThrow();
            t.report.add("consent screen shown; accepting");
            accept.onPress();
            t.wait = 10;
            return true;
        }
        return false;
    }

    private static void dump(DevTest t, String what) {
        t.report.add("== " + what);
        t.report.add("title: " + navTitle(start));
        t.report.add(text(start));
    }

    private static String text(ResourceLocation page) {
        ParsedGuidePage p = guide.getParsedPage(page);
        return p == null ? "(none)" : p.getAstRoot().toText();
    }

    private static String navTitle(ResourceLocation page) {
        NavigationNode n = guide.getNavigationTree().getNodeById(page);
        return n == null ? "(none)" : n.title();
    }

    private static int itemLinks(ResourceLocation page) {
        ParsedGuidePage p = guide.getParsedPage(page);
        int[] n = {0};
        p.getAstRoot().visit(new MdAstVisitor() {
            @Override
            public Result beforeNode(MdAstNode node) {
                if (node instanceof MdxJsxTextElement e && "ItemLink".equals(e.name())) {
                    n[0]++;
                }
                return Result.CONTINUE;
            }
        });
        return n[0];
    }

    private static void collectTitles(List<NavigationNode> nodes, List<String> out) {
        for (NavigationNode n : nodes) {
            out.add(n.title());
            collectTitles(n.children(), out);
        }
    }

    private static boolean hasCjk(String s) {
        return s.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN
                || Character.UnicodeScript.of(c) == Character.UnicodeScript.HIRAGANA
                || Character.UnicodeScript.of(c) == Character.UnicodeScript.KATAKANA);
    }
}

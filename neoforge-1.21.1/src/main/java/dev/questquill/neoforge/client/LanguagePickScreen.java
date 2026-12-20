package dev.questquill.neoforge.client;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.navigation.CommonInputs;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Picks the language to translate quests into, like the game's language screen: "auto" (the
 * game language) first, then every Minecraft language PLaMo 3 Translate supports, by name.
 */
final class LanguagePickScreen extends Screen {
    private final Screen parent;
    private final String current;
    private final Consumer<String> onPick;
    private final HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this);
    private Choices list;

    LanguagePickScreen(Screen parent, String current, Consumer<String> onPick) {
        super(Component.translatable("questquill.configuration.targetLanguage"));
        this.parent = parent;
        this.current = current == null || current.isBlank() ? QuillConfigScreen.AUTO : current.strip().toLowerCase(Locale.ROOT);
        this.onPick = onPick;
    }

    @Override
    protected void init() {
        layout.addTitleHeader(title, font);
        list = layout.addToContents(new Choices(minecraft));
        LinearLayout footer = layout.addToFooter(LinearLayout.horizontal().spacing(8));
        footer.addChild(Button.builder(CommonComponents.GUI_DONE, b -> done()).build());
        footer.addChild(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose()).build());
        layout.visitWidgets(this::addRenderableWidget);
        repositionElements();
    }

    @Override
    protected void repositionElements() {
        layout.arrangeElements();
        if (list != null) {
            list.updateSize(width, layout);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    private void done() {
        Choices.Entry e = list.getSelected();
        if (e != null) {
            onPick.accept(e.code);
        }
        onClose();
    }

    private final class Choices extends ObjectSelectionList<Choices.Entry> {
        Choices(Minecraft mc) {
            super(mc, LanguagePickScreen.this.width, LanguagePickScreen.this.layout.getContentHeight(),
                    LanguagePickScreen.this.layout.getHeaderHeight(), 18);
            add(QuillConfigScreen.AUTO, QuillConfigScreen.languageLabel(QuillConfigScreen.AUTO));
            for (String code : QuillConfigScreen.supportedLocales()) {
                add(code, QuillConfigScreen.localeName(code));
            }
            if (getSelected() == null) {
                // a locale typed into the file that the list does not have
                add(current, Component.literal(current));
            }
            centerScrollOn(getSelected());
        }

        private void add(String code, Component label) {
            Entry e = new Entry(code, label);
            addEntry(e);
            if (code.equals(current)) {
                setSelected(e);
            }
        }

        @Override
        public int getRowWidth() {
            return super.getRowWidth() + 50;
        }

        final class Entry extends ObjectSelectionList.Entry<Entry> {
            final String code;
            private final Component label;
            private long lastClick;

            Entry(String code, Component label) {
                this.code = code;
                this.label = label;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                               boolean hovered, float partialTick) {
                g.drawCenteredString(font, label, Choices.this.width / 2, top + height / 2 - 9 / 2, -1);
            }

            @Override
            public boolean keyPressed(int key, int scan, int mods) {
                if (CommonInputs.selected(key)) {
                    setSelected(this);
                    done();
                    return true;
                }
                return super.keyPressed(key, scan, mods);
            }

            @Override
            public boolean mouseClicked(double x, double y, int button) {
                setSelected(this);
                if (Util.getMillis() - lastClick < 250L) {
                    done(); // double click
                }
                lastClick = Util.getMillis();
                return super.mouseClicked(x, y, button);
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", label);
            }
        }
    }
}

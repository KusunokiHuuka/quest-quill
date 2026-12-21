package dev.questquill.forge.client;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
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
    private Choices list;

    LanguagePickScreen(Screen parent, String current, Consumer<String> onPick) {
        super(Component.translatable("questquill.configuration.targetLanguage"));
        this.parent = parent;
        this.current = current == null || current.isBlank() ? QuillConfigScreen.AUTO : current.strip().toLowerCase(Locale.ROOT);
        this.onPick = onPick;
    }

    @Override
    protected void init() {
        list = new Choices();
        addWidget(list);
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> done())
                .bounds(width / 2 - 155, height - 27, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(width / 2 + 5, height - 27, 150, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        list.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 15, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        // Enter picks the selected language, unless a button (Cancel) has the focus
        if (CommonInputs.selected(key) && (getFocused() == null || getFocused() == list) && list.getSelected() != null) {
            done();
            return true;
        }
        return super.keyPressed(key, scan, mods);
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
        Choices() {
            super(LanguagePickScreen.this.minecraft, LanguagePickScreen.this.width, LanguagePickScreen.this.height,
                    32, LanguagePickScreen.this.height - 32, 18);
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

        @Override
        protected int getScrollbarPosition() {
            return super.getScrollbarPosition() + 20;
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
                g.drawCenteredString(font, label, Choices.this.width / 2, top + 1, 0xFFFFFF);
            }

            @Override
            public boolean mouseClicked(double x, double y, int button) {
                if (button != 0) {
                    return false;
                }
                setSelected(this);
                if (Util.getMillis() - lastClick < 250L) {
                    done(); // double click
                }
                lastClick = Util.getMillis();
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", label);
            }
        }
    }
}

package dev.ftbqtranslate.neoforge.client;

import dev.ftbqtranslate.core.runtime.ModelCatalog;
import dev.ftbqtranslate.core.runtime.RuntimeCatalog;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineLabel;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Asked once per computer before the first download: what is downloaded, how big, where to, and
 * under which license. Nothing is downloaded until the player agrees.
 */
public final class DownloadConsentScreen extends Screen {
    private final Screen previous;
    private final Runnable onAccept;
    private final Component body;
    private MultiLineLabel label = MultiLineLabel.EMPTY;

    public DownloadConsentScreen(Screen previous, String modelSize, long bytes, Path home, Runnable onAccept) {
        super(Component.translatable("ftbqtranslate.consent.title"));
        this.previous = previous;
        this.onAccept = onAccept;
        this.body = Component.translatable("ftbqtranslate.consent.body",
                formatBytes(bytes),
                modelSize.toUpperCase(Locale.ROOT),
                ModelCatalog.LICENSE_NAME,
                RuntimeCatalog.BUILD,
                home.toString());
    }

    static String formatBytes(long bytes) {
        if (bytes >= 1L << 30) {
            return String.format(Locale.ROOT, "%.1f GB", bytes / (double) (1L << 30));
        }
        return String.format(Locale.ROOT, "%d MB", Math.max(1, bytes >> 20));
    }

    @Override
    protected void init() {
        label = MultiLineLabel.create(font, body, Math.min(width - 40, 360));
        int y = Math.min(height - 30, 50 + label.getLineCount() * 10 + 16);
        int w = 120;
        int x = width / 2 - (w * 3 + 8) / 2;
        addRenderableWidget(Button.builder(Component.translatable("ftbqtranslate.consent.accept"), b -> {
            minecraft.setScreen(previous);
            onAccept.run();
        }).bounds(x, y, w, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("ftbqtranslate.consent.license"),
                        b -> ConfirmLinkScreen.confirmLinkNow(this, ModelCatalog.LICENSE_URL.toString()))
                .bounds(x + w + 4, y, w, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(x + 2 * (w + 4), y, w, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 24, 0xFFFFFF);
        label.renderCentered(g, width / 2, 50);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(previous);
    }
}

package dev.questquill.forge.client;

import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Quest text that lives in language files. Many 1.20.1 packs write only a key in the quest
 * ({@code "{ftbquests.chapter.x.quest1.title}"}) and keep the text in a resource pack's lang
 * files; FTB Library shows the game language's text for it. Translating needs the source
 * language's text, and the target language's text when the pack has one, whatever language the
 * game runs in: those tables are read here, one locale at a time, off the main thread.
 */
public final class QuestLang {
    private static final Logger LOG = LogUtils.getLogger();
    /** A whole line that is one key, as FTB Library reads {@code {key}} (no properties, no {@code @}). */
    private static final Pattern KEY_LINE = Pattern.compile("\\{([A-Za-z0-9_.\\-]+)}");

    private static final Map<String, CompletableFuture<Map<String, String>>> TABLES = new HashMap<>();
    private static final List<Runnable> LISTENERS = new ArrayList<>();
    private static int epoch;

    private QuestLang() {
    }

    /** The key when {@code raw} is exactly one {@code {key}}, else null. */
    @Nullable
    public static String keyOf(String raw) {
        Matcher m = KEY_LINE.matcher(raw.strip());
        return m.matches() ? m.group(1) : null;
    }

    /** Runs on the main thread each time a table finished loading. */
    public static synchronized void onLoaded(Runnable listener) {
        LISTENERS.add(listener);
    }

    /**
     * The table of {@code locale} if it is loaded, else null (and it starts loading). Call on the
     * main thread.
     */
    @Nullable
    public static Map<String, String> table(String locale) {
        CompletableFuture<Map<String, String>> f = load(locale);
        return f.isDone() && !f.isCompletedExceptionally() ? f.join() : null;
    }

    /** Completes when the tables of all {@code locales} are loaded. Call on the main thread. */
    public static CompletableFuture<Void> ready(String... locales) {
        CompletableFuture<?>[] fs = new CompletableFuture<?>[locales.length];
        for (int i = 0; i < locales.length; i++) {
            fs[i] = load(locales[i]);
        }
        return CompletableFuture.allOf(fs);
    }

    /** Resource packs or the game language changed: read again on next use. */
    public static synchronized void invalidate() {
        epoch++;
        TABLES.clear();
    }

    private static synchronized CompletableFuture<Map<String, String>> load(String locale) {
        CompletableFuture<Map<String, String>> f = TABLES.get(locale);
        if (f != null) {
            return f;
        }
        ResourceManager rm = Minecraft.getInstance().getResourceManager();
        int myEpoch = epoch;
        f = CompletableFuture.supplyAsync(() -> {
            long t0 = System.nanoTime();
            Map<String, String> t = Map.copyOf(GlossaryLoader.load(rm, locale));
            LOG.info("Quest lang {}: {} entries in {} ms", locale, t.size(), (System.nanoTime() - t0) / 1_000_000);
            return t;
        }, Util.backgroundExecutor());
        TABLES.put(locale, f);
        f.whenComplete((t, err) -> {
            if (err != null) {
                LOG.warn("Could not read the {} language files", locale, err);
            }
            Minecraft.getInstance().execute(() -> {
                List<Runnable> run;
                synchronized (QuestLang.class) {
                    if (err != null && epoch == myEpoch) {
                        TABLES.remove(locale); // tried again on next use
                    }
                    run = List.copyOf(LISTENERS);
                }
                if (err == null) {
                    run.forEach(Runnable::run);
                }
            });
        });
        return f;
    }
}

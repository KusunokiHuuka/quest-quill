package dev.questquill.forge;

import dev.questquill.core.runtime.Accelerator;
import dev.questquill.core.runtime.ModelCatalog;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;
import java.util.Locale;

/** Client config: {@code config/questquill-client.toml}. */
public final class TranslateConfig {

    public enum ServerApi {
        /** llama-server's {@code /completion} with the raw PFML3 prompt. */
        LLAMA_SERVER,
        /** {@code /v1/chat/completions} (LM Studio, llama-server {@code --jinja}, ...). */
        OPENAI
    }

    public enum Mode {
        MANAGED,
        EXTERNAL
    }

    public enum Form {
        POLITE,
        PLAIN
    }

    public enum ItemNames {
        /** OFF while the game language is the quest text's language (its names match JEI), else ON. */
        AUTO,
        ON,
        OFF
    }


    private static final List<String> MODEL_SIZES = ModelCatalog.SIZES;

    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.BooleanValue ENABLED;
    public static final ForgeConfigSpec.ConfigValue<String> TARGET_LANGUAGE;
    public static final ForgeConfigSpec.BooleanValue AUTO_SHOW_CACHED;
    public static final ForgeConfigSpec.BooleanValue SHOW_PROGRESS;
    public static final ForgeConfigSpec.BooleanValue UPDATE_NOTICE;
    public static final ForgeConfigSpec.EnumValue<Form> FORM;
    public static final ForgeConfigSpec.EnumValue<ItemNames> TRANSLATE_ITEM_NAMES;
    public static final ForgeConfigSpec.BooleanValue TRANSLATE_MOD_NAMES;
    public static final ForgeConfigSpec.EnumValue<Mode> MODE;
    public static final ForgeConfigSpec.ConfigValue<String> MODEL;
    public static final ForgeConfigSpec.EnumValue<Accelerator> ACCELERATOR;
    public static final ForgeConfigSpec.IntValue GPU_LAYERS;
    public static final ForgeConfigSpec.IntValue IDLE_MINUTES;
    public static final ForgeConfigSpec.EnumValue<ServerApi> SERVER_API;
    public static final ForgeConfigSpec.ConfigValue<String> SERVER_URL;
    public static final ForgeConfigSpec.ConfigValue<String> SERVER_MODEL;
    public static final ForgeConfigSpec.IntValue MAX_CONCURRENT;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("translation");
        ENABLED = b.comment("Show translations in quest books and guides. Off: the mod does nothing.")
                .translation("questquill.configuration.enabled")
                .define("enabled", true);
        TARGET_LANGUAGE = b.comment(
                        "Language to translate quests and guides into.",
                        "\"auto\" = the game language. Or a Minecraft locale such as \"ja_jp\", \"ko_kr\", \"fr_fr\":",
                        "play in one language (its item names) while reading quests and guides in another.",
                        "Any of PLaMo 3 Translate's 53 languages: ar az be bg bn ca ceb de en es et eu fa fr gu he hi",
                        "hr hu hy id it ja jv ka kk km ko lt lv ml mr ms my ne nl pa pl ru si sk sl sr sw ta te th",
                        "tl ur uz vi zh (zh_cn, zh_tw). Others (pt, tr, uk, sv, cs, ...) are not supported by the model.")
                .translation("questquill.configuration.targetLanguage")
                .define("targetLanguage", "auto", TranslateConfig::isLocaleSetting);
        AUTO_SHOW_CACHED = b.comment(
                        "true: text that was translated before is shown translated right away;",
                        "      G translates what is missing, or switches the open quest or page back to the original.",
                        "false: every quest and guide page shows the original until G is pressed on it.")
                .translation("questquill.configuration.autoShowCached")
                .define("autoShowCached", true);
        SHOW_PROGRESS = b.comment(
                        "While no quest book or guide is open: show the progress of a chapter, a guide or a download",
                        "in the corner of the game screen, and say when it is done.")
                .translation("questquill.configuration.showProgress")
                .define("showProgress", true);
        UPDATE_NOTICE = b.comment(
                        "Say in the chat, once per game start, when a newer version of Quest Quill is out.",
                        "The mod loader looks it up; versionCheck in fml.toml turns that off for all mods.")
                .translation("questquill.configuration.updateNotice")
                .define("updateNotice", true);
        FORM = b.comment("Japanese only: POLITE (desu/masu) or PLAIN.")
                .translation("questquill.configuration.form")
                .defineEnum("form", Form.POLITE);
        TRANSLATE_ITEM_NAMES = b.comment(
                        "Item, block and other names in translated text.",
                        "ON: the translation language's official names, from the mods' own language files",
                        "    (Furnace -> かまど).",
                        "OFF: names stay exactly as in the quest text (Furnace), e.g. to match JEI while",
                        "     the game runs in English.",
                        "AUTO: OFF while the game language is the quest text's language, else ON.",
                        "Either way the name is put in after translation, so the model cannot mistranslate it.")
                .translation("questquill.configuration.translateItemNames")
                .defineEnum("translateItemNames", ItemNames.AUTO);
        TRANSLATE_MOD_NAMES = b.comment(
                        "Mod names in translated text (Modern Industrialization, Applied Energistics 2).",
                        "false: kept exactly as written; mods have no official translated names.",
                        "true: left to the model, which may translate them (Modern Industrialization -> 現代の工業化).")
                .translation("questquill.configuration.translateModNames")
                .define("translateModNames", false);
        b.pop();

        b.push("engine");
        MODE = b.comment(
                        "MANAGED: the mod downloads llama.cpp and the model (once, after asking) and runs",
                        "         llama-server itself while you translate.",
                        "EXTERNAL: use a server you run yourself (see the [external] section).")
                .translation("questquill.configuration.mode")
                .defineEnum("mode", Mode.MANAGED);
        MODEL = b.comment(
                        "PLaMo 3 Translate size: 0.8b (0.6 GB, fastest), 2b (1.8 GB, default), 8b (5.3 GB, best).",
                        "Translations are saved per size. A line not translated with this size yet shows another size's translation.")
                .translation("questquill.configuration.model")
                // not defineInList: its validator throws on a missing value (List.of().contains(null))
                .define("model", "2b", o -> o instanceof String s && MODEL_SIZES.contains(s));
        ACCELERATOR = b.comment(
                        "MANAGED only. AUTO: Vulkan (any GPU) on Windows/Linux, Metal on macOS.",
                        "CUDA: NVIDIA only, ~800 MB more to download, faster. CPU: no GPU (slow).")
                .translation("questquill.configuration.accelerator")
                .defineEnum("accelerator", Accelerator.AUTO);
        GPU_LAYERS = b.comment("MANAGED only. Model layers on the GPU (-ngl). Lower it if VRAM runs out; 0 = CPU only.")
                .translation("questquill.configuration.gpuLayers")
                .defineInRange("gpuLayers", 99, 0, 999);
        IDLE_MINUTES = b.comment("MANAGED only. Stop the server (and free its VRAM) after this many minutes without translating.")
                .translation("questquill.configuration.idleMinutes")
                .defineInRange("idleMinutes", 5, 1, 120);
        MAX_CONCURRENT = b.comment("Requests sent at once (llama-server --parallel).")
                .translation("questquill.configuration.maxConcurrent")
                .defineInRange("maxConcurrent", 2, 1, 8);
        b.pop();

        b.push("external");
        SERVER_API = b.comment(
                        "EXTERNAL only. LLAMA_SERVER: llama-server (/completion).",
                        "OPENAI: an OpenAI-compatible server (/v1/chat/completions), e.g. LM Studio.")
                .translation("questquill.configuration.serverApi")
                .defineEnum("serverApi", ServerApi.LLAMA_SERVER);
        SERVER_URL = b.comment("EXTERNAL only. Server address. Start llama-server with the PLaMo 3 Translate GGUF, e.g.",
                        "  llama-server -m plamo-3-translate-2b-Q4_K_M.gguf -c 4096 --parallel 2 -ngl 99 --port 8080")
                .translation("questquill.configuration.serverUrl")
                .define("serverUrl", "http://127.0.0.1:8080");
        SERVER_MODEL = b.comment("OPENAI only: the model name to send (as the server lists it).")
                .translation("questquill.configuration.serverModel")
                .define("serverModel", "");
        b.pop();

        SPEC = b.build();
    }

    private TranslateConfig() {
    }

    static boolean isLocaleSetting(Object o) {
        return o instanceof String s && (s.equalsIgnoreCase("auto") || s.matches("[A-Za-z]{2,3}(_[A-Za-z0-9]{2,4})?"));
    }

    private static List<Object> applied;

    /**
     * Whether a setting that matters to translations differs from the last call. Showing the
     * progress or updates does not: switching it must not stop a chapter being translated.
     */
    public static boolean translatingChanged() {
        List<Object> now = List.of(ENABLED.get(), TARGET_LANGUAGE.get(), AUTO_SHOW_CACHED.get(), FORM.get(),
                TRANSLATE_ITEM_NAMES.get(), TRANSLATE_MOD_NAMES.get(), MODE.get(), MODEL.get(), ACCELERATOR.get(),
                GPU_LAYERS.get(), IDLE_MINUTES.get(), MAX_CONCURRENT.get(), SERVER_API.get(), SERVER_URL.get(),
                SERVER_MODEL.get());
        boolean changed = !now.equals(applied);
        applied = now;
        return changed;
    }

    /** {@code null} for "auto", else the lower-case locale. */
    public static String explicitTargetLocale() {
        String s = TARGET_LANGUAGE.get().strip().toLowerCase(Locale.ROOT);
        return s.equals("auto") || s.isEmpty() ? null : s;
    }

    /** The cache-key model id, matching the GGUF file name. */
    public static String modelId() {
        return ModelCatalog.modelId(MODEL.get());
    }
}

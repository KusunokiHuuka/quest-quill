package dev.ftbqtranslate.neoforge;

import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.List;
import java.util.Locale;

/** Client config: {@code config/ftbqtranslate-client.toml}. */
public final class TranslateConfig {

    public enum ServerApi {
        /** llama-server's {@code /completion} with the raw PFML3 prompt. */
        LLAMA_SERVER,
        /** {@code /v1/chat/completions} (LM Studio, llama-server {@code --jinja}, ...). */
        OPENAI
    }

    public enum Form {
        POLITE,
        PLAIN
    }

    private static final List<String> MODEL_SIZES = List.of("0.8b", "2b", "8b");

    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.BooleanValue ENABLED;
    public static final ModConfigSpec.ConfigValue<String> TARGET_LANGUAGE;
    public static final ModConfigSpec.BooleanValue AUTO_SHOW_CACHED;
    public static final ModConfigSpec.EnumValue<Form> FORM;
    public static final ModConfigSpec.ConfigValue<String> MODEL;
    public static final ModConfigSpec.EnumValue<ServerApi> SERVER_API;
    public static final ModConfigSpec.ConfigValue<String> SERVER_URL;
    public static final ModConfigSpec.ConfigValue<String> SERVER_MODEL;
    public static final ModConfigSpec.IntValue MAX_CONCURRENT;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.push("translation");
        ENABLED = b.comment("Show translations in the quest book. Off: the mod does nothing.")
                .translation("ftbqtranslate.configuration.enabled")
                .define("enabled", true);
        TARGET_LANGUAGE = b.comment(
                        "Language to translate quests into.",
                        "\"auto\" = the game language. Or a Minecraft locale such as \"ja_jp\":",
                        "play in English (English item names) while reading quest text in Japanese.")
                .translation("ftbqtranslate.configuration.targetLanguage")
                .define("targetLanguage", "auto", TranslateConfig::isLocaleSetting);
        AUTO_SHOW_CACHED = b.comment(
                        "true: text that was translated before is shown translated right away;",
                        "      G translates what is missing, or switches the open quest back to the original.",
                        "false: every quest shows the original until G is pressed on it.")
                .translation("ftbqtranslate.configuration.autoShowCached")
                .define("autoShowCached", true);
        FORM = b.comment("Japanese only: POLITE (desu/masu) or PLAIN.")
                .translation("ftbqtranslate.configuration.form")
                .defineEnum("form", Form.POLITE);
        b.pop();

        b.push("server");
        MODEL = b.comment(
                        "PLaMo 3 Translate size the server runs. Part of the cache key, so translations",
                        "made with one size are not shown for another.")
                .translation("ftbqtranslate.configuration.model")
                // not defineInList: its validator throws on a missing value (List.of().contains(null))
                .define("model", "2b", o -> o instanceof String s && MODEL_SIZES.contains(s));
        SERVER_API = b.comment(
                        "LLAMA_SERVER: llama-server (/completion).",
                        "OPENAI: an OpenAI-compatible server (/v1/chat/completions), e.g. LM Studio.")
                .translation("ftbqtranslate.configuration.serverApi")
                .defineEnum("serverApi", ServerApi.LLAMA_SERVER);
        SERVER_URL = b.comment("Server address. Start llama-server with the PLaMo 3 Translate GGUF, e.g.",
                        "  llama-server -m plamo-3-translate-2b-Q4_K_M.gguf -c 2048 --parallel 2 -ngl 99 --port 8080")
                .translation("ftbqtranslate.configuration.serverUrl")
                .define("serverUrl", "http://127.0.0.1:8080");
        SERVER_MODEL = b.comment("OPENAI only: the model name to send (as the server lists it).")
                .translation("ftbqtranslate.configuration.serverModel")
                .define("serverModel", "");
        MAX_CONCURRENT = b.comment("Requests sent at once. Match llama-server's --parallel.")
                .translation("ftbqtranslate.configuration.maxConcurrent")
                .defineInRange("maxConcurrent", 2, 1, 8);
        b.pop();

        SPEC = b.build();
    }

    private TranslateConfig() {
    }

    static boolean isLocaleSetting(Object o) {
        return o instanceof String s && (s.equalsIgnoreCase("auto") || s.matches("[A-Za-z]{2,3}(_[A-Za-z0-9]{2,4})?"));
    }

    /** {@code null} for "auto", else the lower-case locale. */
    public static String explicitTargetLocale() {
        String s = TARGET_LANGUAGE.get().strip().toLowerCase(Locale.ROOT);
        return s.equals("auto") || s.isEmpty() ? null : s;
    }

    /** The cache-key model id, matching the GGUF file name. */
    public static String modelId() {
        return "plamo-3-translate-" + MODEL.get() + "-Q4_K_M";
    }
}

package dev.ftbqtranslate.bench;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import dev.ftbqtranslate.core.LineTranslator;
import dev.ftbqtranslate.core.QuestTextTranslator;
import dev.ftbqtranslate.core.TranslatorSettings;
import dev.ftbqtranslate.core.cache.TranslationCache;
import dev.ftbqtranslate.core.ftbq.SnbtLangReader;
import dev.ftbqtranslate.core.glossary.GlossaryIndex;
import dev.ftbqtranslate.core.markup.MarkedLine;
import dev.ftbqtranslate.core.markup.Markup;
import dev.ftbqtranslate.core.markup.TagSyntax;
import dev.ftbqtranslate.core.schedule.TranslationScheduler;
import dev.ftbqtranslate.core.schedule.TranslationScheduler.Priority;

import java.io.IOException;
import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Phase 0: translates a sample of real quests with the real core pipeline against a real
 * llama-server and records tag survival, fallbacks, speed, VRAM and outputs.
 *
 * <pre>
 * run --server llama-server.exe --model x.gguf --lang en_us.snbt --out dir --label name
 *     [--syntax ANGLE|SQUARE] [--lines 100] [--all] [--only-json] [--seed 7] [--parallel 2] [--ctx 4096]
 *     [--mods modsDir] [--mc-assets assetsDir --mc-index 17] [--mc-jar client.jar] [--no-glossary] [--keep-names]
 *     [--server-args "--prio -1 ..."]
 * </pre>
 */
public final class Phase0 {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    record Quest(String id, String title, String subtitle, List<String> desc) {
        int translatableLines(TagSyntax s) {
            int n = 0;
            for (String l : allLines()) {
                n += Markup.parse(l, s).translatable() ? 1 : 0;
            }
            return n;
        }

        boolean hasJson(TagSyntax s) {
            for (String l : desc) {
                if (Markup.parse(l, s).kind() == Markup.Kind.JSON) {
                    return true;
                }
            }
            return false;
        }

        List<String> allLines() {
            List<String> all = new ArrayList<>();
            if (title != null) {
                all.add(title);
            }
            if (subtitle != null) {
                all.add(subtitle);
            }
            all.addAll(desc);
            return all;
        }
    }

    public static void main(String[] argv) throws Exception {
        if (argv.length == 0 || !argv[0].equals("run")) {
            System.err.println("usage: run --server <exe> --model <gguf> --lang <snbt> --out <dir> --label <name> [options]");
            System.exit(2);
        }
        Map<String, List<String>> a = parseArgs(argv);
        run(a);
    }

    private static Map<String, List<String>> parseArgs(String[] argv) {
        Map<String, List<String>> m = new HashMap<>();
        for (int i = 1; i < argv.length; i++) {
            String k = argv[i];
            if (!k.startsWith("--")) {
                throw new IllegalArgumentException("unexpected " + k);
            }
            boolean takesValue = i + 1 < argv.length && (!argv[i + 1].startsWith("--") || k.equals("--server-args"));
            String v = takesValue ? argv[++i] : "true";
            m.computeIfAbsent(k.substring(2), x -> new ArrayList<>()).add(v);
        }
        return m;
    }

    private static String opt(Map<String, List<String>> a, String k, String def) {
        List<String> v = a.get(k);
        return v == null ? def : v.get(v.size() - 1);
    }

    private static String req(Map<String, List<String>> a, String k) {
        String v = opt(a, k, null);
        if (v == null) {
            throw new IllegalArgumentException("missing --" + k);
        }
        return v;
    }

    static void run(Map<String, List<String>> a) throws Exception {
        Path exe = Path.of(req(a, "server"));
        Path model = Path.of(req(a, "model"));
        Path langFile = Path.of(req(a, "lang"));
        Path out = Path.of(req(a, "out"));
        String label = req(a, "label");
        TagSyntax syntax = TagSyntax.valueOf(opt(a, "syntax", "ANGLE"));
        int targetLines = Integer.parseInt(opt(a, "lines", "100"));
        boolean all = a.containsKey("all");
        long seed = Long.parseLong(opt(a, "seed", "7"));
        int parallel = Integer.parseInt(opt(a, "parallel", "2"));
        int ctx = Integer.parseInt(opt(a, "ctx", "4096"));
        boolean glossaryOn = !a.containsKey("no-glossary");
        // itemNames=game with the game in English: names map to themselves
        boolean keepNames = a.containsKey("keep-names");
        Path runDir = out.resolve(label);
        Files.createDirectories(runDir);

        // ---- sample
        List<Quest> quests = readQuests(langFile);
        if (a.containsKey("only-json")) {
            quests = quests.stream().filter(q -> q.hasJson(syntax)).toList();
        }
        List<Quest> sample = all ? quests : sample(quests, syntax, targetLines, seed);
        int sampleLines = sample.stream().mapToInt(q -> q.translatableLines(syntax)).sum();
        System.out.printf("[%s] %d quests, %d translatable lines%n", label, sample.size(), sampleLines);

        // ---- glossary
        GlossaryIndex glossary = GlossaryIndex.empty();
        GlossaryIndex nameProbe = GlossaryIndex.empty();
        String glossaryInfo = "off";
        if (a.containsKey("mods")) {
            Map<String, String> vEn = a.containsKey("mc-jar") ? ModLangGlossary.vanillaFromJar(Path.of(req(a, "mc-jar"))) : Map.of();
            Map<String, String> vJa = a.containsKey("mc-assets")
                    ? ModLangGlossary.vanillaFromAssets(Path.of(req(a, "mc-assets")), opt(a, "mc-index", "17"), "ja_jp") : Map.of();
            ModLangGlossary.Built b = ModLangGlossary.build(Path.of(req(a, "mods")), List.of(), vEn, vJa);
            nameProbe = b.identity();
            if (glossaryOn) {
                glossary = keepNames ? b.identity() : b.index();
                glossaryInfo = String.format("%s%d terms from %d jars (en %d keys, ja %d keys) in %d ms",
                        keepNames ? "keep-names, " : "", glossary.size(), b.jars(), b.enKeys(), b.jaKeys(), b.millis());
            }
            System.out.println("[glossary] " + glossaryInfo);
        }

        // ---- server
        long vramBase = GpuMonitor.usedMiB();
        long t0 = System.nanoTime();
        List<String> extra = a.containsKey("server-args")
                ? List.of(opt(a, "server-args", "").trim().split("\\s+")) : List.of();
        try (LlamaServerProcess server = LlamaServerProcess.start(exe, model, ctx, parallel, runDir.resolve("server.log"), extra)) {
            long loadMs = (System.nanoTime() - t0) / 1_000_000;
            long vramLoaded = GpuMonitor.usedMiB();
            long warmMs = warmUp(server.baseUri);
            System.out.printf("[server] ready in %d ms, warm-up %d ms, VRAM %d -> %d MiB%n", loadMs, warmMs, vramBase, vramLoaded);

            Path cacheFile = runDir.resolve("cache.jsonl");
            Files.deleteIfExists(cacheFile);
            TimedLlamaBackend backend = new TimedLlamaBackend(server.baseUri);
            String modelId = model.getFileName().toString().replace(".gguf", "");
            TranslatorSettings settings = new TranslatorSettings(modelId, "en", "ja", "polite", syntax, glossaryOn ? 16 : 0,
                    glossaryOn && keepNames);
            GlossaryIndex g = glossary;

            List<JsonObject> records = new ArrayList<>();
            List<Long> questMs = new ArrayList<>();
            long wallStart;
            long wallMs;
            try (GpuMonitor gpu = new GpuMonitor();
                 TranslationScheduler scheduler = new TranslationScheduler(parallel);
                 TranslationCache cache = TranslationCache.open(cacheFile)) {
                QuestTextTranslator qt = new QuestTextTranslator(new LineTranslator(backend, scheduler, cache, () -> g, settings));
                wallStart = System.nanoTime();
                int done = 0;
                for (Quest q : sample) {
                    long qs = System.nanoTime();
                    List<String> lines = new ArrayList<>();
                    List<String> fields = new ArrayList<>();
                    List<CompletableFuture<LineTranslator.Result>> fs = new ArrayList<>();
                    if (q.title() != null) {
                        lines.add(q.title());
                        fields.add("title");
                        fs.add(qt.lineTranslator().translate(q.title(), null, Priority.INTERACTIVE, q.id(), false));
                    }
                    if (q.subtitle() != null) {
                        lines.add(q.subtitle());
                        fields.add("subtitle");
                        fs.add(qt.lineTranslator().translate(q.subtitle(), plain(q.title(), syntax), Priority.INTERACTIVE, q.id(), false));
                    }
                    List<CompletableFuture<LineTranslator.Result>> desc =
                            qt.submitLines(q.desc(), plain(q.title(), syntax), Priority.INTERACTIVE, q.id(), false);
                    for (int i = 0; i < q.desc().size(); i++) {
                        lines.add(q.desc().get(i));
                        fields.add("desc[" + i + "]");
                    }
                    fs.addAll(desc);
                    for (int i = 0; i < fs.size(); i++) {
                        records.add(record(q, fields.get(i), lines.get(i), fs.get(i), backend, syntax));
                    }
                    questMs.add((System.nanoTime() - qs) / 1_000_000);
                    done++;
                    if (done % 10 == 0) {
                        System.out.printf("  %d/%d quests%n", done, sample.size());
                    }
                }
                wallMs = (System.nanoTime() - wallStart) / 1_000_000;
                long peak = gpu.peakMiB();
                writeResults(runDir, records);
                JsonObject summary = summarize(label, modelId, syntax, glossaryInfo, records, questMs, wallMs, backend,
                        loadMs, warmMs, vramBase, vramLoaded, peak, parallel, ctx);
                if (nameProbe.size() > 0) {
                    summary.add("englishNames", nameRetention(records, nameProbe, syntax, runDir.resolve("names.md")));
                }
                Files.writeString(runDir.resolve("summary.json"), new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(summary));
                appendSummaryRow(out.resolve("summary.md"), summary);
                writeSamples(runDir.resolve("samples.md"), records);
                System.out.println(GSON.toJson(summary));
            }
        }
    }

    /**
     * How many English mod/vanilla names that appear in a source line are still there, verbatim
     * (case-insensitive), in its output. Lists the dropped ones in {@code names.md}.
     */
    private static JsonObject nameRetention(List<JsonObject> records, GlossaryIndex names, TagSyntax syntax, Path report)
            throws IOException {
        int lines = 0;
        int total = 0;
        int kept = 0;
        StringBuilder md = new StringBuilder("# English names not kept verbatim\n\n");
        for (JsonObject r : records) {
            if (!r.has("output") || !r.has("tagged")) {
                continue;
            }
            String src = Markup.plainTextOf(r.get("source").getAsString(), syntax);
            String out = r.get("output").getAsString().toLowerCase(java.util.Locale.ROOT);
            var terms = names.match(src, 16);
            if (terms.isEmpty()) {
                continue;
            }
            lines++;
            for (var t : terms) {
                total++;
                if (out.contains(t.source().toLowerCase(java.util.Locale.ROOT))) {
                    kept++;
                } else {
                    md.append("- **").append(t.source()).append("** — ").append(src.replace('\n', ' '))
                            .append("\n  → ").append(r.get("output").getAsString()).append('\n');
                }
            }
        }
        Files.writeString(report, md.toString());
        JsonObject o = new JsonObject();
        o.addProperty("lines", lines);
        o.addProperty("names", total);
        o.addProperty("kept", kept);
        o.addProperty("keptPct", total == 0 ? 0 : Math.round(kept * 1000.0 / total) / 10.0);
        return o;
    }

    private static String plain(String line, TagSyntax s) {
        return line == null ? null : Markup.plainTextOf(line, s);
    }

    private static long warmUp(URI base) throws IOException, InterruptedException {
        long t = System.nanoTime();
        String p = "<|plamo:tag|>dataset<|plamo:msg|>translation<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>en"
                + "<|plamo:msg|>Hello.<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>ja<|plamo:msg|>";
        JsonObject body = new JsonObject();
        body.addProperty("prompt", p);
        body.addProperty("n_predict", 16);
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(base.resolve("completion"))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
        return (System.nanoTime() - t) / 1_000_000;
    }

    private static JsonObject record(Quest q, String field, String line, CompletableFuture<LineTranslator.Result> f,
                                     TimedLlamaBackend backend, TagSyntax syntax) {
        JsonObject r = new JsonObject();
        r.addProperty("quest", q.id());
        r.addProperty("field", field);
        r.addProperty("source", line);
        Markup.Parsed p = Markup.parse(line, syntax);
        r.addProperty("category", category(p));
        try {
            LineTranslator.Result res = f.get(5, TimeUnit.MINUTES);
            r.addProperty("output", res.text());
            String outcome = res.outcome().name();
            if (res.outcome() == LineTranslator.Outcome.TRANSLATED && p.translatable()) {
                outcome = backend.retried(p.marked().source()) ? "RETRY" : "FIRST_TRY";
            }
            r.addProperty("outcome", outcome);
            if (p.translatable()) {
                MarkedLine m = p.marked();
                r.addProperty("tagged", m.source());
            }
        } catch (Exception e) {
            r.addProperty("outcome", "ERROR");
            r.addProperty("error", String.valueOf(e.getCause() != null ? e.getCause() : e));
        }
        return r;
    }

    static String category(Markup.Parsed p) {
        if (!p.translatable()) {
            return "passthrough";
        }
        MarkedLine m = p.marked();
        String base = p.kind() == Markup.Kind.JSON ? "json" : "legacy";
        if (m.styledCount() > 0) {
            return base + "-tags";
        }
        if (m.atomCount() > 0) {
            return base + "-atoms";
        }
        return base + "-plain";
    }

    // ------------------------------------------------------------------ sample

    static List<Quest> readQuests(Path langFile) throws IOException {
        Map<String, List<String>> lang = SnbtLangReader.read(Files.readString(langFile, StandardCharsets.UTF_8));
        Map<String, String[]> parts = new TreeMap<>();
        Map<String, List<String>> desc = new HashMap<>();
        for (Map.Entry<String, List<String>> e : lang.entrySet()) {
            String[] k = e.getKey().split("\\.");
            if (k.length != 3 || !k[0].equals("quest")) {
                continue;
            }
            String[] tp = parts.computeIfAbsent(k[1], x -> new String[2]);
            switch (k[2]) {
                case "title" -> tp[0] = e.getValue().get(0);
                case "quest_subtitle" -> tp[1] = String.join(" ", e.getValue());
                case "quest_desc" -> desc.put(k[1], e.getValue());
                default -> {
                }
            }
        }
        List<Quest> out = new ArrayList<>();
        for (Map.Entry<String, String[]> e : parts.entrySet()) {
            out.add(new Quest(e.getKey(), e.getValue()[0], e.getValue()[1], desc.getOrDefault(e.getKey(), List.of())));
        }
        return out;
    }

    /** Deterministic: quests with JSON lines first (up to a quarter of the lines), then the rest, shuffled. */
    static List<Quest> sample(List<Quest> quests, TagSyntax s, int targetLines, long seed) {
        List<Quest> shuffled = new ArrayList<>(quests);
        Collections.shuffle(shuffled, new Random(seed));
        List<Quest> out = new ArrayList<>();
        int lines = 0;
        for (Quest q : shuffled) {
            if (q.hasJson(s) && lines < targetLines / 4) {
                out.add(q);
                lines += q.translatableLines(s);
            }
        }
        for (Quest q : shuffled) {
            if (lines >= targetLines) {
                break;
            }
            if (!out.contains(q) && !q.desc().isEmpty()) {
                out.add(q);
                lines += q.translatableLines(s);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ output

    private static void writeResults(Path dir, List<JsonObject> records) throws IOException {
        try (Writer w = Files.newBufferedWriter(dir.resolve("results.jsonl"), StandardCharsets.UTF_8)) {
            for (JsonObject r : records) {
                w.write(GSON.toJson(r));
                w.write('\n');
            }
        }
    }

    private static JsonObject summarize(String label, String modelId, TagSyntax syntax, String glossaryInfo,
                                        List<JsonObject> records, List<Long> questMs, long wallMs, TimedLlamaBackend b,
                                        long loadMs, long warmMs, long vramBase, long vramLoaded, long vramPeak,
                                        int parallel, int ctx) {
        JsonObject s = new JsonObject();
        s.addProperty("label", label);
        s.addProperty("model", modelId);
        s.addProperty("syntax", syntax.name());
        s.addProperty("glossary", glossaryInfo);
        s.addProperty("parallel", parallel);
        s.addProperty("ctx", ctx);

        Map<String, Map<String, Integer>> byCat = new TreeMap<>();
        Map<String, Integer> outcomes = new TreeMap<>();
        for (JsonObject r : records) {
            String cat = r.get("category").getAsString();
            String oc = r.get("outcome").getAsString();
            byCat.computeIfAbsent(cat, k -> new TreeMap<>()).merge(oc, 1, Integer::sum);
            outcomes.merge(oc, 1, Integer::sum);
        }
        s.add("outcomes", GSON.toJsonTree(outcomes));
        s.add("outcomesByCategory", GSON.toJsonTree(byCat));

        int translated = 0;
        int firstTry = 0;
        int tagLines = 0;
        int tagFirstTry = 0;
        int tagOk = 0;
        for (JsonObject r : records) {
            String oc = r.get("outcome").getAsString();
            String cat = r.get("category").getAsString();
            boolean model = oc.equals("FIRST_TRY") || oc.equals("RETRY") || oc.equals("STRIPPED") || oc.equals("ORIGINAL");
            if (!model) {
                continue;
            }
            translated++;
            firstTry += oc.equals("FIRST_TRY") ? 1 : 0;
            if (cat.endsWith("-tags") || cat.endsWith("-atoms")) {
                tagLines++;
                tagFirstTry += oc.equals("FIRST_TRY") ? 1 : 0;
                tagOk += (oc.equals("FIRST_TRY") || oc.equals("RETRY")) ? 1 : 0;
            }
        }
        s.addProperty("modelLines", translated);
        s.addProperty("firstTryRate", ratio(firstTry, translated));
        s.addProperty("tagLines", tagLines);
        s.addProperty("tagFirstTryRate", ratio(tagFirstTry, tagLines));
        s.addProperty("tagKeptRate", ratio(tagOk, tagLines));

        List<Long> sorted = new ArrayList<>(questMs);
        Collections.sort(sorted);
        s.addProperty("quests", sorted.size());
        s.addProperty("questMsMedian", pct(sorted, 50));
        s.addProperty("questMsP90", pct(sorted, 90));
        s.addProperty("questMsMax", sorted.isEmpty() ? 0 : sorted.get(sorted.size() - 1));
        s.addProperty("wallMs", wallMs);
        s.addProperty("calls", b.calls.get());
        s.addProperty("genTokPerSec", b.genMs.get() == 0 ? 0 : Math.round(b.genTokens.get() * 1000.0 / b.genMs.get()));
        s.addProperty("promptTokPerSec", b.promptMs.get() == 0 ? 0 : Math.round(b.promptTokens.get() * 1000.0 / b.promptMs.get()));
        s.addProperty("maxContextTokens", b.maxContextTokens.get());
        s.addProperty("hitTokenLimit", b.truncatedByLimit.get());
        s.addProperty("loadMs", loadMs);
        s.addProperty("warmUpMs", warmMs);
        s.addProperty("vramBaseMiB", vramBase);
        s.addProperty("vramLoadedMiB", vramLoaded);
        s.addProperty("vramPeakMiB", vramPeak);
        return s;
    }

    private static double ratio(int a, int b) {
        return b == 0 ? 0 : Math.round(a * 1000.0 / b) / 10.0;
    }

    private static long pct(List<Long> sorted, int p) {
        if (sorted.isEmpty()) {
            return 0;
        }
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(p / 100.0 * sorted.size()) - 1));
    }

    private static void appendSummaryRow(Path file, JsonObject s) throws IOException {
        boolean header = !Files.exists(file);
        StringBuilder sb = new StringBuilder();
        if (header) {
            sb.append("| run | lines | 1st try | tag lines kept | tag 1st try | stripped | original | error | G latency median / p90 / max | tok/s gen / prompt | max ctx | VRAM +MiB (peak) | load + warm-up |\n");
            sb.append("|---|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        }
        JsonObject oc = s.getAsJsonObject("outcomes");
        sb.append(String.format("| %s | %d | %.1f%% | %.1f%% | %.1f%% | %d | %d | %d | %.1fs / %.1fs / %.1fs | %d / %d | %d | +%d (+%d) | %.1fs + %.1fs |%n",
                s.get("label").getAsString(), s.get("modelLines").getAsInt(), s.get("firstTryRate").getAsDouble(),
                s.get("tagKeptRate").getAsDouble(), s.get("tagFirstTryRate").getAsDouble(),
                count(oc, "STRIPPED"), count(oc, "ORIGINAL"), count(oc, "ERROR"),
                s.get("questMsMedian").getAsLong() / 1000.0, s.get("questMsP90").getAsLong() / 1000.0, s.get("questMsMax").getAsLong() / 1000.0,
                s.get("genTokPerSec").getAsLong(), s.get("promptTokPerSec").getAsLong(), s.get("maxContextTokens").getAsLong(),
                s.get("vramLoadedMiB").getAsLong() - s.get("vramBaseMiB").getAsLong(),
                s.get("vramPeakMiB").getAsLong() - s.get("vramBaseMiB").getAsLong(),
                s.get("loadMs").getAsLong() / 1000.0, s.get("warmUpMs").getAsLong() / 1000.0));
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static int count(JsonObject o, String k) {
        return o.has(k) ? o.get(k).getAsInt() : 0;
    }

    private static void writeSamples(Path file, List<JsonObject> records) throws IOException {
        StringBuilder sb = new StringBuilder();
        Map<String, Integer> shown = new LinkedHashMap<>();
        for (JsonObject r : records) {
            String oc = r.get("outcome").getAsString();
            String cat = r.get("category").getAsString();
            if (cat.equals("passthrough") || oc.equals("CACHED")) {
                continue;
            }
            String bucket = cat + "/" + oc;
            int n = shown.merge(bucket, 1, Integer::sum);
            if (n > 6 && !oc.equals("ORIGINAL") && !oc.equals("STRIPPED") && !oc.equals("ERROR")) {
                continue;
            }
            sb.append("### ").append(bucket).append(" — ").append(r.get("quest").getAsString()).append(' ').append(r.get("field").getAsString()).append('\n');
            sb.append("- src: `").append(r.get("source").getAsString()).append("`\n");
            if (r.has("tagged")) {
                sb.append("- tagged: `").append(r.get("tagged").getAsString()).append("`\n");
            }
            sb.append("- out: `").append(r.has("output") ? r.get("output").getAsString() : r.get("error").getAsString()).append("`\n\n");
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }
}

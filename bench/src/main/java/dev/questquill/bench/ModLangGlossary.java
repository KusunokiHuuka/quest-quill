package dev.questquill.bench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import dev.questquill.core.glossary.GlossaryIndex;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Builds the glossary from the language files inside mod jars (and optionally vanilla's), the
 * way the game would from its resource manager. Bench only: in game this comes from Minecraft.
 */
final class ModLangGlossary {
    private static final Pattern LANG = Pattern.compile("assets/[^/]+/lang/(en_us|ja_jp)\\.json");

    /** {@code identity}: every English name mapped to itself, used to measure name retention. */
    record Built(GlossaryIndex index, GlossaryIndex identity, int jars, int enKeys, int jaKeys, long millis) {
    }

    static Built build(Path modsDir, List<Path> extraJars, Map<String, String> vanillaEn, Map<String, String> vanillaJa)
            throws IOException {
        long t0 = System.nanoTime();
        Map<String, String> en = new HashMap<>(vanillaEn);
        Map<String, String> ja = new HashMap<>(vanillaJa);
        int jars = 0;
        List<String> modNames = new java.util.ArrayList<>();
        List<Path> files;
        try (Stream<Path> s = Files.list(modsDir)) {
            files = s.filter(p -> p.toString().endsWith(".jar")).sorted().toList();
        }
        for (Path jar : Stream.concat(files.stream(), extraJars.stream()).toList()) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                jars++;
                modNames.addAll(modNames(zip));
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    var m = LANG.matcher(e.getName());
                    if (!m.matches()) {
                        continue;
                    }
                    Map<String, String> target = m.group(1).equals("en_us") ? en : ja;
                    try (Reader r = new InputStreamReader(zip.getInputStream(e), StandardCharsets.UTF_8)) {
                        readInto(r, target);
                    } catch (RuntimeException ex) {
                        // a broken lang file in some mod: skip it, as the game would log and skip
                    }
                }
            } catch (IOException e) {
                // not a readable jar
            }
        }
        // mod names stay as they are, as in the game (GlossaryLoader)
        GlossaryIndex index = GlossaryIndex.build(en, ja, GlossaryIndex::isNameKey, "ja").withKeptNames(modNames);
        GlossaryIndex identity = GlossaryIndex.buildIdentity(en, GlossaryIndex::isNameKey).withKeptNames(modNames);
        return new Built(index, identity, jars, en.size(), ja.size(), (System.nanoTime() - t0) / 1_000_000);
    }

    private static final java.util.regex.Pattern DISPLAY_NAME =
            java.util.regex.Pattern.compile("(?m)^\\s*displayName\\s*=\\s*\"([^\"]+)\"");

    /** displayName lines of the jar's mods.toml (NeoForge or Forge). */
    static List<String> modNames(ZipFile zip) {
        List<String> out = new java.util.ArrayList<>();
        for (String toml : List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml")) {
            ZipEntry e = zip.getEntry(toml);
            if (e == null) {
                continue;
            }
            try (var in = zip.getInputStream(e)) {
                var m = DISPLAY_NAME.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                while (m.find()) {
                    out.add(m.group(1));
                }
            } catch (IOException ex) {
                // unreadable: no names
            }
            break;
        }
        return out;
    }

    static void readInto(Reader r, Map<String, String> target) {
        JsonReader jr = new JsonReader(r);
        jr.setLenient(true);
        JsonElement root = JsonParser.parseReader(jr);
        if (!root.isJsonObject()) {
            return;
        }
        for (Map.Entry<String, JsonElement> en : root.getAsJsonObject().entrySet()) {
            if (en.getValue().isJsonPrimitive()) {
                target.put(en.getKey(), en.getValue().getAsString());
            }
        }
    }

    /** Vanilla ja_jp from the launcher's asset store, via the asset index. */
    static Map<String, String> vanillaFromAssets(Path assetsDir, String indexId, String lang) throws IOException {
        Path index = assetsDir.resolve("indexes").resolve(indexId + ".json");
        JsonObject objects = JsonParser.parseString(Files.readString(index)).getAsJsonObject().getAsJsonObject("objects");
        JsonObject entry = objects.getAsJsonObject("minecraft/lang/" + lang + ".json");
        if (entry == null) {
            return Map.of();
        }
        String hash = entry.get("hash").getAsString();
        Path obj = assetsDir.resolve("objects").resolve(hash.substring(0, 2)).resolve(hash);
        Map<String, String> out = new HashMap<>();
        try (Reader r = Files.newBufferedReader(obj, StandardCharsets.UTF_8)) {
            readInto(r, out);
        }
        return out;
    }

    /** Vanilla en_us from the client jar. */
    static Map<String, String> vanillaFromJar(Path clientJar) throws IOException {
        Map<String, String> out = new HashMap<>();
        try (ZipFile zip = new ZipFile(clientJar.toFile())) {
            ZipEntry e = zip.getEntry("assets/minecraft/lang/en_us.json");
            if (e != null) {
                try (Reader r = new InputStreamReader(zip.getInputStream(e), StandardCharsets.UTF_8)) {
                    readInto(r, out);
                }
            }
        }
        return out;
    }
}

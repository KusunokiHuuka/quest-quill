package dev.questquill.forge.client;

import com.mojang.logging.LogUtils;
import dev.questquill.core.glossary.GlossaryIndex;
import dev.questquill.core.prompt.LanguageCodes;
import dev.questquill.core.service.GlossaryCache.Spec;
import dev.questquill.core.service.GlossaryCache;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModInfo;
import org.slf4j.Logger;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Builds the item/block/... name glossary from the language files of every loaded mod and
 * resource pack (the same files the game reads). {@link GlossaryCache} runs it off the main thread
 * and drops it on a resource reload (resource packs or the game language changed).
 */
public final class GlossaryLoader implements GlossaryCache.Source {
    private static final Logger LOG = LogUtils.getLogger();

    @Override
    public Supplier<GlossaryIndex> builder(Spec spec) {
        ResourceManager rm = Minecraft.getInstance().getResourceManager();
        return () -> build(rm, spec);
    }

    private static GlossaryIndex build(ResourceManager rm, Spec spec) {
        long t0 = System.nanoTime();
        Map<String, String> source = load(rm, spec.sourceLocale());
        GlossaryIndex index;
        if (spec.identity()) {
            index = GlossaryIndex.buildIdentity(source, GlossaryIndex::isNameKey);
        } else {
            index = GlossaryIndex.build(source, load(rm, spec.nameLocale()), GlossaryIndex::isNameKey,
                    LanguageCodes.fromMinecraft(spec.nameLocale()));
        }
        if (spec.keepModNames()) {
            // they have no official translation: kept as they are, unless translateModNames is on
            index = index.withKeptNames(ModList.get().getMods().stream().map(IModInfo::getDisplayName).toList());
        }
        LOG.info("Name glossary {}: {} terms from {} {} entries in {} ms", spec, index.size(), source.size(),
                spec.sourceLocale(), (System.nanoTime() - t0) / 1_000_000);
        return index;
    }

    /** One language from every namespace, later packs overriding earlier ones (as the game does). */
    static Map<String, String> load(ResourceManager rm, String locale) {
        Map<String, String> out = new HashMap<>();
        String path = "lang/" + locale + ".json";
        for (String ns : List.copyOf(rm.getNamespaces())) {
            ResourceLocation loc = ResourceLocation.tryBuild(ns, path);
            if (loc == null) {
                continue;
            }
            for (Resource r : rm.getResourceStack(loc)) {
                try (InputStream in = r.open()) {
                    Language.loadFromJson(in, out::put);
                } catch (Exception e) {
                    // a broken language file: the game logs and skips it too
                    LOG.debug("Skipping {} from {}: {}", loc, r.sourcePackId(), e.toString());
                }
            }
        }
        return out;
    }
}

package dev.questquill.forge.mixin;

import net.minecraftforge.fml.loading.LoadingModList;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import net.minecraftforge.forgespi.language.IModInfo;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Applies each book mod's mixins only when that mod is loaded: FTB Quests and GuideME are both
 * optional. GuideME's mixins touch its internals, so they are limited to the versions this was
 * written against; with another version guide translation is off ({@link #guideSupported}) and
 * the game still starts.
 */
public final class QuillMixinPlugin implements IMixinConfigPlugin {
    /** GuideME versions the guide mixins work with; older ones lack page languages. See gradle.properties. */
    public static final String GUIDEME_RANGE = "[20.1.3,20.2)";

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.contains(".mixin.ftbquests.")) {
            return version("ftbquests") != null;
        }
        if (mixinClassName.contains(".mixin.guideme.")) {
            return guideSupported();
        }
        return true;
    }

    /** GuideME is loaded in a version whose internals the guide mixins match. */
    public static boolean guideSupported() {
        ArtifactVersion v = version("guideme");
        try {
            return v != null && VersionRange.createFromVersionSpec(GUIDEME_RANGE).containsVersion(v);
        } catch (InvalidVersionSpecificationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ArtifactVersion version(String modId) {
        LoadingModList list = LoadingModList.get();
        ModFileInfo file = list == null ? null : list.getModFileById(modId);
        if (file == null) {
            return null;
        }
        for (IModInfo mod : file.getMods()) {
            if (mod.getModId().equals(modId)) {
                return mod.getVersion();
            }
        }
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}

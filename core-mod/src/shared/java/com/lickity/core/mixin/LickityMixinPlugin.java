package com.lickity.core.mixin;

import com.lickity.core.compat.CompatRegistry;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Decides whether a mixin applies.
 *
 * <p>Core and vanilla mixins always apply. Mixins under {@code com.lickity.core.compat} are
 * decided by {@link CompatRegistry}, which checks the mod ID, version range, and config toggle.
 *
 * <p>Shared by the Fabric and NeoForge builds. It runs before any mod is constructed, so nothing it
 * calls may use Minecraft classes or loader state that is set up later.
 */
public final class LickityMixinPlugin implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!mixinClassName.startsWith(CompatRegistry.PACKAGE_PREFIX)) {
            return true;
        }
        return CompatRegistry.shouldApply(mixinClassName);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, org.objectweb.asm.tree.ClassNode targetClass,
                         String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, org.objectweb.asm.tree.ClassNode targetClass,
                          String mixinClassName, IMixinInfo mixinInfo) {
    }
}

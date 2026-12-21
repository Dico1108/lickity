package com.lickity.core.mixin;

import net.fabricmc.loader.api.FabricLoader;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Gates mixins by mod presence.
 *
 * Any mixin in {@code com.lickity.core.compat.<modid>.*} is applied only when a mod with id
 * {@code <modid>} is loaded. Core mixins (everything else) always apply.
 *
 * Compat mixins must also be listed in lickity-core.mixins.json for Mixin to consider them.
 */
public final class LickityMixinPlugin implements IMixinConfigPlugin {
    private static final String COMPAT_PREFIX = "com.lickity.core.compat.";

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!mixinClassName.startsWith(COMPAT_PREFIX)) {
            return true;
        }
        String rest = mixinClassName.substring(COMPAT_PREFIX.length());
        int dot = rest.indexOf('.');
        if (dot <= 0) {
            return false;
        }
        String requiredModId = rest.substring(0, dot);
        return FabricLoader.getInstance().isModLoaded(requiredModId);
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

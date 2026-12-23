package com.lickity.core.platform;

import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.moddiscovery.ModInfo;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

import java.nio.file.Path;

/**
 * NeoForge side of the loader access used by the shared code. The Fabric build has its own class with
 * this name and the same methods. The mixin plugin calls these before ModList exists, so mods are looked
 * up in the loading mod list instead.
 */
public final class Platform {
    private Platform() {
    }

    public static Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    /** Returns the version of a loaded mod as text, or null if the mod is not loaded. */
    public static String modVersion(String modId) {
        ModInfo mod = find(modId);
        return mod == null ? null : mod.getVersion().toString();
    }

    /**
     * Returns true if the mod is loaded and {@code minVersion <= version < maxVersion}.
     *
     * @throws IllegalArgumentException if the two versions do not form a valid range
     */
    public static boolean isModInRange(String modId, String minVersion, String maxVersion) {
        ModInfo mod = find(modId);
        if (mod == null) {
            return false;
        }
        try {
            return VersionRange.createFromVersionSpec("[" + minVersion + "," + maxVersion + ")")
                    .containsVersion(mod.getVersion());
        } catch (InvalidVersionSpecificationException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static ModInfo find(String modId) {
        for (ModInfo mod : FMLLoader.getLoadingModList().getMods()) {
            if (mod.getModId().equals(modId)) {
                return mod;
            }
        }
        return null;
    }
}

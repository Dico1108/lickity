package com.lickity.core.platform;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;

import java.nio.file.Path;

/**
 * Fabric side of the loader access used by the shared code. The NeoForge build has its own class with
 * this name and the same methods. The mixin plugin calls these before any mod is initialized.
 */
public final class Platform {
    private Platform() {
    }

    public static Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    /** Returns the version of a loaded mod as text, or null if the mod is not loaded. */
    public static String modVersion(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
                .orElse(null);
    }

    /**
     * Returns true if the mod is loaded and {@code minVersion <= version < maxVersion}.
     *
     * @throws IllegalArgumentException if the two versions do not form a valid range
     */
    public static boolean isModInRange(String modId, String minVersion, String maxVersion) {
        ModContainer mod = FabricLoader.getInstance().getModContainer(modId).orElse(null);
        if (mod == null) {
            return false;
        }
        try {
            return VersionPredicate.parse(">=" + minVersion + " <" + maxVersion)
                    .test(mod.getMetadata().getVersion());
        } catch (VersionParsingException e) {
            throw new IllegalArgumentException(e);
        }
    }
}

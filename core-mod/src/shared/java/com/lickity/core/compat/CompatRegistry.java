package com.lickity.core.compat;

import com.lickity.core.config.LickityConfig;
import com.lickity.core.platform.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * Registry of optional, per-mod performance patches.
 *
 * <p>Every mixin under {@code com.lickity.core.compat} must have an entry here, or it never
 * loads. An entry applies only when:
 * <ol>
 *   <li>the user has compat patches enabled in the config,</li>
 *   <li>the mod with {@code modId} is loaded, and</li>
 *   <li>that mod's version is at least {@code minVersion} and below {@code maxVersion}.</li>
 * </ol>
 *
 * <p>The Fabric and NeoForge builds share this class and {@code lickity-compat.mixins.json}. A mixin
 * listed there must therefore exist in both builds under the same class name: Mixin reads every listed
 * class before it asks whether to apply it, so a missing one stops the game from starting.
 *
 * <p>To add a patch: write the mixin in {@code com.lickity.core.compat.<modid>}, list it under
 * "client" in {@code lickity-compat.mixins.json} (package {@code com.lickity.core.compat}), then
 * add an entry in {@link #PATCHES}.
 * See docs/COMPAT_PATCHES.md.
 */
public final class CompatRegistry {
    public static final String PACKAGE_PREFIX = "com.lickity.core.compat.";

    private static final Logger LOGGER = LoggerFactory.getLogger("lickity-core/compat");

    /**
     * Which mod and versions a compat mixin needs.
     *
     * @param minVersion lowest version that matches (inclusive)
     * @param maxVersion first version that no longer matches (exclusive)
     */
    public record Gate(String modId, String minVersion, String maxVersion) {
        /** The range as text, for the log. Each platform builds its own range check. */
        String versionRange() {
            return ">=" + minVersion + " <" + maxVersion;
        }
    }

    /**
     * Compat mixins, keyed by fully qualified mixin class name.
     *
     * <p>The rain splash throttle is gated on the {@code minecraft} mod, so it loads only on the
     * supported Minecraft range. Its default interval matches vanilla, so the gate changes nothing
     * until the user sets a larger interval. Mod-specific patches go alongside it, one entry each.
     */
    private static final Map<String, Gate> PATCHES = Map.of(
            "com.lickity.core.compat.minecraft.RainSplashThrottleMixin",
            new Gate("minecraft", "1.21", "1.22"));

    private CompatRegistry() {
    }

    /** Returns true if the compat mixin should be applied. Non-compat mixins are not decided here. */
    public static boolean shouldApply(String mixinClassName) {
        Gate gate = PATCHES.get(mixinClassName);
        if (gate == null) {
            LOGGER.debug("No compat entry for {}; skipping", mixinClassName);
            return false;
        }
        if (!LickityConfig.get().compatPatchesEnabled) {
            return false;
        }
        String version = Platform.modVersion(gate.modId());
        if (version == null) {
            return false;
        }
        boolean apply;
        try {
            apply = Platform.isModInRange(gate.modId(), gate.minVersion(), gate.maxVersion());
        } catch (Exception e) {
            // A bad range must never crash the client. Treat it as "do not apply".
            LOGGER.warn("Invalid version range '{}' for {}; patch disabled", gate.versionRange(), mixinClassName);
            return false;
        }
        if (apply) {
            LOGGER.info("Applying compat patch {} for {} {}", mixinClassName, gate.modId(), gate.versionRange());
        } else {
            LOGGER.info("Skipping {}: {} {} is outside {}", mixinClassName, gate.modId(), version,
                    gate.versionRange());
        }
        return apply;
    }
}

package com.lickity.core.compat;

import com.lickity.core.config.LickityConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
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
 *   <li>that mod's version matches {@code versionRange}.</li>
 * </ol>
 *
 * <p>To add a patch: write the mixin in {@code com.lickity.core.compat.<modid>}, add it to
 * {@code lickity-core.mixins.json} under "client", then add an entry in {@link #PATCHES}.
 * See docs/COMPAT_PATCHES.md.
 */
public final class CompatRegistry {
    public static final String PACKAGE_PREFIX = "com.lickity.core.compat.";

    private static final Logger LOGGER = LoggerFactory.getLogger("lickity-core/compat");

    /** Which mod and version range a compat mixin needs. */
    public record Gate(String modId, String versionRange) {
    }

    /**
     * Compat mixins, keyed by fully qualified mixin class name.
     *
     * <p>Empty in Phase 3. Entries are added alongside the patches themselves, so each one can be
     * reviewed on its own. Example (not active):
     * <pre>
     *   "com.lickity.core.compat.examplemod.ExampleModPatchMixin",
     *       new Gate("examplemod", ">=1.2.0 &lt;2.0.0")
     * </pre>
     */
    private static final Map<String, Gate> PATCHES = Map.of();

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
        FabricLoader loader = FabricLoader.getInstance();
        if (!loader.isModLoaded(gate.modId())) {
            return false;
        }
        return loader.getModContainer(gate.modId())
                .map(container -> versionMatches(container.getMetadata().getVersion(), gate, mixinClassName))
                .orElse(false);
    }

    private static boolean versionMatches(Version version, Gate gate, String mixinClassName) {
        try {
            VersionPredicate predicate = VersionPredicate.parse(gate.versionRange());
            boolean match = predicate.test(version);
            if (!match) {
                LOGGER.info("Skipping {}: {} {} is outside {}", mixinClassName, gate.modId(),
                        version.getFriendlyString(), gate.versionRange());
            }
            return match;
        } catch (Exception e) {
            // A bad range must never crash the client. Treat it as "do not apply".
            LOGGER.warn("Invalid version range '{}' for {}; patch disabled", gate.versionRange(), mixinClassName);
            return false;
        }
    }
}

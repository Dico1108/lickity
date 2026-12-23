package dev.lickity.launcher.pack

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The mod loaders Lickity can install. A mod built for one does not work in the other, so each loader has its own
 * pack and its own game folder, with its own mods, worlds, and options.
 */
@Serializable
enum class ModLoader(
    val displayName: String,
    /** The launcher resource that holds this loader's pinned pack. */
    internal val packResource: String,
    /** The game folder's name under instances/. Fabric keeps the name used before NeoForge was added. */
    internal val instanceName: String,
    /** The file every mod for this loader carries. */
    internal val modMetadata: String,
) {
    @SerialName("fabric")
    FABRIC("Fabric", "/pack.json", "1.21.1", "fabric.mod.json"),

    @SerialName("neoforge")
    NEOFORGE("NeoForge", "/pack-neoforge.json", "1.21.1-neoforge", "META-INF/neoforge.mods.toml"),
}

package dev.lickity.launcher.pack

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The pinned pack, exported from pack/ by tools/export_launcher_pack.py. Every mod has a
 * Modrinth download URL and a SHA-512 digest, which the installer checks before using it.
 */
@Serializable
data class PackManifest(
    val minecraft: String,
    val fabric: String,
    val mods: List<PackMod>,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun load(): PackManifest {
            val stream = PackManifest::class.java.getResourceAsStream("/pack.json")
                ?: error("pack.json is missing from the launcher resources")
            val text = stream.use { String(it.readBytes(), Charsets.UTF_8) }
            return json.decodeFromString(serializer(), text)
        }
    }
}

@Serializable
data class PackMod(
    val id: String,
    val name: String,
    val filename: String,
    val url: String,
    val sha512: String,
    val side: String,
    val optional: Boolean,
    val defaultOn: Boolean,
)

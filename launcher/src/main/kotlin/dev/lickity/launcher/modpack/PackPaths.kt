package dev.lickity.launcher.modpack

/** Checks the file paths that a modpack names. A pack is a download from the internet, so its paths are not trusted. */
internal object PackPaths {
    private const val MAX_SEGMENT = 255
    private const val ILLEGAL = "<>:\"|?*\\/"

    /** Names that Windows reads as devices, with or without an extension. */
    private val DEVICE_NAME = Regex("^(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(\\..*)?$", RegexOption.IGNORE_CASE)

    /** The launcher's own files in a game folder. A pack may not supply them, or it could fake the launcher's records. */
    private const val LAUNCHER_PREFIX = ".lickity"

    /**
     * [relative] with forward slashes, or null if it is not safe on every system: it must stay inside the game folder, use
     * only characters that Windows allows, and not name one of the launcher's own files.
     */
    fun checked(relative: String): String? {
        val path = relative.replace('\\', '/')
        return path.takeIf { it.split('/').all(::isSafeName) }
    }

    /** True for a bare file or folder name that is safe on every system. Spaces and brackets are fine; mods use them. */
    fun isSafeName(name: String): Boolean =
        name.isNotEmpty() && name.length <= MAX_SEGMENT &&
            // This also refuses "." and "..". Windows drops a final dot or space, so the name would mean another file.
            !name.endsWith('.') && !name.endsWith(' ') &&
            name.none { it < ' ' || it == '\u007f' || it in ILLEGAL } &&
            !DEVICE_NAME.matches(name) &&
            !name.startsWith(LAUNCHER_PREFIX, ignoreCase = true)
}

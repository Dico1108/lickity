package dev.lickity.launcher.runtime

import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.io.deleteRecursively
import dev.lickity.launcher.io.deleteStaleStaging
import dev.lickity.launcher.io.isDirectoryChecked
import dev.lickity.launcher.io.isRegularFileChecked
import dev.lickity.launcher.io.publishDirectory
import dev.lickity.launcher.io.syncTree
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Http
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.io.path.name

/**
 * Installs a Java 21 runtime from Adoptium (Eclipse Temurin) for the current OS and CPU.
 *
 * The download URL and its SHA-256 checksum both come from the Adoptium assets API, and the archive is verified
 * before it is extracted. The runtime lives in AppPaths.runtimeDir and is never shared with a system Java, so the
 * game always runs on a known version. The version installed first is kept; delete the runtime folder to move to
 * a newer Temurin build.
 */
object JavaRuntime {
    private const val FEATURE_VERSION = 21

    /**
     * Written last, inside a finished runtime folder, and holds the archive's SHA-256 checksum. A folder whose marker
     * is missing or does not hold a checksum counts as unfinished and is replaced.
     */
    private const val COMPLETE_MARKER = ".lickity-complete"

    private val json = Json { ignoreUnknownKeys = true }

    /** A bare file name ending in .zip or .tar.gz. Folder parts and ".." do not match. */
    private val SAFE_ARCHIVE_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9._+-]*\.(zip|tar\.gz)""")

    /** A SHA-256 checksum written as 64 hex digits. */
    private val CHECKSUM_TEXT = Regex("[0-9a-fA-F]{64}")

    @Serializable
    private data class AssetRelease(val binary: Binary, val version: Version)

    @Serializable
    private data class Binary(val `package`: Package, val os: String, val architecture: String)

    @Serializable
    private data class Package(val link: String, val name: String, val checksum: String)

    @Serializable
    private data class Version(val semver: String)

    /** Returns the path to the java executable, installing the runtime first if needed. */
    fun ensureInstalled(log: (String) -> Unit): Path {
        val installDir = AppPaths.runtimeDir.resolve(installDirName())
        // Reuse the runtime only if its folder finished extracting. The marker is written last.
        if (hasCompleteMarker(installDir)) {
            // A read error here means this copy is not reused. The publish below checks the folder again.
            runCatching { findJavaExecutable(installDir) }.getOrNull()?.let { return it }
        }

        val (osName, arch) = platform()
        val url = "https://api.adoptium.net/v3/assets/latest/$FEATURE_VERSION/hotspot" +
            "?architecture=$arch&image_type=jdk&os=$osName&vendor=eclipse"
        val resp = Http.get(url)
        if (resp.status !in 200..299) throw IOException("Java lookup failed (HTTP ${resp.status})")
        val release = json.decodeFromString(ListSerializer(AssetRelease.serializer()), resp.body)
            .firstOrNull() ?: throw IOException("No Java $FEATURE_VERSION build for $osName/$arch")

        val pkg = release.binary.`package`
        log("Downloading Java ${release.version.semver}")
        // The archive name becomes a path under the archives folder, so it must be a plain archive file name.
        require(isSafeArchiveName(pkg.name)) { "The Java download service returned an unsafe archive name" }
        val archive = AppPaths.runtimeDir.resolve("archives").resolve(pkg.name)

        // The download comes first. The staging folder is created after it, so a long download never leaves an
        // empty staging folder that another launcher could take for an abandoned one.
        Http.downloadVerified(pkg.link, archive, ExpectedHash(HashAlgo.SHA256, pkg.checksum))

        // Extract into a private staging folder, and publish it under the final name only when it is complete.
        // A crash, or another launcher installing at the same time, never leaves a half-written runtime.
        val runtimeDir = AppPaths.runtimeDir
        Files.createDirectories(runtimeDir)
        // Earlier builds extracted into a folder named without the dash after ".partial". It is removed as they did.
        deleteRecursively(installDir.resolveSibling(installDir.fileName.toString() + ".partial"))
        val prefix = installDir.fileName.toString() + ".partial-"
        deleteStaleStaging(runtimeDir, prefix)
        val staging = Files.createTempDirectory(runtimeDir, prefix)
        try {
            log("Extracting Java")
            extract(archive, staging)
            findJavaExecutable(staging) ?: throw IOException("The Java download has no java executable")
            Files.writeString(staging.resolve(COMPLETE_MARKER), pkg.checksum)
            // Every file is flushed before the rename, so a power cut cannot leave a published runtime with empty files.
            syncTree(staging)
            publishDirectory(staging, installDir, COMPLETE_MARKER) { folder -> isFinishedRuntime(folder) }
        } finally {
            runCatching { deleteRecursively(staging) }
        }
        return findJavaExecutable(installDir) ?: throw IOException("Java was installed, but its executable is missing")
    }

    /**
     * True if [folder] holds a finished runtime: a completion marker and a java executable. A marker or executable that
     * cannot be inspected is thrown, not counted as missing, because publishing replaces any folder that fails this check.
     */
    private fun isFinishedRuntime(folder: Path): Boolean =
        holdsCompleteMarker(folder) && findJavaExecutable(folder) != null

    /**
     * True if [folder] holds the completion marker with a checksum in it. An empty or damaged marker does not count, so
     * a folder whose marker was lost in a crash is installed again. A marker that cannot be read counts as missing too.
     */
    internal fun hasCompleteMarker(folder: Path): Boolean = try {
        holdsCompleteMarker(folder)
    } catch (ignored: IOException) {
        false
    }

    /**
     * As [hasCompleteMarker], but a read error is thrown, so publishing keeps the folder instead of replacing it. A marker
     * that is removed between the check and the read is missing, not an error. [read] is a parameter only so that a test
     * can make the read fail.
     */
    internal fun holdsCompleteMarker(folder: Path, read: (Path) -> ByteArray = Files::readAllBytes): Boolean {
        val marker = folder.resolve(COMPLETE_MARKER)
        if (!isRegularFileChecked(marker)) return false
        val bytes = try {
            read(marker)
        } catch (removed: NoSuchFileException) {
            return false
        }
        // Bytes that are not UTF-8 decode to replacement characters, which fail the checksum test instead of throwing.
        val text = String(bytes, StandardCharsets.UTF_8).trim()
        return CHECKSUM_TEXT.matches(text)
    }

    /** True if [name] is a bare archive file name ending in .zip or .tar.gz. Folder parts and ".." are rejected. */
    internal fun isSafeArchiveName(name: String): Boolean = SAFE_ARCHIVE_NAME.matches(name)

    /** Returns the Adoptium OS name and architecture for this machine. */
    internal fun platform(): Pair<String, String> {
        val os = System.getProperty("os.name").lowercase(Locale.ROOT)
        val osName = when {
            os.contains("win") -> "windows"
            os.contains("mac") -> "mac"
            else -> "linux"
        }
        val arch = when (System.getProperty("os.arch").lowercase(Locale.ROOT)) {
            "aarch64", "arm64" -> "aarch64"
            else -> "x64"
        }
        return osName to arch
    }

    private fun installDirName(): String {
        val (osName, arch) = platform()
        return "temurin-$FEATURE_VERSION-$osName-$arch"
    }

    /** The java executable under [root], or null. A read error is thrown, not read as "no executable". */
    internal fun findJavaExecutable(root: Path): Path? {
        if (!isDirectoryChecked(root)) return null
        val exe = if (platform().first == "windows") "java.exe" else "java"
        return Files.walk(root, 6).use { stream ->
            stream.filter { it.name == exe && it.parent?.name == "bin" && isRegularFileChecked(it) }
                .findFirst().orElse(null)
        }
    }

    private fun extract(archive: Path, target: Path) {
        val root = target.normalize()
        if (archive.fileName.toString().endsWith(".zip")) {
            ZipInputStream(Files.newInputStream(archive)).use { zip ->
                generateSequence { zip.nextEntry }.forEach { entry ->
                    val out = root.resolve(entry.name).normalize()
                    require(out.startsWith(root)) { "Unsafe path in the Java archive: ${entry.name}" }
                    if (entry.isDirectory) {
                        Files.createDirectories(out)
                    } else {
                        Files.createDirectories(out.parent)
                        Files.copy(zip, out, StandardCopyOption.REPLACE_EXISTING)
                        out.toFile().setExecutable(true)
                    }
                }
            }
        } else {
            // macOS and Linux archives are tar.gz. The system tar is present on both.
            val proc = ProcessBuilder("tar", "-xzf", archive.toString(), "-C", root.toString())
                .redirectErrorStream(true).start()
            val output = proc.inputStream.readBytes().decodeToString()
            check(proc.waitFor() == 0) { "tar failed: $output" }
        }
    }
}

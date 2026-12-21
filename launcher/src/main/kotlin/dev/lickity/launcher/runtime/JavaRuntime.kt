package dev.lickity.launcher.runtime

import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Http
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * Installs a Java 21 runtime from Adoptium (Eclipse Temurin) for the current OS and CPU.
 *
 * The download URL and its SHA-256 checksum both come from the Adoptium assets API. The archive is
 * verified before it is extracted. Installs go into AppPaths.runtimeDir and are never shared with
 * a system Java, so the game always runs on a known version.
 */
object JavaRuntime {
    private const val FEATURE_VERSION = 21
    private val json = Json { ignoreUnknownKeys = true }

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
        val existing = findJavaExecutable(AppPaths.runtimeDir.resolve(installDirName()))
        if (existing != null) return existing

        val (osName, arch) = platform()
        val url = "https://api.adoptium.net/v3/assets/latest/$FEATURE_VERSION/hotspot" +
            "?architecture=$arch&image_type=jdk&os=$osName&vendor=eclipse"
        val resp = Http.get(url)
        if (resp.status !in 200..299) throw IOException("Adoptium lookup failed (HTTP ${resp.status})")
        val release = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(AssetRelease.serializer()), resp.body,
        ).firstOrNull() ?: throw IOException("No Temurin $FEATURE_VERSION build for $osName/$arch")

        val pkg = release.binary.`package`
        log("Downloading Java ${release.version.semver}")
        val archive = AppPaths.runtimeDir.resolve("archives").resolve(pkg.name)
        Http.downloadVerified(pkg.link, archive, ExpectedHash(HashAlgo.SHA256, pkg.checksum))

        val target = AppPaths.runtimeDir.resolve(installDirName())
        log("Extracting Java")
        deleteRecursively(target)
        Files.createDirectories(target)
        extract(archive, target)
        return findJavaExecutable(target) ?: throw IOException("java executable not found after extraction")
    }

    /** Public for tests. Returns the Adoptium OS name and architecture for this machine. */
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

    internal fun findJavaExecutable(root: Path): Path? {
        if (!root.exists()) return null
        val exe = if (platform().first == "windows") "java.exe" else "java"
        return Files.walk(root, 6).use { stream ->
            stream.filter { it.isRegularFile() && it.name == exe && it.parent?.name == "bin" }
                .findFirst().orElse(null)
        }
    }

    private fun extract(archive: Path, target: Path) {
        if (archive.fileName.toString().endsWith(".zip")) {
            ZipInputStream(Files.newInputStream(archive)).use { zip ->
                generateSequence { zip.nextEntry }.forEach { entry ->
                    val out = target.resolve(entry.name).normalize()
                    require(out.startsWith(target.normalize())) { "Unsafe path in archive: ${entry.name}" }
                    if (entry.isDirectory) {
                        Files.createDirectories(out)
                    } else {
                        Files.createDirectories(out.parent)
                        Files.copy(zip, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        out.toFile().setExecutable(true)
                    }
                }
            }
        } else {
            // macOS and Linux archives are tar.gz. The system tar is present on both.
            val proc = ProcessBuilder("tar", "-xzf", archive.toString(), "-C", target.toString())
                .redirectErrorStream(true).start()
            val output = proc.inputStream.readBytes().decodeToString()
            check(proc.waitFor() == 0) { "tar failed: $output" }
        }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}

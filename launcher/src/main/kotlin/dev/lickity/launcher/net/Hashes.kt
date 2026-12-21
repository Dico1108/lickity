package dev.lickity.launcher.net

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Hash algorithms used by the upstream sources Lickity downloads from. */
enum class HashAlgo(val jcaName: String, val hexLength: Int) {
    SHA1("SHA-1", 40),
    SHA256("SHA-256", 64),
    SHA512("SHA-512", 128),
}

/** An expected digest, always supplied by a trusted manifest. Never computed from the download. */
data class ExpectedHash(val algo: HashAlgo, val hex: String) {
    init {
        require(hex.length == algo.hexLength && hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            "Malformed ${algo.name} digest: '$hex'"
        }
    }

    val normalized: String = hex.lowercase()
}

object Hashing {
    private val HEX = HexFormat.of()

    /** Hex digest of a file, read in streaming chunks. */
    fun hexOf(path: Path, algo: HashAlgo): String {
        val digest = MessageDigest.getInstance(algo.jcaName)
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return HEX.formatHex(digest.digest())
    }

    /** Hex digest of bytes already in memory. */
    fun hexOf(bytes: ByteArray, algo: HashAlgo): String =
        HEX.formatHex(MessageDigest.getInstance(algo.jcaName).digest(bytes))

    /** True only if the file exists and its digest equals the expected value. */
    fun matches(path: Path, expected: ExpectedHash): Boolean =
        Files.isRegularFile(path) && hexOf(path, expected.algo) == expected.normalized

    /** Throws if the file's digest does not match. */
    fun requireMatch(path: Path, expected: ExpectedHash) {
        val actual = hexOf(path, expected.algo)
        check(actual == expected.normalized) {
            "Hash mismatch for ${path.fileName}: expected ${expected.normalized}, got $actual"
        }
    }
}

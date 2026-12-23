package dev.lickity.launcher

import dev.lickity.launcher.auth.SecretVault
import java.nio.file.Files
import java.util.UUID
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.io.IOException

/** The saved sign-in is encrypted with Windows DPAPI, so these tests run only on Windows. */
class SecretVaultTests {
    private val isWindows = System.getProperty("os.name").startsWith("Windows")

    private fun vault(): Pair<SecretVault, java.nio.file.Path> {
        val file = Files.createTempDirectory("lickity-vault").resolve("signin.dpapi")
        return SecretVault.forThisSystem(file) to file
    }

    @Test
    fun aSecretSavedOnWindowsComesBackUnchanged() {
        assumeTrue(isWindows, "DPAPI is Windows only")
        val (vault, _) = vault()
        val secret = "refresh-${UUID.randomUUID()}-with spaces and ünïcode"
        vault.save(secret)
        assertEquals(secret, vault.load())
    }

    @Test
    fun theStoredFileDoesNotContainTheSecretInPlainText() {
        assumeTrue(isWindows, "DPAPI is Windows only")
        val (vault, file) = vault()
        val secret = "plain-marker-${UUID.randomUUID()}"
        vault.save(secret)
        val stored = Files.readString(file)
        assertFalse(stored.contains(secret), "the secret is readable in the file")
        assertFalse(stored.contains("plain-marker"), "part of the secret is readable in the file")
    }

    @Test
    fun clearRemovesTheSecretAndAMissingSecretLoadsAsNothing() {
        assumeTrue(isWindows, "DPAPI is Windows only")
        val (vault, file) = vault()
        assertNull(vault.load())
        vault.save("x")
        vault.clear()
        assertFalse(Files.exists(file))
        assertNull(vault.load())
        vault.clear()
    }

    @Test
    fun aDamagedFileIsAnErrorNotASilentSignIn() {
        assumeTrue(isWindows, "DPAPI is Windows only")
        val (vault, file) = vault()
        Files.writeString(file, "bm90IGVuY3J5cHRlZA==")
        assertFailsWith<IOException> { vault.load() }
    }

    @Test
    fun otherSystemsRememberNothing() {
        assumeTrue(!isWindows, "this checks the non-Windows fallback")
        val (vault, _) = vault()
        assertFailsWith<IOException> { vault.save("x") }
        assertNull(vault.load())
    }
}

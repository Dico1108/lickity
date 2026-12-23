package dev.lickity.launcher.auth

import dev.lickity.launcher.io.writeAtomic
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Keeps one secret on this computer: the Microsoft refresh token, so the player does not approve sign-in again on each
 * start, or the player's CurseForge API key.
 *
 * On Windows the secret is encrypted with DPAPI for the current Windows account, so the file cannot be read on another
 * computer or by another account. It does not protect against software already running as that same account. Other
 * systems keep nothing, so the player is asked each time.
 */
interface SecretVault {
    /** Replaces the stored secret. Throws IOException if it cannot be stored. */
    fun save(secret: String)

    /** The stored secret, or null if none is stored. Throws IOException if the stored data cannot be decrypted. */
    fun load(): String?

    /** Deletes the stored secret. A missing secret is not an error. */
    fun clear()

    companion object {
        /** The vault for this system, stored in [file] when the system can encrypt it. Errors call the secret [name]. */
        fun forThisSystem(file: Path, name: String = "saved sign-in"): SecretVault =
            if (System.getProperty("os.name").startsWith("Windows")) DpapiVault(file, name) else Unavailable
    }

    /** Used on systems with no vault: nothing is remembered. */
    object Unavailable : SecretVault {
        override fun save(secret: String) {
            throw IOException("Remembering a secret is not available on this system")
        }

        override fun load(): String? = null

        override fun clear() = Unit
    }
}

/**
 * Windows: the secret is encrypted by PowerShell's ProtectedData (DPAPI, current user). The secret and the encrypted
 * result go through the process's standard input and output, never the command line, so they do not appear in the
 * process list. The stored file holds only the encrypted bytes, in base64.
 */
internal class DpapiVault(private val file: Path, private val name: String) : SecretVault {
    override fun save(secret: String) {
        val input = Base64.getEncoder().encodeToString(secret.toByteArray(Charsets.UTF_8))
        val encrypted = run(PROTECT, input, "save")
        writeAtomic(file, encrypted.toByteArray(Charsets.UTF_8))
    }

    override fun load(): String? {
        if (!Files.isRegularFile(file)) return null
        val encrypted = Files.readString(file, Charsets.UTF_8).trim()
        val plain = run(UNPROTECT, encrypted, "read")
        return String(Base64.getDecoder().decode(plain), Charsets.UTF_8)
    }

    override fun clear() {
        Files.deleteIfExists(file)
    }

    /** Runs one PowerShell step with [input] on standard input. Failures are reported without any of the data. */
    private fun run(script: String, input: String, action: String): String {
        val process = ProcessBuilder(POWERSHELL, "-NoProfile", "-NonInteractive", "-Command", script)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        process.outputStream.use { it.write(input.toByteArray(Charsets.UTF_8)) }
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw IOException("Windows did not $action the $name in time")
        }
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        if (process.exitValue() != 0 || output.isEmpty()) {
            throw IOException("Windows could not $action the $name")
        }
        return output
    }

    private companion object {
        const val POWERSHELL = "powershell.exe"
        const val TIMEOUT_SECONDS = 30L

        const val PROTECT =
            "Add-Type -AssemblyName System.Security; " +
                "\$b = [Convert]::FromBase64String([Console]::In.ReadToEnd().Trim()); " +
                "[Console]::Out.Write([Convert]::ToBase64String([Security.Cryptography.ProtectedData]::Protect(" +
                "\$b, \$null, [Security.Cryptography.DataProtectionScope]::CurrentUser)))"

        const val UNPROTECT =
            "Add-Type -AssemblyName System.Security; " +
                "\$b = [Convert]::FromBase64String([Console]::In.ReadToEnd().Trim()); " +
                "[Console]::Out.Write([Convert]::ToBase64String([Security.Cryptography.ProtectedData]::Unprotect(" +
                "\$b, \$null, [Security.Cryptography.DataProtectionScope]::CurrentUser)))"
    }
}

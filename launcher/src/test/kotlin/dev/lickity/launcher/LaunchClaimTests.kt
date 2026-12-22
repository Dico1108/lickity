package dev.lickity.launcher

import dev.lickity.launcher.launch.LaunchClaim
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Checks the launch claim: one launcher window at a time per game folder, including across separate processes.
 * The second process runs [main] in this file, so no extra build step is needed.
 */
class LaunchClaimTests {
    private fun tempDir(): Path = Files.createTempDirectory("lickity-claim-test")

    @Test
    fun claimIsRefusedInTheSameProcessUntilItIsReleased() {
        val dir = tempDir()
        val first = assertNotNull(LaunchClaim.tryAcquire(dir), "the first window gets the claim")
        assertNull(LaunchClaim.tryAcquire(dir), "a second claim in the same process is refused")
        first.release()
        first.release()
        val again = assertNotNull(LaunchClaim.tryAcquire(dir), "the claim is free again after release")
        again.release()
    }

    @Test
    fun claimIsRefusedToAnotherProcessUntilItsHolderExits() {
        val dir = tempDir()
        val holder = ProcessBuilder(
            javaExecutable().toString(),
            "-cp",
            classpath(),
            "dev.lickity.launcher.LaunchClaimTestsKt",
            dir.toString(),
        ).redirectErrorStream(true).start()
        try {
            // The JVM can print a warning line before the helper's own output, so read until the helper reports its result.
            val reader = holder.inputStream.bufferedReader()
            val answer = generateSequence { reader.readLine() }.firstOrNull { it == "held" || it == "busy" }
            assertEquals("held", answer, "the helper process takes the claim")

            assertNull(LaunchClaim.tryAcquire(dir), "another process holds the claim, so this one is refused")

            // Closing the helper's input makes it release the claim and exit.
            holder.outputStream.close()
            assertTrue(holder.waitFor(30, TimeUnit.SECONDS), "the helper exits")
            val free = assertNotNull(LaunchClaim.tryAcquire(dir), "the claim is free once the holder has exited")
            free.release()
        } finally {
            holder.destroy()
        }
    }

    private fun javaExecutable(): Path {
        val name = if (System.getProperty("os.name").lowercase().contains("win")) "java.exe" else "java"
        return Path.of(System.getProperty("java.home"), "bin", name)
    }

    /** The folders or jars that hold the launcher classes, the test classes, and the Kotlin runtime. */
    private fun classpath(): String = listOf(
        LaunchClaim::class.java,
        LaunchClaimTests::class.java,
        Unit::class.java,
    ).joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).path }
}

/** Run in a separate process by [LaunchClaimTests]: takes the claim, reports it, and holds it until its input closes. */
fun main(args: Array<String>) {
    val claim = LaunchClaim.tryAcquire(Path.of(args[0]))
    if (claim == null) {
        println("busy")
        return
    }
    println("held")
    readLine()
    claim.release()
}

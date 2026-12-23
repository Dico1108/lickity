package dev.lickity.launcher

import dev.lickity.launcher.config.AzureConfig
import dev.lickity.launcher.launch.GameLauncher
import java.io.File
import java.lang.ProcessHandle
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The checks that keep a second copy from starting, the client ID rules, and access-token redaction. */
class LaunchGuardTests {
    private fun tempDir(): Path = Files.createTempDirectory("lickity-guard-test")

    private fun propertiesFile(text: String): File {
        val file = tempDir().resolve("local.properties")
        Files.writeString(file, text)
        return file.toFile()
    }

    /** The start time of this process in epoch milliseconds, or null where the platform does not report it. */
    private fun ownStartMillis(): Long? =
        ProcessHandle.current().info().startInstant().map { it.toEpochMilli() }.orElse(null)

    @Test
    fun environmentValueWinsOverTheFile() {
        val file = propertiesFile("azure.clientId=from-file\n")
        assertEquals("from-env", AzureConfig.clientIdFrom("  from-env  ", devRun = true, localProperties = file))
        assertEquals("from-env", AzureConfig.clientIdFrom("from-env", devRun = false, localProperties = file))
    }

    @Test
    fun buildTimeIdIsUsedWhenTheEnvironmentIsBlankAndBeforeTheFile() {
        val file = propertiesFile("azure.clientId=from-file\n")
        assertEquals("from-build", AzureConfig.clientIdFrom(null, devRun = false, localProperties = file, built = " from-build "))
        assertEquals("from-env", AzureConfig.clientIdFrom("from-env", devRun = false, localProperties = file, built = "from-build"))
        assertNull(AzureConfig.clientIdFrom(null, devRun = false, localProperties = file, built = "  "))
    }

    @Test
    fun blankEnvironmentValueFallsBackToTheFileOnlyInDevRuns() {
        val file = propertiesFile("azure.clientId=from-file\n")
        assertEquals("from-file", AzureConfig.clientIdFrom("   ", devRun = true, localProperties = file))
        assertNull(AzureConfig.clientIdFrom("   ", devRun = false, localProperties = file))
    }

    @Test
    fun fileIsIgnoredOutsideDevRuns() {
        val file = propertiesFile("azure.clientId=from-file\n")
        assertNull(AzureConfig.clientIdFrom(null, devRun = false, localProperties = file))
    }

    @Test
    fun devRunWithoutTheFileReturnsNull() {
        val missing = tempDir().resolve("local.properties").toFile()
        assertNull(AzureConfig.clientIdFrom(null, devRun = true, localProperties = missing))
    }

    @Test
    fun devRunReadsTheTrimmedClientIdFromTheFile() {
        val file = propertiesFile("azure.clientId =  abc-123  \n")
        assertEquals("abc-123", AzureConfig.clientIdFrom(null, devRun = true, localProperties = file))
    }

    @Test
    fun blankClientIdInTheFileReturnsNull() {
        val file = propertiesFile("azure.clientId=   \n")
        assertNull(AzureConfig.clientIdFrom(null, devRun = true, localProperties = file))
    }

    @Test
    fun malformedDevFileIsIgnoredInsteadOfStoppingTheLauncher() {
        val file = propertiesFile("azure.clientId=\\uZZZZ\n")
        assertNull(AzureConfig.clientIdFrom(null, devRun = true, localProperties = file))
    }

    @Test
    fun accessTokenValueIsReplacedAndNeighboursAreKept() {
        assertEquals(
            "... Oom --accessToken <redacted> --uuid x",
            GameLauncher.redactAccessTokens("... Oom --accessToken SECRET123 --uuid x"),
        )
    }

    @Test
    fun textWithoutTheAccessTokenFlagIsUnchanged() {
        val text = "Command: -Xmx6g --uuid x --userType msa"
        assertEquals(text, GameLauncher.redactAccessTokens(text))
    }

    @Test
    fun aCrashReportTooLargeToCleanIsDeleted() {
        val report = tempDir().resolve("hs_err_pid123.log")
        java.io.RandomAccessFile(report.toFile(), "rw").use { it.setLength(65L * 1024 * 1024) }
        GameLauncher.redactCrashReports(report.parent)
        assertFalse(Files.exists(report))
    }

    @Test
    fun crashReportIsRedactedAndOtherFilesAreLeftAlone() {
        val dir = tempDir()
        val line = "java_command: net.fabricmc.Main --accessToken SECRET123 --uuid x\n"
        val report = dir.resolve("hs_err_pid123.log")
        val other = dir.resolve("other.log")
        Files.writeString(report, line)
        Files.writeString(other, line)

        GameLauncher.redactCrashReports(dir)

        assertEquals("java_command: net.fabricmc.Main --accessToken <redacted> --uuid x\n", Files.readString(report))
        assertEquals(line, Files.readString(other))
    }

    @Test
    fun replayLogIsRedactedAndSubfoldersAreNotVisited() {
        val dir = tempDir()
        val nested = Files.createDirectories(dir.resolve("nested"))
        val line = "--accessToken SECRET123\n"
        Files.writeString(dir.resolve("replay_pid7.log"), line)
        Files.writeString(nested.resolve("hs_err_pid9.log"), line)

        GameLauncher.redactCrashReports(dir)

        assertEquals("--accessToken <redacted>\n", Files.readString(dir.resolve("replay_pid7.log")))
        assertEquals(line, Files.readString(nested.resolve("hs_err_pid9.log")))
    }

    @Test
    fun replayLogOfASingleCompileIsRedacted() {
        // The JVM names the replay log of one compile with a compile id after the process id.
        val dir = tempDir()
        val replay = dir.resolve("replay_pid7_compid17.log")
        Files.writeString(replay, "--accessToken SECRET123\n")

        GameLauncher.redactCrashReports(dir)

        assertEquals("--accessToken <redacted>\n", Files.readString(replay))
    }

    @Test
    fun crashDumpIsDeletedBecauseItCannotBeRedacted() {
        // A minidump holds the whole process memory, so the token in it cannot be removed. The file is deleted instead.
        val dir = tempDir()
        val dump = dir.resolve("hs_err_pid123.mdmp")
        val world = dir.resolve("world.dat")
        Files.writeString(dump, "process memory with --accessToken SECRET123")
        Files.writeString(world, "player data")

        GameLauncher.redactCrashReports(dir)

        assertFalse(Files.exists(dump), "the crash dump is deleted")
        assertEquals("player data", Files.readString(world), "other files are left alone")
    }

    @Test
    fun missingFolderIsIgnored() {
        GameLauncher.redactCrashReports(tempDir().resolve("absent"))
    }

    @Test
    fun lockWithThisProcessAndItsStartTimeMeansRunning() {
        val dir = tempDir()
        val lock = dir.resolve(".lickity-running")
        Files.writeString(lock, "${ProcessHandle.current().pid()}\n${ownStartMillis() ?: 0L}\n")

        assertTrue(GameLauncher.isGameRunning(dir))
        assertTrue(Files.exists(lock), "a live lock must not be removed")
    }

    @Test
    fun lockWithAReusedProcessIdIsNotRunningAndIsLeftForTheNextStartToReplace() {
        // The reuse check needs this process's start time, which some platforms do not report.
        assumeTrue(
            ownStartMillis() != null,
            "the reused-process check needs this process's start time, which this platform does not report",
        )
        val dir = tempDir()
        val lock = dir.resolve(".lickity-running")
        Files.writeString(lock, "${ProcessHandle.current().pid()}\n1000\n")

        assertFalse(GameLauncher.isGameRunning(dir))
        // The check only reads. Removing the lock here could delete one that another window is writing right now.
        assertTrue(Files.exists(lock), "the check must not change the lock")
    }

    @Test
    fun noLockMeansNotRunning() {
        assertFalse(GameLauncher.isGameRunning(tempDir()))
    }

    @Test
    fun exitHandlerKeepsAnotherWindowsLock() {
        val lock = tempDir().resolve(".lickity-running")
        // The lock now names a game that another launcher window started. This window's game exits next.
        Files.writeString(lock, "222\n333\n")
        GameLauncher.removeLockIfUnchanged(lock, "111\n0\n")
        assertTrue(Files.exists(lock), "another game's lock must be kept")

        GameLauncher.removeLockIfUnchanged(lock, "222\n333\n")
        assertFalse(Files.exists(lock), "a lock that still holds the expected text is removed")
    }

    @Test
    fun lockThatIsNotTextIsIgnoredAndDoesNotBlockAStart() {
        val dir = tempDir()
        val lock = dir.resolve(".lickity-running")
        Files.write(lock, byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00))

        assertFalse(GameLauncher.isGameRunning(dir))
    }

    @Test
    fun lockThatCannotBeInspectedCountsAsRunning() {
        // A lock that cannot be read may belong to a game that is still open, so it is not treated as missing.
        assumeTrue(isWindows, "the access rights are changed with icacls, so this test is skipped elsewhere")
        val dir = tempDir()
        val lock = dir.resolve(".lickity-running")
        Files.writeString(lock, "1\n1000\n")
        try {
            assumeDenialTookEffect(denyInspection(dir, lock) && inspectionIsDenied(lock))
            assertTrue(GameLauncher.isGameRunning(dir), "a lock that cannot be inspected counts as running")
        } finally {
            allowInspection(dir, lock)
        }
    }

    @Test
    fun lockThatVanishesAfterTheCheckCountsAsNotRunning() {
        // The game removes its lock as it exits, after the check and before the read. A game that has gone is not running.
        val dir = tempDir()
        Files.writeString(dir.resolve(".lickity-running"), "1\n1000\n")
        val vanished: (Path) -> String = { throw NoSuchFileException(it.toString()) }
        assertFalse(GameLauncher.isGameRunning(dir, vanished))
    }

    @Test
    fun lockThatStaysUnreadableAfterTheCheckCountsAsRunning() {
        val dir = tempDir()
        Files.writeString(dir.resolve(".lickity-running"), "1\n1000\n")
        val denied: (Path) -> String = { throw AccessDeniedException(it.toString()) }
        assertTrue(GameLauncher.isGameRunning(dir, denied), "an unreadable lock may belong to a game that is still open")
    }
}

package dev.lickity.launcher

import dev.lickity.launcher.install.GameInstaller
import dev.lickity.launcher.install.VerifiedFiles
import dev.lickity.launcher.io.deleteRecursively as removeTree
import dev.lickity.launcher.io.isLockedByAnotherProgram
import dev.lickity.launcher.io.isRealDirectory
import dev.lickity.launcher.io.publishDirectory
import dev.lickity.launcher.io.publishWith
import dev.lickity.launcher.io.syncTree
import dev.lickity.launcher.io.writeAtomic
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.runtime.JavaRuntime
import java.io.FileInputStream
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Checks the helpers behind the install hardening: atomic writes, publishing a staged folder, and archive names.
 * Each test works in its own temp folder, so none of them touches the launcher's data folder.
 */
class InstallHardeningTests {
    /** The completion marker name. The installers keep theirs private, so the same name is defined here. */
    private val marker = ".lickity-complete"

    /** A SHA-256 checksum as the runtime marker holds it: 64 hex digits. */
    private val CHECKSUM = "0123456789abcdef".repeat(4)

    @Test
    fun writeAtomicWritesAndReplacesContentWithoutLeavingTempFiles() {
        val folder = tempFolder()
        try {
            val target = folder.resolve("profile.json")
            writeAtomic(target, "first".toByteArray())
            assertEquals("first", Files.readString(target))
            writeAtomic(target, "second".toByteArray())
            assertEquals("second", Files.readString(target))
            assertEquals(listOf("profile.json"), namesIn(folder))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun writeAtomicDoesNotTouchAnExistingFileNamedLikeItsTempFile() {
        val folder = tempFolder()
        try {
            Files.writeString(folder.resolve("profile.json.tmp"), "keep")
            writeAtomic(folder.resolve("profile.json"), "new".toByteArray())
            assertEquals("keep", Files.readString(folder.resolve("profile.json.tmp")))
            assertEquals("new", Files.readString(folder.resolve("profile.json")))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun writeAtomicRemovesOnlyOldTempFilesOfItsOwnName() {
        // A killed write leaves "<name>.<digits>.tmp" behind. Only those, and only when they are an hour old, are removed.
        val folder = tempFolder()
        try {
            val hourAgo = FileTime.fromMillis(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)
            val orphan = folder.resolve("profile.json.123.tmp")
            val notDigits = folder.resolve("profile.json.abc.tmp")
            val otherName = folder.resolve("other.json.789.tmp")
            // A name that only contains the target name, or that has text after the suffix, is not a temp file of this write.
            val longerPrefix = folder.resolve("xprofile.json.777.tmp")
            val trailingText = folder.resolve("profile.json.999.tmp.bak")
            for (old in listOf(orphan, notDigits, otherName, longerPrefix, trailingText)) {
                Files.writeString(old, "x")
                Files.setLastModifiedTime(old, hourAgo)
            }
            // A recent temp file may belong to a write in progress, so it stays.
            Files.writeString(folder.resolve("profile.json.456.tmp"), "x")

            writeAtomic(folder.resolve("profile.json"), "new".toByteArray())

            assertEquals(
                setOf(
                    "other.json.789.tmp", "profile.json", "profile.json.456.tmp", "profile.json.abc.tmp",
                    "profile.json.999.tmp.bak", "xprofile.json.777.tmp",
                ),
                namesIn(folder).toSet(),
            )
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun publishDirectoryMovesStagingIntoAFreeTarget() {
        val folder = tempFolder()
        try {
            val staging = stagingWithMarker(folder, "new")
            val target = folder.resolve("runtime")
            val published = publishDirectory(staging, target, marker) { Files.isRegularFile(it.resolve(marker)) }
            assertEquals(target, published)
            assertEquals("new", Files.readString(target.resolve(marker)))
            assertFalse(Files.exists(staging))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun publishDirectoryKeepsACompleteTargetAndDiscardsStaging() {
        val folder = tempFolder()
        try {
            val target = Files.createDirectory(folder.resolve("runtime"))
            Files.writeString(target.resolve(marker), "old")
            val staging = stagingWithMarker(folder, "new")
            val published = publishDirectory(staging, target, marker) { Files.isRegularFile(it.resolve(marker)) }
            assertEquals(target, published)
            assertEquals("old", Files.readString(target.resolve(marker)))
            assertFalse(Files.exists(staging))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun publishDirectoryReplacesAnIncompleteTarget() {
        val folder = tempFolder()
        try {
            val target = Files.createDirectory(folder.resolve("runtime"))
            Files.writeString(target.resolve("half-extracted.bin"), "partial")
            val staging = stagingWithMarker(folder, "new")
            publishDirectory(staging, target, marker) { Files.isRegularFile(it.resolve(marker)) }
            assertEquals("new", Files.readString(target.resolve(marker)))
            assertFalse(Files.exists(target.resolve("half-extracted.bin")))
            assertFalse(Files.exists(staging))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun isSafeArchiveNameAcceptsPlainZipAndTarGzNames() {
        assertTrue(JavaRuntime.isSafeArchiveName("OpenJDK21U-jdk_x64_windows_hotspot_21.0.13_10.zip"))
        assertTrue(JavaRuntime.isSafeArchiveName("OpenJDK21U-jdk_aarch64_mac_hotspot_21.0.13_10.tar.gz"))
    }

    @Test
    fun isSafeArchiveNameRejectsPathsAndOtherFileTypes() {
        for (name in listOf("../evil.zip", "a/b.zip", ".hidden.zip", "x.exe", "", "x.zip\n")) {
            assertFalse(JavaRuntime.isSafeArchiveName(name), "Accepted an unsafe archive name: [$name]")
        }
    }

    @Test
    fun onlyFilesHeldByAnotherProgramAreRetriedWhenMoving() {
        assertTrue(isLockedByAnotherProgram(AccessDeniedException("file")))
        assertTrue(isLockedByAnotherProgram(FileSystemException("file")))
        assertFalse(isLockedByAnotherProgram(NoSuchFileException("file")))
        assertFalse(isLockedByAnotherProgram(FileAlreadyExistsException("file")))
        assertFalse(isLockedByAnotherProgram(DirectoryNotEmptyException("folder")))
        assertFalse(isLockedByAnotherProgram(AtomicMoveNotSupportedException("a", "b", "reason")))
        assertFalse(isLockedByAnotherProgram(IOException("other")))
    }

    @Test
    fun publishPausesAndRetriesAfterAFailedMove() {
        val folder = tempFolder()
        try {
            val target = folder.resolve("runtime")
            val staging = stagingWithMarker(folder, "new")
            var calls = 0
            val started = System.nanoTime()
            val published = publishWith(staging, target, marker, { Files.isRegularFile(it.resolve(marker)) }) { from, to ->
                calls++
                if (calls <= 2) throw AccessDeniedException(from.toString())
                Files.move(from, to)
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(target, published)
            assertEquals(3, calls)
            // The two pauses before the retries are 250 ms and 500 ms.
            assertTrue(elapsedMs >= 700, "the retries came too soon: $elapsedMs ms")
            assertEquals("new", Files.readString(target.resolve(marker)))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun publishGivesUpAfterItsLastAttempt() {
        val folder = tempFolder()
        try {
            val target = folder.resolve("runtime")
            val staging = stagingWithMarker(folder, "new")
            var calls = 0
            assertFailsWith<AccessDeniedException> {
                publishWith(staging, target, marker, { false }) { from, _ ->
                    calls++
                    throw AccessDeniedException(from.toString())
                }
            }
            assertEquals(5, calls)
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun publishKeepsTheTargetWhenItsCompletenessCheckThrows() {
        // A check that cannot run says nothing about the target, which may be complete and in use. It must survive, and
        // the publish must fail with an error that names the folder.
        val folder = tempFolder()
        try {
            val target = Files.createDirectory(folder.resolve("runtime"))
            Files.writeString(target.resolve(marker), "old")
            val staging = stagingWithMarker(folder, "new")
            var calls = 0
            val failure = assertFailsWith<IOException> {
                publishWith(staging, target, marker, { throw UncheckedIOException(IOException("unreadable")) }) { _, to ->
                    calls++
                    throw FileSystemException(to.toString(), null, "held open")
                }
            }
            assertEquals(1, calls, "the publish ends without a retry")
            assertTrue(failure.message.orEmpty().contains("was kept"), "message: ${failure.message}")
            assertTrue(failure.cause is UncheckedIOException, "the check's error is the cause")
            assertTrue(failure.suppressed.any { it is FileSystemException }, "the move's error is attached")
            assertEquals("old", Files.readString(target.resolve(marker)), "the target is kept")
            assertTrue(Files.isDirectory(staging), "staging is left for the caller to remove")
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    /** syncTree's flush cannot be observed from a test, so this checks only that the contents are left unchanged. */
    @Test
    fun syncTreeLeavesEveryFileUnchanged() {
        val folder = tempFolder()
        try {
            val bin = Files.createDirectories(folder.resolve("bin"))
            Files.writeString(bin.resolve("java.exe"), "binary")
            Files.writeString(folder.resolve(marker), CHECKSUM)
            syncTree(folder)
            assertEquals("binary", Files.readString(bin.resolve("java.exe")))
            assertEquals(CHECKSUM, Files.readString(folder.resolve(marker)))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun runtimeMarkerCountsOnlyWhenItHoldsAChecksum() {
        val folder = tempFolder()
        try {
            assertFalse(JavaRuntime.hasCompleteMarker(folder), "no marker")
            Files.writeString(folder.resolve(marker), "")
            assertFalse(JavaRuntime.hasCompleteMarker(folder), "empty marker")
            Files.writeString(folder.resolve(marker), "not a checksum")
            assertFalse(JavaRuntime.hasCompleteMarker(folder), "damaged marker")
            Files.writeString(folder.resolve(marker), CHECKSUM + "\n")
            assertTrue(JavaRuntime.hasCompleteMarker(folder), "marker with a checksum")
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun aMarkerThatCannotBeReadIsAnErrorForPublishingNotAMissingMarker() {
        // A marker that another program holds locked is not missing. Publishing must fail rather than replace the folder,
        // so the check that publishing uses throws. The check for the reuse decision still counts it as missing, so that
        // the folder is installed again on that launch.
        assumeTrue(isWindows, "a locked file refuses reads on Windows, so this test is skipped elsewhere")
        val folder = tempFolder()
        try {
            Files.writeString(folder.resolve(marker), CHECKSUM)
            FileChannel.open(folder.resolve(marker), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    assertFailsWith<IOException> { JavaRuntime.holdsCompleteMarker(folder) }
                    assertFailsWith<IOException> { GameInstaller.holdsCompleteMarker(folder, CHECKSUM) }
                    assertFalse(JavaRuntime.hasCompleteMarker(folder), "the reuse check counts it as missing")
                    assertFalse(GameInstaller.hasCompleteMarker(folder, CHECKSUM), "the reuse check counts it as missing")
                }
            }
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun aRemovalThatStopsPartwayLeavesNoMarkerBehind() {
        // A file that another program holds open cannot be removed. The marker goes first, so when the removal stops,
        // the folder no longer looks complete, and a later launch installs it again instead of reusing it.
        assumeTrue(isWindows, "a file that is held open cannot be deleted on Windows, so this test is skipped elsewhere")
        val folder = tempFolder()
        try {
            val target = Files.createDirectory(folder.resolve("runtime"))
            Files.writeString(target.resolve(marker), CHECKSUM)
            Files.writeString(target.resolve("locked.bin"), "held")
            val staging = stagingWithMarker(folder, "new")
            // A stream holds the file without delete sharing on Windows. A channel does not, so it would not block the removal.
            FileInputStream(target.resolve("locked.bin").toFile()).use {
                assertFailsWith<IOException> {
                    publishWith(staging, target, marker, { false }) { _, to ->
                        throw FileSystemException(to.toString(), null, "held open")
                    }
                }
                assertFalse(Files.exists(target.resolve(marker)), "the marker is removed first")
                assertTrue(Files.exists(target.resolve("locked.bin")), "the held file is still there")
            }
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun aMarkerThatCannotBeInspectedIsAnErrorForPublishingNotAMissingMarker() {
        // A marker whose attributes cannot be read is not missing. Publishing must not count it as missing, or the folder
        // would be replaced. The reuse check still counts it as missing. Windows refuses to read the attributes of a file
        // when the account cannot list its folder and cannot read the file's attributes, so both are denied here.
        assumeTrue(isWindows, "the access rights are changed with icacls, so this test is skipped elsewhere")
        val folder = tempFolder()
        val file = folder.resolve(marker)
        try {
            Files.writeString(file, CHECKSUM)
            assumeDenialTookEffect(denyInspection(folder, file) && inspectionIsDenied(file))
            assertFailsWith<IOException> { JavaRuntime.holdsCompleteMarker(folder) }
            assertFailsWith<IOException> { GameInstaller.holdsCompleteMarker(folder, CHECKSUM) }
            assertFalse(JavaRuntime.hasCompleteMarker(folder), "the reuse check counts it as missing")
            assertFalse(GameInstaller.hasCompleteMarker(folder, CHECKSUM), "the reuse check counts it as missing")
        } finally {
            allowInspection(folder, file)
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun publishKeepsTheTargetWhenItsMarkerCannotBeInspected() {
        assumeTrue(isWindows, "the access rights are changed with icacls, so this test is skipped elsewhere")
        val folder = tempFolder()
        val target = Files.createDirectory(folder.resolve("runtime"))
        val file = target.resolve(marker)
        try {
            Files.writeString(file, CHECKSUM)
            assumeDenialTookEffect(denyInspection(target, file) && inspectionIsDenied(file))
            val staging = stagingWithMarker(folder, "new")
            var calls = 0
            val failure = assertFailsWith<IOException> {
                publishWith(staging, target, marker, { GameInstaller.holdsCompleteMarker(it, CHECKSUM) }) { _, to ->
                    calls++
                    throw FileSystemException(to.toString(), null, "held open")
                }
            }
            assertEquals(1, calls, "the publish ends without a retry")
            assertTrue(failure.message.orEmpty().contains("was kept"), "message: ${failure.message}")
            allowInspection(target, file)
            assertTrue(namesIn(target).contains(marker), "the marker is kept, so the folder is not replaced")
            assertTrue(Files.isDirectory(target), "the target is kept")
        } finally {
            allowInspection(target, file)
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun verifiedCacheForgetsTheEntriesOfAFolderThatIsRemoved() {
        val root = tempFolder()
        try {
            val staging = Files.createDirectories(root.resolve("mods.partial"))
            val kept = Files.writeString(root.resolve("kept.jar"), "kept")
            val gone = Files.writeString(staging.resolve("gone.jar"), "gone")
            val expected = ExpectedHash(HashAlgo.SHA256, CHECKSUM)
            val cache = VerifiedFiles.open(root)
            cache.record(kept, expected)
            cache.record(gone, expected)
            cache.forgetFolder(staging)
            cache.save()
            val text = Files.readString(root.resolve(".lickity-verified"))
            assertTrue(text.contains("kept.jar"), "a file outside the removed folder is still recorded")
            assertFalse(text.contains("mods.partial"), "entries of the removed folder are forgotten")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun nativesMarkerThatIsNotTextIsIgnoredSoTheFolderIsExtractedAgain() {
        val folder = tempFolder()
        try {
            Files.write(folder.resolve(marker), byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41))
            assertFalse(GameInstaller.hasCompleteMarker(folder, CHECKSUM), "a marker that is not UTF-8 text")
            Files.writeString(folder.resolve(marker), CHECKSUM)
            assertTrue(GameInstaller.hasCompleteMarker(folder, CHECKSUM), "a marker that holds the key")
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun verifiedCacheIsWrittenOnlyWhenSomethingChanged() {
        val folder = tempFolder()
        try {
            val file = Files.writeString(folder.resolve("a.bin"), "x")
            val cache = VerifiedFiles.open(folder)
            cache.record(file, ExpectedHash(HashAlgo.SHA256, CHECKSUM))
            cache.save()
            val cacheFile = folder.resolve(".lickity-verified")
            Files.writeString(cacheFile, "sentinel")
            cache.save()
            assertEquals("sentinel", Files.readString(cacheFile), "nothing changed, so the cache is not written again")
            cache.record(file, ExpectedHash(HashAlgo.SHA256, "fedcba9876543210".repeat(4)))
            cache.save()
            assertNotEquals("sentinel", Files.readString(cacheFile), "a recorded change is saved")
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun deletingAFolderRemovesAJunctionButNotTheFilesItPointsTo() {
        assumeTrue(isWindows, "junctions are made only on Windows, so this test is skipped elsewhere")
        val root = tempFolder()
        try {
            val outside = Files.createDirectories(root.resolve("outside"))
            Files.writeString(outside.resolve("keep.txt"), "keep")
            val managed = Files.createDirectories(root.resolve("managed"))
            makeJunction(managed.resolve("link"), outside)
            removeTree(managed)
            assertFalse(Files.exists(managed, LinkOption.NOFOLLOW_LINKS), "the folder is removed")
            assertEquals("keep", Files.readString(outside.resolve("keep.txt")), "the junction's target is untouched")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun deletingAFolderWithADanglingJunctionRemovesTheJunction() {
        assumeTrue(isWindows, "junctions are made only on Windows, so this test is skipped elsewhere")
        val root = tempFolder()
        try {
            val target = Files.createDirectories(root.resolve("gone"))
            val managed = Files.createDirectories(root.resolve("managed"))
            makeJunction(managed.resolve("dangling"), target)
            Files.delete(target)
            removeTree(managed)
            assertFalse(Files.exists(managed, LinkOption.NOFOLLOW_LINKS), "the folder with the dangling junction is removed")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun removingAStaleJunctionKeepsTheMarkerOfTheFolderItPointsTo() {
        // The marker that a junction reaches belongs to the folder it points to, which is not the folder being published.
        assumeTrue(isWindows, "junctions are made only on Windows, so this test is skipped elsewhere")
        val root = tempFolder()
        try {
            val outside = Files.createDirectories(root.resolve("outside"))
            Files.writeString(outside.resolve(marker), CHECKSUM)
            val target = root.resolve("runtime")
            makeJunction(target, outside)
            val staging = stagingWithMarker(root, "new")
            var moves = 0
            // The first move fails, so the stale junction is removed. The second move publishes the staged folder in its place.
            publishWith(staging, target, marker, { false }) { from, to ->
                moves++
                if (moves == 1) throw FileSystemException(to.toString(), null, "stale target")
                Files.move(from, to)
            }
            assertEquals(2, moves, "the publish ends after the second move")
            assertTrue(Files.exists(outside.resolve(marker)), "the marker of the folder the junction pointed to is kept")
            assertTrue(isRealDirectory(target), "the junction is replaced by the published folder")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun removingAStaleSymlinkKeepsTheMarkerOfTheFolderItPointsTo() {
        // The same check as the junction test, with a symbolic link. Creating one needs no special right on Linux and macOS,
        // so this test runs in the CI job, which is Linux. Windows skips it, because the account here cannot create one.
        assumeFalse(isWindows, "symbolic links are tested on Linux and macOS, where creating one needs no special right")
        val root = tempFolder()
        try {
            val outside = Files.createDirectories(root.resolve("outside"))
            Files.writeString(outside.resolve(marker), CHECKSUM)
            val target = root.resolve("runtime")
            Files.createSymbolicLink(target, outside)
            val staging = stagingWithMarker(root, "new")
            var moves = 0
            // The first move fails, so the stale link is removed. The second move publishes the staged folder in its place.
            publishWith(staging, target, marker, { false }) { from, to ->
                moves++
                if (moves == 1) throw FileSystemException(to.toString(), null, "stale target")
                Files.move(from, to)
            }
            assertEquals(2, moves, "the publish ends after the second move")
            assertTrue(Files.exists(outside.resolve(marker)), "the marker of the folder the link pointed to is kept")
            assertTrue(isRealDirectory(target), "the link is replaced by the published folder")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun isRealDirectoryIsTrueOnlyForAFolderItself() {
        val root = tempFolder()
        try {
            val folder = Files.createDirectories(root.resolve("folder"))
            Files.writeString(root.resolve("file.txt"), "x")
            assertTrue(isRealDirectory(folder))
            assertFalse(isRealDirectory(root.resolve("file.txt")), "a file is not a folder")
            assertFalse(isRealDirectory(root.resolve("missing")), "a missing entry is not a folder")
            if (isWindows) {
                makeJunction(root.resolve("link"), folder)
                assertFalse(isRealDirectory(root.resolve("link")), "a junction is not a folder itself")
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun aMarkerRemovedAfterTheCheckCountsAsMissingAndAnyOtherReadErrorIsKept() {
        // Another launcher window can remove the marker between the check and the read. That is a missing marker, so the folder
        // counts as incomplete. Any other read error still throws, so publishing keeps the folder.
        val folder = tempFolder()
        try {
            Files.writeString(folder.resolve(marker), CHECKSUM)
            val removedFirst: (Path) -> ByteArray = { path -> throw NoSuchFileException(path.toString()) }
            val denied: (Path) -> ByteArray = { path -> throw AccessDeniedException(path.toString()) }
            assertFalse(JavaRuntime.holdsCompleteMarker(folder, removedFirst))
            assertFalse(GameInstaller.holdsCompleteMarker(folder, CHECKSUM, removedFirst))
            assertFailsWith<IOException> { JavaRuntime.holdsCompleteMarker(folder, denied) }
            assertFailsWith<IOException> { GameInstaller.holdsCompleteMarker(folder, CHECKSUM, denied) }
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun aKeptTargetReportsTheRemovalThatFailedBeforeIt() {
        // A file in the stale target is held open, so the removal fails on the first attempt. The completeness check then throws
        // on its second call, so the target is kept. The error must still name the removal that failed.
        assumeTrue(isWindows, "a file that is held open cannot be deleted on Windows, so this test is skipped elsewhere")
        val folder = tempFolder()
        try {
            val target = Files.createDirectory(folder.resolve("runtime"))
            Files.writeString(target.resolve("locked.bin"), "held")
            val staging = stagingWithMarker(folder, "new")
            var checks = 0
            FileInputStream(target.resolve("locked.bin").toFile()).use {
                val failure = assertFailsWith<IOException> {
                    publishWith(staging, target, marker, {
                        checks++
                        if (checks == 1) false else throw IOException("the marker could not be read")
                    }) { _, to -> throw FileSystemException(to.toString(), null, "held open") }
                }
                assertTrue(failure.message.orEmpty().contains("was kept"), "message: ${failure.message}")
                assertTrue(
                    failure.suppressed.any { it is FileSystemException && it.file.orEmpty().endsWith("locked.bin") },
                    "the failed removal is attached: ${failure.suppressed.toList()}",
                )
            }
            assertTrue(Files.exists(target.resolve("locked.bin")), "the held file is still there")
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun deletingAFolderThatIsAlreadyGoneIsNotAnError() {
        val root = tempFolder()
        try {
            removeTree(root.resolve("never-created"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun tempFolder(): Path = Files.createTempDirectory("lickity-hardening")

    /** A staging folder that holds a completion marker with [content]. */
    private fun stagingWithMarker(parent: Path, content: String): Path {
        val staging = Files.createDirectory(parent.resolve("runtime.partial-1"))
        Files.writeString(staging.resolve(marker), content)
        return staging
    }

    private fun namesIn(folder: Path): List<String> =
        Files.newDirectoryStream(folder).use { entries -> entries.map { it.fileName.toString() }.sorted() }
}

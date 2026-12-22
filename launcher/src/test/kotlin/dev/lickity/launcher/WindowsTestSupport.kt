package dev.lickity.launcher

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import org.junit.jupiter.api.Assumptions.assumeTrue

/*
 * Windows helpers for the tests that need a file the account cannot read, or a junction. They change access rights with
 * icacls and make junctions with mklink. Callers check [isWindows] first, and undo each denial with [allowInspection] in a
 * finally block.
 */

/** True on Windows, the only system where the helpers below work. */
internal val isWindows: Boolean = System.getProperty("os.name").startsWith("Windows")

/** True on CI, where a test that skips because Windows refused a denial would hide a regression. */
internal val isCi: Boolean = System.getenv("CI") != null

/**
 * Skips the test when Windows did not refuse the reads it needs, because a local machine may not allow the denial. On CI
 * the test must run, so a denial that did not take effect fails it instead of skipping it.
 */
internal fun assumeDenialTookEffect(tookEffect: Boolean) {
    if (isCi) {
        check(tookEffect) { "Windows did not refuse the reads, so this test cannot check what it is meant to check" }
    } else {
        assumeTrue(tookEffect, "Windows did not refuse the reads here, so this test cannot run")
    }
}

/**
 * Denies this account the right to list [folder] and to read the attributes of [file]. Windows then refuses to read the
 * attributes of [file] with access denied. Returns false if icacls refused.
 */
internal fun denyInspection(folder: Path, file: Path): Boolean =
    runIcacls(folder, "/deny", "${accountName()}:(RD)") && runIcacls(file, "/deny", "${accountName()}:(RA)")

/** Removes the denials that [denyInspection] added. */
internal fun allowInspection(folder: Path, file: Path) {
    runIcacls(file, "/remove:d", accountName())
    runIcacls(folder, "/remove:d", accountName())
}

/** True when Windows refuses to read the attributes of [file], which is the effect the denial has to have. */
internal fun inspectionIsDenied(file: Path): Boolean =
    try {
        Files.readAttributes(file, BasicFileAttributes::class.java)
        false
    } catch (ignored: IOException) {
        true
    }

/** Makes a directory junction at [link] that points to [target]. */
internal fun makeJunction(link: Path, target: Path) {
    val process = ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    check(process.waitFor() == 0 && Files.exists(link, LinkOption.NOFOLLOW_LINKS)) { "mklink /J failed for $link" }
}

private fun accountName(): String = System.getenv("USERNAME") ?: System.getProperty("user.name")

private fun runIcacls(file: Path, vararg arguments: String): Boolean {
    val process = ProcessBuilder(listOf("icacls", file.toString()) + arguments)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    return process.waitFor() == 0
}

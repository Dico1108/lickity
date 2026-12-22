package dev.lickity.launcher.diagnostics

import dev.lickity.launcher.config.AppPaths
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime

/**
 * Keeps the details of errors in launcher.log in the logs folder. The window shows short messages; the full
 * error and stack trace go here, for bug reports. Nothing is sent anywhere.
 */
object Diagnostics {
    private const val MAX_BYTES = 1_000_000L

    @Synchronized
    fun record(context: String, error: Throwable) {
        runCatching {
            val dir = AppPaths.logsDir
            Files.createDirectories(dir)
            val file = dir.resolve("launcher.log")
            if (Files.isRegularFile(file) && Files.size(file) > MAX_BYTES) {
                Files.move(file, dir.resolve("launcher.log.1"), StandardCopyOption.REPLACE_EXISTING)
            }
            val text = buildString {
                append(LocalDateTime.now()).append(" [").append(context).append("] ")
                append(error::class.java.name).append(": ").append(error.message.orEmpty()).append('\n')
                error.stackTrace.forEach { append("    at ").append(it).append('\n') }
            }
            Files.writeString(file, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
    }
}

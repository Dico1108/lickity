package dev.lickity.launcher.net

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration

/** Thin wrapper over the JDK HTTP client. No third-party HTTP dependency. */
object Http {
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    data class Result(val status: Int, val body: String)

    fun get(url: String, headers: Map<String, String> = emptyMap()): Result {
        val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET()
        headers.forEach { (k, v) -> req.header(k, v) }
        val resp = client.send(req.build(), HttpResponse.BodyHandlers.ofString())
        return Result(resp.statusCode(), resp.body())
    }

    fun postForm(url: String, form: Map<String, String>): Result {
        val body = form.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        val req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofString())
        return Result(resp.statusCode(), resp.body())
    }

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): Result {
        val req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
        headers.forEach { (k, v) -> req.header(k, v) }
        val resp = client.send(req.POST(HttpRequest.BodyPublishers.ofString(json)).build(),
            HttpResponse.BodyHandlers.ofString())
        return Result(resp.statusCode(), resp.body())
    }

    /**
     * Downloads [url] to [dest], verified against [expected].
     *
     * If [dest] already exists with the right digest, nothing is downloaded. Otherwise the bytes
     * go to a temp file, the digest is checked, and only then is the file moved into place.
     * A bad download never replaces a good file, and a mismatch throws.
     */
    fun downloadVerified(url: String, dest: Path, expected: ExpectedHash) {
        if (Hashing.matches(dest, expected)) return
        Files.createDirectories(dest.parent)
        val temp = dest.resolveSibling(dest.fileName.toString() + ".part")
        try {
            val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(10)).GET().build()
            val resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream())
            if (resp.statusCode() !in 200..299) {
                resp.body().close()
                throw IOException("HTTP ${resp.statusCode()} for $url")
            }
            resp.body().use { input -> Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING) }
            Hashing.requireMatch(temp, expected)
            Files.move(temp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, Charsets.UTF_8)
}

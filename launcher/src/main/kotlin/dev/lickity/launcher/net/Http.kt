package dev.lickity.launcher.net

import dev.lickity.launcher.io.moveWithRetry
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** A server answered with an error [status]. */
class HttpStatusException(val status: Int, message: String) : IOException(message)

/**
 * Thin wrapper over the JDK HTTP client. No third-party HTTP dependency.
 *
 * Two clients are used. Public downloads follow redirects, because CDNs use them. Requests that carry tokens
 * or credentials never follow redirects, so a token is never sent to a host the server redirected to.
 */
object Http {
    private val publicClient: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    private val sensitiveClient: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    /** A download that makes no progress for this long is cut off, so a stalled connection cannot hang the launcher. */
    private const val IDLE_LIMIT_NANOS = 120_000_000_000L

    private const val MAX_REDIRECTS = 5
    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

    /**
     * The characters that a download address may hold unescaped. Brackets are left out, because they are legal only in a
     * host, and "#", because in a download address it can only be part of a file name.
     */
    private val URL_CHARS: Set<Char> =
        (('a'..'z') + ('A'..'Z') + ('0'..'9') + "-._~:/?@!$&'()*+,;=".toList()).toSet()

    private val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "lickity-http-watchdog").apply { isDaemon = true }
    }

    private val HEX = HexFormat.of()

    /** A response. [body] can hold sign-in codes and tokens, so [toString] reports only its length. */
    data class Result(val status: Int, val body: String) {
        override fun toString(): String = "Result(status=$status, body=<${body.length} characters>)"
    }

    /**
     * GET request. [sensitive] requests never follow redirects. It defaults to true when headers are sent,
     * because the headers this launcher sends carry tokens.
     */
    fun get(url: String, headers: Map<String, String> = emptyMap(), sensitive: Boolean = headers.isNotEmpty()): Result {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET()
        headers.forEach { (name, value) -> request.header(name, value) }
        val client = if (sensitive) sensitiveClient else publicClient
        val resp = client.send(request.build(), HttpResponse.BodyHandlers.ofString())
        return Result(resp.statusCode(), resp.body())
    }

    fun postForm(url: String, form: Map<String, String>): Result {
        val body = form.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val resp = sensitiveClient.send(request, HttpResponse.BodyHandlers.ofString())
        return Result(resp.statusCode(), resp.body())
    }

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): Result {
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
        headers.forEach { (name, value) -> request.header(name, value) }
        val resp = sensitiveClient.send(
            request.POST(HttpRequest.BodyPublishers.ofString(json)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        return Result(resp.statusCode(), resp.body())
    }

    /**
     * Downloads [url] to [dest] and checks it against [expected]. If [dest] already matches, nothing is downloaded.
     * Otherwise the bytes are hashed while they stream into a temp file, and only a matching file is moved into place.
     */
    fun downloadVerified(url: String, dest: Path, expected: ExpectedHash) =
        downloadChecked(dest, expected) { publicClient.send(downloadRequest(URI.create(url)), HttpResponse.BodyHandlers.ofInputStream()) }

    /**
     * As [downloadVerified], for a download that needs [headers] with a key in them. [url] must be an address that
     * [isTrusted] accepts. Redirects are followed one at a time, and a redirect to any other address must be HTTPS and is
     * sent without the headers, so the key never reaches another host.
     */
    fun downloadVerified(
        url: URI,
        dest: Path,
        expected: ExpectedHash,
        headers: Map<String, String>,
        isTrusted: (URI) -> Boolean,
    ) = downloadChecked(dest, expected) { sendToTrusted(url, headers, isTrusted) }

    private fun sendToTrusted(url: URI, headers: Map<String, String>, isTrusted: (URI) -> Boolean): HttpResponse<InputStream> {
        if (!isTrusted(url)) throw IOException("Refused to download from ${url.host}")
        var target = url
        repeat(MAX_REDIRECTS + 1) {
            val trusted = isTrusted(target)
            if (!trusted && target.scheme != "https") throw IOException("Refused a redirect to ${target.host}")
            val request = downloadRequest(target, if (trusted) headers else emptyMap())
            val resp = sensitiveClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            if (resp.statusCode() !in REDIRECTS) return resp
            resp.body().close()
            val location = resp.headers().firstValue("Location").orElse(null) ?: throw IOException("A redirect had no address")
            target = target.resolve(encodeIllegal(location))
        }
        throw IOException("Too many redirects from ${url.host}")
    }

    private fun downloadRequest(url: URI, headers: Map<String, String> = emptyMap()): HttpRequest {
        val request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(10)).GET()
        headers.forEach { (name, value) -> request.header(name, value) }
        return request.build()
    }

    /** Percent-encodes the characters in [url] that a URI may not hold, such as spaces and brackets. Escapes are kept. */
    internal fun encodeIllegal(url: String): String {
        val bytes = url.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for ((i, byte) in bytes.withIndex()) {
            val c = (byte.toInt() and 0xff).toChar()
            val isEscape = c == '%' && isHex(bytes.getOrNull(i + 1)) && isHex(bytes.getOrNull(i + 2))
            if (isEscape || c in URL_CHARS) out.append(c) else out.append('%').append(HEX.withUpperCase().toHexDigits(byte))
        }
        return out.toString()
    }

    private fun isHex(byte: Byte?): Boolean = byte != null && Character.digit(byte.toInt(), 16) >= 0

    private fun downloadChecked(dest: Path, expected: ExpectedHash, send: () -> HttpResponse<InputStream>) {
        if (Hashing.matches(dest, expected)) return
        val folder = dest.toAbsolutePath().parent ?: throw IOException("Bad destination path: $dest")
        Files.createDirectories(folder)
        // A unique temp name per download, so two downloads of the same file never share one temp file.
        val temp = Files.createTempFile(folder, dest.fileName.toString() + ".", ".part")
        try {
            val resp = send()
            if (resp.statusCode() !in 200..299) {
                resp.body().close()
                throw HttpStatusException(resp.statusCode(), "HTTP ${resp.statusCode()} while downloading ${dest.fileName}")
            }
            val digest = MessageDigest.getInstance(expected.algo.jcaName)
            resp.body().use { raw -> copyWithIdleLimit(raw, temp, digest) }
            val actual = HEX.formatHex(digest.digest())
            check(actual == expected.normalized) {
                "Hash mismatch for ${dest.fileName}: expected ${expected.normalized}, got $actual"
            }
            moveWithRetry(temp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }

    /** Copies [raw] to [temp], feeding every byte into [digest]. Cuts the transfer off after an idle limit. */
    private fun copyWithIdleLimit(raw: InputStream, temp: Path, digest: MessageDigest) {
        val lastProgress = AtomicLong(System.nanoTime())
        val tracked = object : FilterInputStream(raw) {
            override fun read(): Int = super.read().also { if (it >= 0) lastProgress.set(System.nanoTime()) }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it > 0) lastProgress.set(System.nanoTime()) }
        }
        val guard = watchdog.scheduleAtFixedRate({
            if (System.nanoTime() - lastProgress.get() > IDLE_LIMIT_NANOS) runCatching { raw.close() }
        }, 5, 5, TimeUnit.SECONDS)
        try {
            DigestInputStream(tracked, digest).use { input ->
                Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            guard.cancel(false)
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, Charsets.UTF_8)
}

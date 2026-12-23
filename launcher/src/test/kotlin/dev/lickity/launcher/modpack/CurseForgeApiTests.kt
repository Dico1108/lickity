package dev.lickity.launcher.modpack

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.HashAlgo
import dev.lickity.launcher.net.Hashing
import dev.lickity.launcher.net.Http
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs the API client against a small server on this computer. */
class CurseForgeApiTests {
    private val key = "\$2a\$10\$test.key/value"
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply { start() }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val keysSeen = ConcurrentHashMap<String, String>()
    private val content = "a mod".toByteArray()
    private val sha1 = ExpectedHash(HashAlgo.SHA1, Hashing.hexOf(content, HashAlgo.SHA1))
    private val api = CurseForgeApi(key, base) { it.host == "127.0.0.1" }
    private val dest = createTempDirectory("curseforge-api").resolve("file")

    @AfterTest
    fun stop() = server.stop(0)

    private fun on(path: String, answer: (HttpExchange) -> Unit) {
        server.createContext(path) { exchange ->
            exchange.requestHeaders.getFirst("x-api-key")?.let { keysSeen[path] = it }
            exchange.use(answer)
        }
    }

    private fun HttpExchange.send(status: Int, body: ByteArray = ByteArray(0)) {
        sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) responseBody.write(body)
    }

    @Test
    fun filesAreReadWithTheirHashesAndAMissingAddress() {
        var asked = ""
        on("/v1/mods/files") { http ->
            asked = http.requestBody.readBytes().decodeToString()
            http.send(
                200,
                """{"data":[
                    {"id":1,"modId":10,"fileName":"a.jar","fileLength":5,"downloadUrl":"$base/a.jar","isAvailable":true,
                     "hashes":[{"value":"md5","algo":2},{"value":"${sha1.hex}","algo":1}]},
                    {"id":2,"modId":20,"fileName":"b.jar","downloadUrl":null,"hashes":null}]}""".toByteArray(),
            )
        }
        val files = api.files(listOf(1, 2))
        assertEquals("""{"fileIds":[1,2]}""", asked)
        assertEquals(key, keysSeen["/v1/mods/files"])
        assertEquals(sha1.hex, files[0].sha1())
        assertNull(files[1].downloadUrl)
        assertNull(files[1].sha1())
    }

    @Test
    fun manyIdsAreAskedForInBatches() {
        val requests = AtomicInteger()
        on("/v1/mods") { http ->
            requests.incrementAndGet()
            http.send(200, """{"data":[]}""".toByteArray())
        }
        api.projects((1L..450L).toList())
        assertEquals(3, requests.get())
    }

    @Test
    fun aRefusedKeyIsReportedWithoutTheKey() {
        on("/v1/mods/files") { it.send(403) }
        val error = assertFailsWith<PackException> { api.files(listOf(1)) }
        assertTrue("did not accept the API key" in error.message)
        assertFalse(key in error.stackTraceToString())
    }

    @Test
    fun aBusyServerIsAskedAgain() {
        val requests = AtomicInteger()
        on("/file.jar") { http -> if (requests.incrementAndGet() == 1) http.send(429) else http.send(200, content) }
        api.download("$base/file.jar", dest, sha1)
        assertContentEquals(content, Files.readAllBytes(dest))
        assertEquals(key, keysSeen["/file.jar"])
    }

    @Test
    fun aFileWithTheWrongContentIsNotKept() {
        on("/file.jar") { it.send(200, "something else".toByteArray()) }
        val error = assertFailsWith<PackException> { api.download("$base/file.jar", dest, sha1) }
        assertTrue("file.jar" in error.message && "checksum" in error.message, error.message)
        assertFalse(Files.exists(dest))
        assertEquals(0, Files.list(dest.parent).use { it.count() })
    }

    @Test
    fun theKeyFollowsARedirectOnlyWithinTrustedHosts() {
        on("/first.jar") { http ->
            http.responseHeaders.add("Location", "/second [1].jar")
            http.send(302)
        }
        on("/second") { it.send(200, content) }
        api.download("$base/first.jar", dest, sha1)
        assertEquals(key, keysSeen["/second"])
    }

    @Test
    fun aRedirectToAnotherHostNeverGetsTheKey() {
        // "localhost" is this same server, but not a host the client trusts.
        on("/away.jar") { http ->
            http.responseHeaders.add("Location", "http://localhost:${server.address.port}/other.jar")
            http.send(302)
        }
        on("/other.jar") { it.send(200, content) }
        assertFailsWith<IOException> { api.download("$base/away.jar", dest, sha1) }
        assertNull(keysSeen["/other.jar"])
        assertFailsWith<IOException> { api.download("http://localhost:${server.address.port}/other.jar", dest, sha1) }
        assertNull(keysSeen["/other.jar"])
    }

    @Test
    fun onlyCurseForgesOwnDownloadHostsAreTrusted() {
        fun trusted(url: String) = CurseForgeApi.isCurseForgeDownload(URI(url))
        assertTrue(trusted("https://edge.forgecdn.net/files/1/2/a.jar"))
        assertTrue(trusted("https://mediafilez.forgecdn.net/files/1/2/a.jar"))
        for (url in listOf(
            "http://edge.forgecdn.net/a.jar", "https://edge.forgecdn.net.example.com/a.jar", "https://evilforgecdn.net/a.jar",
            "https://edge.forgecdn.net:8443/a.jar", "https://user@edge.forgecdn.net/a.jar", "https://example.com/forgecdn.net",
        )) assertFalse(trusted(url), url)
    }

    @Test
    fun downloadAddressesKeepTheirEscapesAndGetTheMissingOnes() {
        assertEquals(
            "https://edge.forgecdn.net/files/L_Ender%27s%20Cataclysm.jar",
            Http.encodeIllegal("https://edge.forgecdn.net/files/L_Ender%27s%20Cataclysm.jar"),
        )
        assertEquals("https://x/%5B1.21%5D%20a+b%23%25z%C3%BC.jar", Http.encodeIllegal("https://x/[1.21] a+b#%zü.jar"))
    }

    @Test
    fun theKeyIsTakenOutOfAnotherProgramsEnvironmentInAnyCase() {
        val environment = ProcessBuilder("x").environment()
        environment["lickity_curseforge_api_key"] = "k"
        environment["LICKITY_OTHER"] = "o"
        CurseForgeApi.removeKeyFrom(environment)
        assertTrue(environment.keys.none { it.equals(CurseForgeApi.KEY_VARIABLE, ignoreCase = true) })
        assertEquals("o", environment["LICKITY_OTHER"])
    }

    @Test
    fun aKeyMustBeOneWordOfPlainText() {
        assertTrue(CurseForgeApi.isUsableKey(key))
        for (bad in listOf("", "two words", "line\nbreak", "kéy")) assertFalse(CurseForgeApi.isUsableKey(bad), bad)
    }
}

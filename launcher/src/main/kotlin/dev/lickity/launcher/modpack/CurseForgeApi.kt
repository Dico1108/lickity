package dev.lickity.launcher.modpack

import dev.lickity.launcher.net.ExpectedHash
import dev.lickity.launcher.net.Http
import dev.lickity.launcher.net.HttpStatusException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.net.URI
import java.nio.file.Path

/** A file on CurseForge. */
@Serializable
internal data class RemoteFile(
    val id: Long,
    val modId: Long,
    val fileName: String,
    val fileLength: Long = 0,
    val hashes: List<Hash> = emptyList(),
    /** Null when the author does not let other launchers download the file. */
    val downloadUrl: String? = null,
) {
    @Serializable
    data class Hash(val value: String = "", val algo: Int = 0)

    fun sha1(): String? = hashes.firstOrNull { it.algo == CURSEFORGE_SHA1 }?.value
}

/** A project on CurseForge: a mod, a resource pack, or another kind of content, told apart by [classId]. */
@Serializable
internal data class RemoteProject(
    val id: Long,
    val name: String = "",
    val classId: Int? = null,
    val allowModDistribution: Boolean? = null,
    val links: Links = Links(),
) {
    @Serializable
    data class Links(val websiteUrl: String? = null)
}

/** What an import needs from CurseForge. An interface, so tests can run without the network. */
internal interface CurseForge {
    /** The files with these IDs. A file that CurseForge no longer has is missing from the result. */
    fun files(ids: List<Long>): List<RemoteFile>

    fun projects(ids: List<Long>): List<RemoteProject>

    /** Downloads [url], a [RemoteFile.downloadUrl], to [dest] and checks it. */
    fun download(url: String, dest: Path, expected: ExpectedHash)
}

/**
 * CurseForge's official API, with the player's own key. CurseForge gives each developer a key that may not be shared, so
 * the launcher ships without one. The key is sent only to CurseForge's own hosts, in a header, and never logged.
 */
internal class CurseForgeApi(
    private val key: String,
    private val base: String = "https://api.curseforge.com",
    private val isDownloadHost: (URI) -> Boolean = ::isCurseForgeDownload,
) : CurseForge {
    private val headers = mapOf("x-api-key" to key)

    @Serializable
    private data class Response<T>(val data: T)

    @Serializable
    private data class FilesRequest(val fileIds: List<Long>)

    @Serializable
    private data class ProjectsRequest(val modIds: List<Long>)

    override fun files(ids: List<Long>): List<RemoteFile> = ids.chunked(BATCH).flatMap { batch ->
        val body = curseForgeJson.encodeToString(FilesRequest.serializer(), FilesRequest(batch))
        post("/v1/mods/files", body, RemoteFile.serializer())
    }

    override fun projects(ids: List<Long>): List<RemoteProject> = ids.chunked(BATCH).flatMap { batch ->
        val body = curseForgeJson.encodeToString(ProjectsRequest.serializer(), ProjectsRequest(batch))
        post("/v1/mods", body, RemoteProject.serializer())
    }

    override fun download(url: String, dest: Path, expected: ExpectedHash) {
        val address = try {
            URI(Http.encodeIllegal(url))
        } catch (e: java.net.URISyntaxException) {
            throw IOException("CurseForge gave a download address that cannot be used", e)
        }
        val name = address.path.orEmpty().substringAfterLast('/')
        try {
            retrying { Http.downloadVerified(address, dest, expected, headers, isDownloadHost) }
        } catch (e: HttpStatusException) {
            throw PackException("CurseForge did not send $name (error ${e.status}). Try again later.", e)
        } catch (e: IllegalStateException) {
            throw PackException("$name did not match CurseForge's checksum, so it was not used. Try again.", e)
        }
    }

    private fun <T> post(path: String, body: String, item: KSerializer<T>): List<T> = retrying {
        val resp = Http.postJson(base + path, body, headers)
        if (resp.status == 403) throw PackException(KEY_REFUSED)
        if (resp.status !in 200..299) throw HttpStatusException(resp.status, "HTTP ${resp.status} from CurseForge")
        try {
            curseForgeJson.decodeFromString(Response.serializer(ListSerializer(item)), resp.body).data
        } catch (e: SerializationException) {
            // The cause can quote the response, which is only public mod data.
            throw IOException("CurseForge sent an answer that could not be read", e)
        }
    }

    /**
     * Runs [action] up to [ATTEMPTS] times. A pack has hundreds of files, so one dropped connection must not end the
     * import. A refused key is reported at once. A download can also get a 403, but there it is about the one file.
     */
    private fun <T> retrying(action: () -> T): T {
        for (attempt in 1..ATTEMPTS) {
            try {
                return action()
            } catch (e: HttpStatusException) {
                if (e.status == 401) throw PackException(KEY_REFUSED, e)
                if ((e.status != 429 && e.status < 500) || attempt == ATTEMPTS) throw e
            } catch (e: IOException) {
                if (attempt == ATTEMPTS) throw e
            }
            Thread.sleep(RETRY_MS * attempt)
        }
        error("Unreachable: the last attempt either returns or throws")
    }

    companion object {
        /** The environment variable that can hold the player's key. It is not passed on to other programs. */
        const val KEY_VARIABLE = "LICKITY_CURSEFORGE_API_KEY"

        /** Takes the key out of the [environment] of a program that is about to start. Windows ignores case in these names. */
        fun removeKeyFrom(environment: MutableMap<String, String>) {
            environment.keys.removeIf { it.equals(KEY_VARIABLE, ignoreCase = true) }
        }

        /** IDs asked for in one request. */
        private const val BATCH = 200
        private const val ATTEMPTS = 3
        private const val RETRY_MS = 1000L
        private const val KEY_REFUSED =
            "CurseForge did not accept the API key. Check the key on the Add a modpack page, then try again."
        private val KEY_CHARS = '!'..'~'

        /** True if [key] can be sent as a header: visible ASCII characters only. */
        fun isUsableKey(key: String): Boolean = key.isNotEmpty() && key.all { it in KEY_CHARS }

        /** CurseForge's download servers. The key is not sent anywhere else. */
        internal fun isCurseForgeDownload(url: URI): Boolean {
            val host = url.host?.lowercase() ?: return false
            return url.scheme == "https" && (url.port == -1 || url.port == 443) && url.userInfo == null &&
                (host == "forgecdn.net" || host.endsWith(".forgecdn.net"))
        }
    }
}

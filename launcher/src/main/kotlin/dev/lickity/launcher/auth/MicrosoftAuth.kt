package dev.lickity.launcher.auth

import dev.lickity.launcher.net.Http
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Microsoft sign-in for Minecraft, using the official device-code flow.
 *
 * Chain: device code -> Microsoft access token -> Xbox Live (XBL) -> XSTS -> Minecraft services
 * -> profile. The Azure application must allow public-client (device code) flows and must be
 * approved for Minecraft services access. Mojang has historically required that approval. See
 * docs/AUTH.md.
 */
object MicrosoftAuth {
    private const val DEVICE_CODE_URL = "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode"
    private const val TOKEN_URL = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token"
    private const val XBL_URL = "https://user.auth.xboxlive.com/user/authenticate"
    private const val XSTS_URL = "https://xsts.auth.xboxlive.com/xsts/authorize"
    private const val MC_LOGIN_URL = "https://api.minecraftservices.com/authentication/login_with_xbox"
    private const val MC_PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile"
    private const val MC_ENTITLEMENTS_URL = "https://api.minecraftservices.com/entitlements/mcstore"
    private const val SCOPE = "XboxLive.signin offline_access"

    private val json = Json { ignoreUnknownKeys = true }

    /** An OAuth error code such as invalid_client. Anything else is not shown, because it could be a token or a quote. */
    private val ERROR_CODE = Regex("[a-z_]{1,40}")

    @Serializable
    data class DeviceCode(
        val device_code: String,
        val user_code: String,
        val verification_uri: String,
        val expires_in: Int,
        val interval: Int,
        val message: String? = null,
    ) {
        /** Never print device_code: the token poll sends it, and this object can end up in logs or error text. */
        override fun toString(): String =
            "DeviceCode(user_code=$user_code, verification_uri=$verification_uri, expires_in=$expires_in, interval=$interval)"
    }

    /**
     * Microsoft's tokens after a sign-in. [refreshToken] lets the launcher sign in again later without the player approving.
     * It is null if Microsoft did not return one. Neither token is ever printed.
     */
    class MsaTokens(val accessToken: String, val refreshToken: String?) {
        override fun toString(): String = "MsaTokens(accessToken=<redacted>, refreshToken=${if (refreshToken == null) "none" else "<redacted>"})"
    }

    /** A signed-in Minecraft account, ready to pass to the game. */
    data class Session(val username: String, val uuid: String, val accessToken: String) {
        /** Never print the token: this object can end up in logs or error text. */
        override fun toString(): String = "Session(username=$username, uuid=$uuid, accessToken=<redacted>)"
    }

    /**
     * A failed sign-in step. [reauthRequired] is true when the saved sign-in has expired or was revoked, so the player must
     * approve in the browser again and the saved sign-in should be removed.
     */
    class AuthException(message: String, val reauthRequired: Boolean = false) : RuntimeException(message)

    /** Step 1: ask Microsoft for a device code. The caller shows [DeviceCode.user_code] to the player. */
    fun startDeviceFlow(clientId: String): DeviceCode {
        val resp = Http.postForm(DEVICE_CODE_URL, mapOf("client_id" to clientId, "scope" to SCOPE))
        if (resp.status !in 200..299) throw AuthException("Device code request failed (HTTP ${resp.status})")
        return decodeResponse(DeviceCode.serializer(), resp.body, "starting sign-in")
    }

    /** Step 2: poll until the player approves in the browser, or the code expires. */
    fun pollForMicrosoftToken(clientId: String, code: DeviceCode): MsaTokens {
        val deadline = System.currentTimeMillis() + code.expires_in * 1000L
        var intervalMs = code.interval * 1000L
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(intervalMs)
            val resp = Http.postForm(
                TOKEN_URL,
                mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "client_id" to clientId,
                    "device_code" to code.device_code,
                ),
            )
            val body = parseResponseObject(resp.body, "waiting for approval")
            if (resp.status in 200..299) return tokensFrom(body)
            when (val error = errorCodeOf(body)) {
                "authorization_pending" -> Unit
                "slow_down" -> intervalMs += 5_000L
                "authorization_declined" -> throw AuthException("Sign-in was declined.")
                "expired_token" -> throw AuthException("The sign-in code expired. Try again.")
                else -> throw AuthException(pollFailureMessage(resp.status, error))
            }
        }
        throw AuthException("The sign-in code expired. Try again.")
    }

    /**
     * Gets new Microsoft tokens from the refresh token saved on this computer, without showing the player a sign-in page.
     * Microsoft may return a new refresh token, which replaces the saved one.
     */
    fun refreshMicrosoftToken(clientId: String, refreshToken: String): MsaTokens {
        val resp = Http.postForm(
            TOKEN_URL,
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to clientId,
                "refresh_token" to refreshToken,
                "scope" to SCOPE,
            ),
        )
        val body = parseResponseObject(resp.body, "refreshing the saved sign-in")
        if (resp.status in 200..299) return tokensFrom(body)
        throw refreshFailure(resp.status, body)
    }

    /** Maps a failed refresh to an error. An expired or revoked sign-in needs the player again; other failures may pass. */
    internal fun refreshFailure(status: Int, body: JsonObject): AuthException =
        when (val error = errorCodeOf(body)) {
            "invalid_grant", "interaction_required" -> AuthException("The saved sign-in has expired.", reauthRequired = true)
            else -> AuthException(pollFailureMessage(status, error))
        }

    /** The tokens in a successful token response. A response without a refresh token still signs in, just not for later. */
    internal fun tokensFrom(body: JsonObject): MsaTokens = MsaTokens(
        accessToken = body.getValue("access_token").jsonPrimitive.content,
        refreshToken = (body["refresh_token"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() },
    )

    /** Steps 3–6: exchange the Microsoft token for a Minecraft session. */
    fun completeSignIn(msaToken: String): Session {
        val (xblToken, _) = xboxLive(msaToken)
        val (xstsToken, uhs) = xsts(xblToken)
        val mcToken = minecraftLogin(uhs, xstsToken)
        if (!ownsMinecraft(mcToken)) {
            throw AuthException("This Microsoft account does not own Minecraft Java Edition.")
        }
        val profile = profile(mcToken)
        return Session(username = profile.first, uuid = profile.second, accessToken = mcToken)
    }

    private fun xboxLive(msaToken: String): Pair<String, String> {
        val body = """
            {"Properties":{"AuthMethod":"RPS","SiteName":"user.auth.xboxlive.com","RpsTicket":"d=$msaToken"},
             "RelyingParty":"http://auth.xboxlive.com","TokenType":"JWT"}
        """.trimIndent()
        val resp = Http.postJson(XBL_URL, body)
        if (resp.status !in 200..299) throw AuthException("Xbox Live sign-in failed (HTTP ${resp.status})")
        return tokenAndUhs(resp.body)
    }

    private fun xsts(xblToken: String): Pair<String, String> {
        val body = """
            {"Properties":{"SandboxId":"RETAIL","UserTokens":["$xblToken"]},
             "RelyingParty":"rp://api.minecraftservices.com/","TokenType":"JWT"}
        """.trimIndent()
        val resp = Http.postJson(XSTS_URL, body)
        if (resp.status !in 200..299) {
            // 401 with XErr codes covers unsupported regions and accounts without an Xbox profile.
            throw AuthException("Xbox authorization failed (HTTP ${resp.status}). The account may need an Xbox profile.")
        }
        return tokenAndUhs(resp.body)
    }

    private fun minecraftLogin(uhs: String, xstsToken: String): String {
        val body = """{"identityToken":"XBL3.0 x=$uhs;$xstsToken"}"""
        val resp = Http.postJson(MC_LOGIN_URL, body)
        if (resp.status !in 200..299) throw AuthException("Minecraft login failed (HTTP ${resp.status})")
        return parseResponseObject(resp.body, "signing in to Minecraft").getValue("access_token").jsonPrimitive.content
    }

    /** True if the account has a Minecraft Java Edition entitlement. */
    fun ownsMinecraft(mcToken: String): Boolean {
        val resp = Http.get(MC_ENTITLEMENTS_URL, mapOf("Authorization" to "Bearer $mcToken"))
        if (resp.status !in 200..299) {
            // A failed check is not the same as "no license", so it is reported as a failure.
            throw AuthException("Could not check the Minecraft license (HTTP ${resp.status}). Try again in a few minutes.")
        }
        val items = parseResponseObject(resp.body, "checking the Minecraft license")["items"]?.jsonArray ?: return false
        return items.any { item ->
            val name = item.jsonObject["name"]?.jsonPrimitive?.content.orEmpty()
            name == "game_minecraft" || name == "product_minecraft"
        }
    }

    private fun profile(mcToken: String): Pair<String, String> {
        val resp = Http.get(MC_PROFILE_URL, mapOf("Authorization" to "Bearer $mcToken"))
        if (resp.status == 404) {
            throw AuthException(
                "This Microsoft account has no Minecraft Java Edition profile yet. " +
                    "Open the official Minecraft launcher once to create one, then sign in again.",
            )
        }
        if (resp.status !in 200..299) throw AuthException("Could not load the Minecraft profile (HTTP ${resp.status})")
        val obj: JsonObject = parseResponseObject(resp.body, "loading the Minecraft profile")
        val id = obj.getValue("id").jsonPrimitive.content
        val name = obj.getValue("name").jsonPrimitive.content
        return name to formatUuid(id)
    }

    private fun tokenAndUhs(body: String): Pair<String, String> {
        val obj = parseResponseObject(body, "signing in with Xbox Live")
        val token = obj.getValue("Token").jsonPrimitive.content
        val uhs = obj.getValue("DisplayClaims").jsonObject.getValue("xui").jsonArray[0]
            .jsonObject.getValue("uhs").jsonPrimitive.content
        return token to uhs
    }

    /**
     * Parses a response body as a JSON object. Parser messages can quote the body, and Diagnostics logs exception
     * messages, so the original exception is dropped and only a fixed message is thrown.
     */
    internal fun parseResponseObject(body: String, step: String): JsonObject {
        return try {
            json.parseToJsonElement(body).jsonObject
        } catch (ignored: Exception) {
            throw AuthException(
                "Microsoft sign-in returned a response that could not be read while $step. Try again.",
            )
        }
    }

    /** Microsoft's OAuth error code from a token response, when the value is a plain code such as invalid_client. */
    internal fun errorCodeOf(body: JsonObject): String? =
        (body["error"] as? JsonPrimitive)?.content?.takeIf { ERROR_CODE.matches(it) }

    /**
     * The message for a failed token poll. The OAuth code is shown, because it tells a misconfigured Azure application
     * (invalid_client) apart from a network fault. The response body is never shown, because it can hold a device code.
     */
    internal fun pollFailureMessage(status: Int, errorCode: String?): String =
        if (errorCode == null) {
            "Microsoft sign-in failed (HTTP $status)"
        } else {
            "Microsoft sign-in failed: $errorCode (HTTP $status)"
        }

    /**
     * Decodes a response body as [serializer]'s type. As with [parseResponseObject], the parser's message is not
     * kept, because it can quote the body, and sign-in responses carry codes and tokens.
     */
    internal fun <T> decodeResponse(serializer: DeserializationStrategy<T>, body: String, step: String): T {
        return try {
            json.decodeFromString(serializer, body)
        } catch (ignored: Exception) {
            throw AuthException(
                "Microsoft sign-in returned a response that could not be read while $step. Try again.",
            )
        }
    }

    /** Minecraft returns UUIDs without dashes. The game expects the dashed form. */
    internal fun formatUuid(raw: String): String {
        require(raw.length == 32) { "Unexpected UUID length" }
        return "${raw.substring(0, 8)}-${raw.substring(8, 12)}-${raw.substring(12, 16)}-" +
            "${raw.substring(16, 20)}-${raw.substring(20)}"
    }
}

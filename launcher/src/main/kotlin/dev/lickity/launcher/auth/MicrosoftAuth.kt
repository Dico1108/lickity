package dev.lickity.launcher.auth

import dev.lickity.launcher.net.Http
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

    @Serializable
    data class DeviceCode(
        val device_code: String,
        val user_code: String,
        val verification_uri: String,
        val expires_in: Int,
        val interval: Int,
        val message: String? = null,
    )

    /** A signed-in Minecraft account, ready to pass to the game. */
    data class Session(val username: String, val uuid: String, val accessToken: String) {
        /** Never print the token: this object can end up in logs or error text. */
        override fun toString(): String = "Session(username=$username, uuid=$uuid, accessToken=<redacted>)"
    }

    class AuthException(message: String) : RuntimeException(message)

    /** Step 1: ask Microsoft for a device code. The caller shows [DeviceCode.user_code] to the player. */
    fun startDeviceFlow(clientId: String): DeviceCode {
        val resp = Http.postForm(DEVICE_CODE_URL, mapOf("client_id" to clientId, "scope" to SCOPE))
        if (resp.status !in 200..299) throw AuthException("Device code request failed (HTTP ${resp.status})")
        return json.decodeFromString(DeviceCode.serializer(), resp.body)
    }

    /** Step 2: poll until the player approves in the browser, or the code expires. */
    fun pollForMicrosoftToken(clientId: String, code: DeviceCode): String {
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
            val body = json.parseToJsonElement(resp.body).jsonObject
            if (resp.status in 200..299) {
                return body.getValue("access_token").jsonPrimitive.content
            }
            when (val error = body["error"]?.jsonPrimitive?.content) {
                "authorization_pending" -> Unit
                "slow_down" -> intervalMs += 5_000L
                "authorization_declined" -> throw AuthException("Sign-in was declined.")
                "expired_token" -> throw AuthException("The sign-in code expired. Try again.")
                else -> throw AuthException("Microsoft sign-in failed: ${error ?: "HTTP ${resp.status}"}")
            }
        }
        throw AuthException("The sign-in code expired. Try again.")
    }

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
        return json.parseToJsonElement(resp.body).jsonObject.getValue("access_token").jsonPrimitive.content
    }

    /** True if the account has a Minecraft Java Edition entitlement. */
    fun ownsMinecraft(mcToken: String): Boolean {
        val resp = Http.get(MC_ENTITLEMENTS_URL, mapOf("Authorization" to "Bearer $mcToken"))
        if (resp.status !in 200..299) {
            // A failed check is not the same as "no license", so it is reported as a failure.
            throw AuthException("Could not check the Minecraft license (HTTP ${resp.status}). Try again in a few minutes.")
        }
        val items = json.parseToJsonElement(resp.body).jsonObject["items"]?.jsonArray ?: return false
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
        val obj: JsonObject = json.parseToJsonElement(resp.body).jsonObject
        val id = obj.getValue("id").jsonPrimitive.content
        val name = obj.getValue("name").jsonPrimitive.content
        return name to formatUuid(id)
    }

    private fun tokenAndUhs(body: String): Pair<String, String> {
        val obj = json.parseToJsonElement(body).jsonObject
        val token = obj.getValue("Token").jsonPrimitive.content
        val uhs = obj.getValue("DisplayClaims").jsonObject.getValue("xui").jsonArray[0]
            .jsonObject.getValue("uhs").jsonPrimitive.content
        return token to uhs
    }

    /** Minecraft returns UUIDs without dashes. The game expects the dashed form. */
    internal fun formatUuid(raw: String): String {
        require(raw.length == 32) { "Unexpected UUID length" }
        return "${raw.substring(0, 8)}-${raw.substring(8, 12)}-${raw.substring(12, 16)}-" +
            "${raw.substring(16, 20)}-${raw.substring(20)}"
    }
}

package dev.lickity.launcher.auth

import dev.lickity.launcher.auth.MicrosoftAuth.AuthException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class RefreshTokenTests {
    private fun body(json: String): JsonObject = Json.parseToJsonElement(json).let { it as JsonObject }

    @Test
    fun aTokenResponseKeepsTheRefreshToken() {
        val tokens = MicrosoftAuth.tokensFrom(body("""{"access_token":"a1","refresh_token":"r1","expires_in":3600}"""))
        assertEquals("a1", tokens.accessToken)
        assertEquals("r1", tokens.refreshToken)
    }

    @Test
    fun aResponseWithoutARefreshTokenStillGivesAnAccessToken() {
        val tokens = MicrosoftAuth.tokensFrom(body("""{"access_token":"a1"}"""))
        assertEquals("a1", tokens.accessToken)
        assertNull(tokens.refreshToken)
    }

    @Test
    fun aBlankRefreshTokenIsTreatedAsMissing() {
        assertNull(MicrosoftAuth.tokensFrom(body("""{"access_token":"a1","refresh_token":"  "}""")).refreshToken)
    }

    @Test
    fun anExpiredOrRevokedSignInAsksForApprovalAgain() {
        for (error in listOf("invalid_grant", "interaction_required")) {
            val failure = MicrosoftAuth.refreshFailure(400, body("""{"error":"$error"}"""))
            assertTrue(failure.reauthRequired, "$error should ask the player to approve again")
        }
    }

    @Test
    fun otherFailuresKeepTheSavedSignIn() {
        val failure = MicrosoftAuth.refreshFailure(503, body("""{"error":"temporarily_unavailable"}"""))
        assertFalse(failure.reauthRequired)
        assertFalse(MicrosoftAuth.refreshFailure(500, body("""{}""")).reauthRequired)
    }

    @Test
    fun tokensAreNotPrintedInFullByAnyToString() {
        val tokens = MicrosoftAuth.MsaTokens("secret-access", "secret-refresh")
        val text = tokens.toString()
        assertFalse(text.contains("secret-access"))
        assertFalse(text.contains("secret-refresh"))
        assertTrue(AuthException("x", reauthRequired = true).reauthRequired)
    }
}

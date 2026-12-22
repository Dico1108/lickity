package dev.lickity.launcher

import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.auth.MicrosoftAuth.AuthException
import dev.lickity.launcher.net.Http
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthParseTests {
    @Test
    fun unreadableBodyThrowsWithoutEchoingTheBody() {
        val thrown = assertFailsWith<AuthException> {
            MicrosoftAuth.parseResponseObject("not json", "testing")
        }
        assertFalse(thrown.message.orEmpty().contains("not json"), "the message echoed the response body")
        assertNull(thrown.cause, "the parser exception must not be kept as the cause")
    }

    @Test
    fun jsonObjectBodyCanBeRead() {
        val obj = MicrosoftAuth.parseResponseObject("""{"a":1}""", "testing")
        assertEquals(1, obj.getValue("a").jsonPrimitive.int)
    }

    @Test
    fun deviceCodeBodyThatCannotBeReadDoesNotEchoItself() {
        val thrown = assertFailsWith<AuthException> {
            MicrosoftAuth.decodeResponse(MicrosoftAuth.DeviceCode.serializer(), "{\"device_code\":\"SECRET123\"", "testing")
        }
        assertFalse(thrown.message.orEmpty().contains("SECRET123"), "the message echoed the response body")
        assertNull(thrown.cause, "the parser exception must not be kept as the cause")
    }

    @Test
    fun resultToStringDoesNotShowTheBody() {
        val text = Http.Result(200, "{\"access_token\":\"SECRET123\"}").toString()
        assertFalse(text.contains("SECRET123"), "toString showed the body: $text")
        assertTrue(text.contains("200"), "toString should keep the status: $text")
    }

    @Test
    fun deviceCodeToStringDoesNotShowTheDeviceCode() {
        val code = MicrosoftAuth.DeviceCode("SECRET_DEVICE", "ABCD-1234", "https://microsoft.com/devicelogin", 900, 5)
        val text = code.toString()
        assertFalse(text.contains("SECRET_DEVICE"), "toString showed device_code: $text")
        assertTrue(text.contains("ABCD-1234"), "toString should keep the user code: $text")
    }

    @Test
    fun pollFailureNamesTheOAuthErrorCodeButNotTheDescription() {
        val body = MicrosoftAuth.parseResponseObject(
            """{"error":"invalid_client","error_description":"SECRET_DESCRIPTION"}""",
            "testing",
        )
        val message = MicrosoftAuth.pollFailureMessage(401, MicrosoftAuth.errorCodeOf(body))
        assertEquals("Microsoft sign-in failed: invalid_client (HTTP 401)", message)
        assertFalse(message.contains("SECRET_DESCRIPTION"), "the message showed the description: $message")
    }

    @Test
    fun errorCodeIgnoresObjectsAndTextThatIsNotACode() {
        val asObject = MicrosoftAuth.parseResponseObject("""{"error":{"nested":"x"}}""", "testing")
        assertNull(MicrosoftAuth.errorCodeOf(asObject))
        val notACode = MicrosoftAuth.parseResponseObject("""{"error":"Some Text With Spaces"}""", "testing")
        assertNull(MicrosoftAuth.errorCodeOf(notACode))
        assertEquals("Microsoft sign-in failed (HTTP 400)", MicrosoftAuth.pollFailureMessage(400, null))
    }
}

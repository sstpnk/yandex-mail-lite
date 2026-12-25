package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class YandexOAuthTest {
    private val attempt = OAuthAttempt("testClient", "person@example.invalid", "test-verifier-for-request", "test-state", 1000)
    private fun parameters(text: String): Map<String, String> = text.split('&').associate { item ->
        val pair = item.split('=', limit = 2)
        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair[1], "UTF-8")
    }

    @Test fun authorizationUsesRegisteredVerificationPageAndPkce() {
        val url = URI(YandexOAuth.authorizationUrl(attempt))
        val params = parameters(url.rawQuery)
        assertEquals("https", url.scheme)
        assertEquals("oauth.yandex.ru", url.host)
        assertEquals("/authorize", url.path)
        assertEquals("code", params["response_type"])
        assertEquals("https://oauth.yandex.ru/verification_code", params["redirect_uri"])
        assertEquals(attempt.clientId, params["client_id"])
        assertEquals(attempt.email, params["login_hint"])
        assertEquals(attempt.state, params["state"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals(YandexOAuth.challenge(attempt.verifier), params["code_challenge"])
        assertFalse(url.toString().contains(attempt.verifier))
    }
    @Test fun pkceMatchesRfc7636Example() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            YandexOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }
    @Test fun tokenRequestUsesVerifierWithoutClientSecret() {
        val params = parameters(YandexOAuth.tokenForm(attempt, " 1234567 "))
        assertEquals(setOf("grant_type", "client_id", "code", "code_verifier"), params.keys)
        assertEquals("authorization_code", params["grant_type"])
        assertEquals(attempt.verifier, params["code_verifier"])
        assertEquals("1234567", params["code"])
    }
    @Test fun pastedCallbackUsesMatchingState() {
        assertEquals("1234567", YandexOAuth.code("https://oauth.yandex.ru/verification_code?code=1234567&state=test-state", attempt))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsCodeFromAnotherSession() {
        YandexOAuth.code("https://oauth.yandex.ru/verification_code?code=1234567&state=other", attempt)
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsForeignCallbackHost() {
        YandexOAuth.code("https://oauth.yandex.ru.example.invalid/verification_code?code=1234567&state=test-state", attempt)
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsCallbackUserInfo() {
        YandexOAuth.code("https://name@oauth.yandex.ru/verification_code?code=1234567&state=test-state", attempt)
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsDuplicateCallbackParameters() {
        YandexOAuth.code("https://oauth.yandex.ru/verification_code?code=1234567&state=test-state&state=other", attempt)
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsTokenFragments() {
        YandexOAuth.code("https://oauth.yandex.ru/verification_code#access_token=not-a-real-token", attempt)
    }
    @Test fun acceptsManuallyCopiedCode() { assertEquals("1234567", YandexOAuth.code(" 1234567\n", attempt)) }
    @Test fun pendingSessionExpiresAndIsBoundToClient() {
        assertTrue(attempt.isCurrent("testClient", 1001))
        assertFalse(attempt.isCurrent("otherClient", 1001))
        assertFalse(attempt.isCurrent("testClient", 999))
        assertFalse(attempt.isCurrent("testClient", 1000 + 30 * 60 * 1000))
    }
    @Test fun newAttemptsHaveIndependentStateAndVerifier() {
        val first = YandexOAuth.begin("testClient", attempt.email)
        val second = YandexOAuth.begin("testClient", attempt.email)
        assertEquals(43, first.verifier.length)
        assertNotEquals(first.verifier, first.state)
        assertNotEquals(first.verifier, second.verifier)
        assertNotEquals(first.state, second.state)
        assertFalse(first.toString().contains(first.verifier))
    }
    @Test fun successfulExchangeKeepsMailAddressWithoutProfilePermission() {
        val account = YandexOAuth.tokenResponse(200, """{"access_token":"synthetic-token","token_type":"bearer","expires_in":3600}""", attempt.email, 1000)
        assertEquals(attempt.email, account.email)
        assertEquals("synthetic-token", account.secret)
        assertEquals(3601000, account.expiresAt)
        assertTrue(account.oauth)
        assertFalse(account.toString().contains("synthetic-token"))
    }
    @Test fun tokenErrorsDoNotExposeServerDescriptions() {
        try {
            YandexOAuth.tokenResponse(400, """{"error":"invalid_grant","error_description":"sensitive-response"}""", attempt.email)
            fail("Expected a rejected code")
        } catch (error: IllegalStateException) {
            assertTrue(error.message!!.contains("Код неверный"))
            assertFalse(error.message!!.contains("sensitive-response"))
        }
    }
    @Test(expected = IllegalStateException::class) fun rejectsRedirectResponseWithToken() {
        YandexOAuth.tokenResponse(302, """{"access_token":"synthetic-token","token_type":"bearer","expires_in":3600}""", attempt.email)
    }
    @Test(expected = IllegalStateException::class) fun rejectsMissingTokenLifetime() {
        YandexOAuth.tokenResponse(200, """{"access_token":"synthetic-token","token_type":"bearer"}""", attempt.email)
    }
    @Test(expected = IllegalStateException::class) fun rejectsWrongTokenType() {
        YandexOAuth.tokenResponse(200, """{"access_token":"synthetic-token","token_type":"other","expires_in":3600}""", attempt.email)
    }
    @Test(expected = IllegalStateException::class) fun rejectsInvalidResponseBody() {
        YandexOAuth.tokenResponse(200, "not-json", attempt.email)
    }
}

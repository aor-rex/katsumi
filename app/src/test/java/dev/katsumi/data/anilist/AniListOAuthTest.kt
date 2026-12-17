package dev.katsumi.data.anilist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AniListOAuthTest {
    @Test
    fun W4O1_parsesTokenFromRedirectFragment() {
        val result = AniListOAuth.parseRedirect(
            "katsumi://oauth/anilist#access_token=abc123&token_type=Bearer&expires_in=2592000",
        )
        assertTrue(result is AniListOAuth.Redirect.Token)
        val token = result as AniListOAuth.Redirect.Token
        assertEquals("abc123", token.accessToken)
        assertEquals(2592000L, token.expiresInSeconds)
    }

    @Test
    fun W4O2_deniedAndInvalidRedirects() {
        assertEquals(
            AniListOAuth.Redirect.Denied,
            AniListOAuth.parseRedirect("katsumi://oauth/anilist#error=access_denied"),
        )
        assertEquals(AniListOAuth.Redirect.Invalid, AniListOAuth.parseRedirect("katsumi://oauth/anilist"))
        assertEquals(AniListOAuth.Redirect.Invalid, AniListOAuth.parseRedirect(""))
        assertEquals(AniListOAuth.Redirect.Invalid, AniListOAuth.parseRedirect("katsumi://oauth/anilist#token_type=Bearer"))
        // token delivered in the query part instead of the fragment still parses
        val queryToken = AniListOAuth.parseRedirect("katsumi://oauth/anilist?access_token=q1&expires_in=60")
        assertEquals(AniListOAuth.Redirect.Token("q1", 60L), queryToken)
    }

    @Test
    fun W4O3_authorizeUrlUsesClientIdAndImplicitGrant() {
        val url = AniListOAuth.authorizeUrl()
        assertTrue(url.startsWith("https://anilist.co/api/v2/oauth/authorize?"))
        assertTrue(url.contains("client_id=60427"))
        assertTrue(url.contains("response_type=token"))
        assertEquals("katsumi://oauth/anilist", AniListOAuth.REDIRECT_URI)
    }

    @Test
    fun W4O4_sessionExpiry() {
        val noExpiry = AniListSession("t", null)
        assertFalse(noExpiry.isExpired(Long.MAX_VALUE))
        val session = AniListSession("t", expiresAtMs = 1_000L)
        assertFalse(session.isExpired(999L))
        assertTrue(session.isExpired(1_000L))
        assertTrue(session.isExpired(5_000L))
    }
}

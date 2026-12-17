package dev.katsumi.data.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Wave 4 self-update check against GitHub Releases with a mocked HTTP engine. */
class UpdateCheckerTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private fun releaseJson(
        tag: String,
        notes: String = "Fixes",
        prerelease: Boolean = false,
        draft: Boolean = false,
        withApk: Boolean = true,
    ): String {
        val apk = if (withApk) {
            """{"name":"katsumi-$tag.apk","browser_download_url":"https://dl/katsumi-$tag.apk","size":12345},"""
        } else {
            ""
        }
        return """{"tag_name":"$tag","body":"$notes","prerelease":$prerelease,"draft":$draft,"assets":[$apk{"name":"app.apk.blockmap","browser_download_url":"https://dl/blockmap","size":1}]}"""
    }

    private fun checker(
        onGet: (url: String) -> Pair<String, HttpStatusCode>,
    ): Pair<UpdateChecker, MutableList<String>> {
        val urls = mutableListOf<String>()
        val engine = MockEngine { request ->
            urls += request.url.toString()
            val (text, status) = onGet(request.url.toString())
            respond(content = text, status = status, headers = jsonHeaders)
        }
        val http = HttpClient(engine) { expectSuccess = false }
        return UpdateChecker(http = http) to urls
    }

    @Test
    fun W4U1_latestNewerReleaseReturnsInfoWithNotesAndApk() = runTest {
        val (checker, urls) = checker { releaseJson("v0.2.0", notes = "Wave 4") to HttpStatusCode.OK }
        val info = checker.check("0.1.0-alpha", includePrereleases = false)
        assertNotNull(info)
        assertEquals("v0.2.0", info!!.version)
        assertEquals("Wave 4", info.notes)
        assertEquals("https://dl/katsumi-v0.2.0.apk", info.apkUrl)
        assertEquals("katsumi-v0.2.0.apk", info.apkName)
        assertEquals(12345L, info.sizeBytes)
        assertFalse(info.prerelease)
        assertTrue(urls.single().endsWith("/releases/latest"))
    }

    @Test
    fun W4U2_sameOrOlderOrDraftReturnsNull() = runTest {
        assertNull(checker { releaseJson("v0.1.0") to HttpStatusCode.OK }.first.check("0.1.0", false))
        assertNull(checker { releaseJson("v0.0.9") to HttpStatusCode.OK }.first.check("0.1.0", false))
        assertNull(checker { releaseJson("v0.3.0", draft = true) to HttpStatusCode.OK }.first.check("0.1.0", false))
    }

    @Test
    fun W4U3_prereleaseIgnoredUnlessOptedIn() = runTest {
        // opt-in false: /latest (stable channel) returns 0.2.0
        val (stableChecker, stableUrls) = checker { releaseJson("v0.2.0") to HttpStatusCode.OK }
        val stable = stableChecker.check("0.1.0", includePrereleases = false)
        assertEquals("v0.2.0", stable?.version)
        assertFalse(stable!!.prerelease)
        assertTrue(stableUrls.single().endsWith("/releases/latest"))

        // opt-in true: list endpoint, first newer release (a pre-release) wins
        val listJson = "[${releaseJson("v0.3.0-beta", prerelease = true)},${releaseJson("v0.2.0")}]"
        val (preChecker, preUrls) = checker { listJson to HttpStatusCode.OK }
        val pre = preChecker.check("0.1.0", includePrereleases = true)
        assertEquals("v0.3.0-beta", pre?.version)
        assertTrue(pre!!.prerelease)
        assertTrue(preUrls.single().contains("/releases?per_page=10"))

        // opt-in true but the newest release in the list is not newer than current -> null
        val (old, _) = checker { "[${releaseJson("v0.2.0")}]" to HttpStatusCode.OK }
        assertNull(old.check("0.2.0", includePrereleases = true))
    }

    @Test
    fun W4U4_noApkAssetReturnsNull() = runTest {
        val (checker, _) = checker { releaseJson("v0.2.0", withApk = false) to HttpStatusCode.OK }
        assertNull(checker.check("0.1.0", false))
    }

    @Test
    fun W4U5_errorsAreSilentReturnsNull() = runTest {
        // non-2xx
        assertNull(checker { "{\"message\":\"Not Found\"}" to HttpStatusCode.NotFound }.first.check("0.1.0", false))
        assertNull(checker { "boom" to HttpStatusCode.InternalServerError }.first.check("0.1.0", false))
        // malformed JSON
        assertNull(checker { "<html>not json</html>" to HttpStatusCode.OK }.first.check("0.1.0", false))
        // network error
        val engine = MockEngine { throw IOException("offline") }
        val http = HttpClient(engine) { expectSuccess = false }
        assertNull(UpdateChecker(http = http).check("0.1.0", false))
        assertNull(UpdateChecker(http = http).check("0.1.0", true))
    }
}

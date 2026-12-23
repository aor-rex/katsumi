package dev.katsumi.data.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.onDownload
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.copyTo
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.channels.Channels

/** One available GitHub release update. */
data class UpdateInfo(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    val sizeBytes: Long = 0L,
    val prerelease: Boolean = false,
)

@Serializable
private data class GitHubAsset(
    val name: String = "",
    val browser_download_url: String = "",
    val size: Long = 0L,
)

@Serializable
private data class GitHubRelease(
    val tag_name: String = "",
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAsset>? = null,
)

/**
 * Self-update check against GitHub Releases (Wave 4).
 *  - stable channel: `releases/latest`;
 *  - pre-release opt-in: `releases?per_page=10`, first non-draft release newer
 *    than [currentVersion];
 *  - compares tagName vs VERSION_NAME via [UpdateVersion];
 *  - **silent on any failure** (offline, non-2xx, malformed JSON, no APK
 *    asset) -> returns null, never throws.
 */
class UpdateChecker(
    private val http: HttpClient = defaultHttpClient(),
    private val releasesUrl: String = DEFAULT_RELEASES_URL,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false },
) {
    suspend fun check(currentVersion: String, includePrereleases: Boolean): UpdateInfo? {
        val url = if (includePrereleases) "$releasesUrl?per_page=10" else "$releasesUrl/latest"
        val text = try {
            val response = http.get(url) {
                header(HttpHeaders.Accept, "application/vnd.github+json")
                header(HttpHeaders.UserAgent, "Katsumi")
            }
            if (!response.status.isSuccess()) return null
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return try {
            val releases: List<GitHubRelease> = if (includePrereleases) {
                json.decodeFromString(ListSerializer(GitHubRelease.serializer()), text)
            } else {
                listOf(json.decodeFromString(GitHubRelease.serializer(), text))
            }
            val candidate = releases
                .filter { !it.draft }
                .firstOrNull { UpdateVersion.isNewer(it.tag_name, currentVersion) }
                ?: return null
            val asset = candidate.assets.orEmpty().firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
                ?: return null
            UpdateInfo(
                version = candidate.tag_name,
                notes = candidate.body.orEmpty(),
                apkUrl = asset.browser_download_url,
                apkName = asset.name,
                sizeBytes = asset.size,
                prerelease = candidate.prerelease || UpdateVersion.isPrerelease(candidate.tag_name),
            )
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        const val DEFAULT_RELEASES_URL = "https://api.github.com/repos/aor-rex/katsumi/releases"

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            expectSuccess = false
            // A stalled release download must fail and be retried, not hang
            // forever with the UI stuck on "Downloading 0%".
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 30_000
                requestTimeoutMillis = 10 * 60_000
            }
        }
    }
}

/** Downloads the release APK into the app cache; returns null silently on failure. */
class UpdateDownloader(
    private val http: HttpClient = UpdateChecker.defaultHttpClient(),
) {
    suspend fun download(
        info: UpdateInfo,
        dest: File,
        onProgress: (Float) -> Unit = {},
    ): File? {
        return try {
            // The streaming API (prepareGet + execute), not a plain get: the
            // response body is consumed inside the block through copyTo, the
            // path Ktor supports for large downloads.
            http.prepareGet(info.apkUrl) {
                header(HttpHeaders.UserAgent, "Katsumi")
                onDownload { bytesSentTotal, contentLength ->
                    if (contentLength != null && contentLength > 0L) {
                        onProgress((bytesSentTotal.toFloat() / contentLength).coerceIn(0f, 1f))
                    }
                }
            }.execute { response ->
                if (!response.status.isSuccess()) return@execute null
                dest.parentFile?.mkdirs()
                dest.outputStream().use { out ->
                    response.bodyAsChannel().copyTo(Channels.newChannel(out))
                }
                if (dest.length() <= 0L) {
                    dest.delete()
                    null
                } else {
                    onProgress(1f)
                    dest
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { dest.delete() }
            null
        }
    }
}

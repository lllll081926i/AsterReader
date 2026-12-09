package com.example.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class UpdateAsset(val version: String, val name: String, val url: String, val size: Long)

data class UpdateCheckState(
    val loading: Boolean = false,
    val message: String? = null,
    val openReleases: Boolean = false,
    val asset: UpdateAsset? = null,
    val releaseNotes: String = ""
)

/** 匿名查询正式 Release，不携带云端账号或仓库凭据。 */
class GitHubUpdateRepository(private val clientFactory: () -> OkHttpClient = {
        AsterHttpClient.newBuilder()
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS).build()
    }) {
    private val client by lazy(clientFactory)
    @Volatile private var cachedResponse: Pair<String, String>? = null

    suspend fun check(currentVersion: String): UpdateCheckState = withContext(Dispatchers.IO) {
        val snapshot = cachedResponse
        val builder = Request.Builder().url("https://api.github.com/repos/lllll081926i/AsterReader/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "AsterReader/$currentVersion (Android)")
            .header("X-GitHub-Api-Version", "2026-03-10")
        snapshot?.first?.let { builder.header("If-None-Match", it) }
        val request = builder.build()
        val call = client.newCall(request)
        coroutineScope {
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try { call.execute().use { response ->
                when (response.code) {
                    304 -> snapshot?.second?.let { parseRelease(it, currentVersion) }
                        ?: UpdateCheckState(message = "已是最新版本")
                    404 -> UpdateCheckState(message = "GitHub 上还没有发布版本", openReleases = true)
                    403, 429 -> UpdateCheckState(message = "GitHub 暂时限制访问，请稍后重试", openReleases = true)
                    200 -> {
                        val body = requireNotNull(response.body)
                        val source = body.source()
                        require(!source.request(MAX_RESPONSE_BYTES + 1L))
                        val payload = source.readUtf8()
                        response.header("ETag")?.takeIf(String::isNotBlank)?.let { etag ->
                            cachedResponse = etag to payload
                        }
                        parseRelease(payload, currentVersion)
                    }
                    else -> UpdateCheckState(message = "检查失败，请稍后重试", openReleases = true)
                }
            } } finally { cancellation.cancel() }
        }
    }

    companion object {
        const val RELEASES_URL = "https://github.com/lllll081926i/AsterReader/releases"
        private const val MAX_RESPONSE_BYTES = 256 * 1024
        private val APK_NAME_REGEX = Regex("[A-Za-z0-9._-]+\\.apk", RegexOption.IGNORE_CASE)
        private val VERSION_REGEX = Regex("^[vV]?(\\d+(?:\\.\\d+){2,3})$")
        private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        private val ABI_REGEXES = (KNOWN_ABIS + "universal").associateWith { abi ->
            Regex("(^|[-_])${Regex.escape(abi)}([-_.]|$)", RegexOption.IGNORE_CASE)
        }

        internal fun parseRelease(json: String, currentVersion: String,
            supportedAbis: List<String> = android.os.Build.SUPPORTED_ABIS.toList()): UpdateCheckState {
            val release = JSONObject(json)
            require(!release.optBoolean("draft") && !release.optBoolean("prerelease"))
            val tag = release.getString("tag_name")
            require(tag.isNotBlank() && tag.length <= 80)
            val latest = versionParts(tag)
            val current = versionParts(currentVersion)
            if (latest == null || current == null) return UpdateCheckState(message = "最新发布：$tag，请核对版本", openReleases = true)
            val maxLen = maxOf(latest.size, current.size)
            val comparison = (0 until maxLen)
                .map { (latest.getOrElse(it) { 0L }) to (current.getOrElse(it) { 0L }) }
                .firstOrNull { it.first != it.second }
            return if (comparison != null && comparison.first > comparison.second) {
                val notes = release.optString("body", "").trim().take(2000)
                UpdateCheckState(message = "发现新版本 $tag", openReleases = true,
                    asset = selectAsset(release, tag, supportedAbis), releaseNotes = notes)
            } else UpdateCheckState(message = "已是最新版本")
        }

        private fun selectAsset(release: JSONObject, tag: String, abis: List<String>): UpdateAsset? {
            val assets = release.optJSONArray("assets") ?: return null
            val candidates = (0 until assets.length()).mapNotNull { index ->
                val item = assets.optJSONObject(index) ?: return@mapNotNull null
                val name = item.optString("name")
                val url = item.optString("browser_download_url")
                val uri = android.net.Uri.parse(url)
                val size = item.optLong("size")
                if (!APK_NAME_REGEX.matches(name) || size <= 0 || uri.scheme != "https" ||
                    uri.host != "github.com" || uri.port != -1 || uri.userInfo != null ||
                    uri.query != null || uri.fragment != null ||
                    uri.path != "/lllll081926i/AsterReader/releases/download/$tag/$name" ||
                    uri.lastPathSegment != name) null else UpdateAsset(tag, name, url, size)
            }
            val matched = (abis.filter { it in KNOWN_ABIS } + "universal")
                .firstNotNullOfOrNull { abi ->
                    val pattern = ABI_REGEXES.getValue(abi)
                    candidates.firstOrNull { pattern.containsMatchIn(it.name) }
                }
            if (matched != null) return matched
            return candidates.firstOrNull { candidate ->
                KNOWN_ABIS.none { abi -> ABI_REGEXES.getValue(abi).containsMatchIn(candidate.name) }
            }
        }

        private fun versionParts(value: String): List<Long>? {
            val match = VERSION_REGEX.matchEntire(value) ?: return null
            return match.groupValues[1].split('.').map { it.toLongOrNull() ?: return null }
        }
    }
}

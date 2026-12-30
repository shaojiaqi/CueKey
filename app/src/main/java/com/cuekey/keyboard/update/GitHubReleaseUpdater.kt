package com.cuekey.keyboard.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val htmlUrl: String,
    val releaseNotes: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * Rigorous semantic version parser and comparator supporting tags like "v2.1.0", "2.1.0",
 * "2.1", and pre-release suffixes ("2.1.0-beta.1" < "2.1.0").
 */
object SemVerComparator {

    private data class ParsedSemVer(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preRelease: String
    )

    private val semVerRegex = Regex("^[vV]?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:-([0-9A-Za-z.-]+))?(?:\\+.*)?$")

    fun normalizeVersion(raw: String): String = raw.trim().removePrefix("v").removePrefix("V")

    private fun parse(raw: String): ParsedSemVer? {
        val m = semVerRegex.matchEntire(raw.trim()) ?: return null
        val major = m.groupValues[1].toIntOrNull() ?: return null
        val minor = m.groupValues[2].toIntOrNull() ?: 0
        val patch = m.groupValues[3].toIntOrNull() ?: 0
        val pre = m.groupValues[4]
        return ParsedSemVer(major, minor, patch, pre)
    }

    /**
     * Returns > 0 if versionA > versionB, 0 if equal, < 0 if versionA < versionB.
     */
    fun compare(versionA: String, versionB: String): Int {
        val a = parse(versionA)
        val b = parse(versionB)
        if (a == null && b == null) return normalizeVersion(versionA).compareTo(normalizeVersion(versionB))
        if (a == null) return -1
        if (b == null) return 1

        if (a.major != b.major) return a.major.compareTo(b.major)
        if (a.minor != b.minor) return a.minor.compareTo(b.minor)
        if (a.patch != b.patch) return a.patch.compareTo(b.patch)

        // Release version (no pre-release) > pre-release version
        if (a.preRelease.isEmpty() && b.preRelease.isEmpty()) return 0
        if (a.preRelease.isEmpty()) return 1
        if (b.preRelease.isEmpty()) return -1
        return a.preRelease.compareTo(b.preRelease)
    }

    fun isNewer(remoteVersion: String, currentVersion: String): Boolean {
        return compare(remoteVersion, currentVersion) > 0
    }
}

/**
 * 6-hour throttle guard for silent startup update checks.
 */
object UpdateThrottle {
    const val DEFAULT_SILENT_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

    fun shouldRunSilentCheck(
        lastCheckMs: Long,
        nowMs: Long,
        intervalMs: Long = DEFAULT_SILENT_CHECK_INTERVAL_MS
    ): Boolean {
        if (lastCheckMs <= 0L) return true
        return (nowMs - lastCheckMs) >= intervalMs
    }
}

/**
 * Read-only GitHub Releases latest-version checker for shaojiaqi/CueKey.
 */
class GitHubReleaseUpdater(
    private val httpClient: OkHttpClient = defaultClient(),
    private val apiUrl: String = DEFAULT_LATEST_RELEASE_API_URL
) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun checkLatestRelease(
        currentVersion: String,
        mirrorPrefix: String = ""
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val hint = when (response.code) {
                        403, 429 -> "GitHub API 请求频率受限（HTTP ${response.code}），请稍后再试"
                        404 -> "尚未找到已发布的 Release（HTTP 404）"
                        else -> "检查更新失败（HTTP ${response.code}）"
                    }
                    return@withContext UpdateCheckResult.Error(hint)
                }

                val parsed = parseLatestReleaseJson(rawBody, mirrorPrefix)
                    ?: return@withContext UpdateCheckResult.Error("未在最新 Release 中找到可下载的 APK 安装包")

                if (SemVerComparator.isNewer(parsed.versionName, currentVersion)) {
                    UpdateCheckResult.UpdateAvailable(parsed)
                } else {
                    UpdateCheckResult.UpToDate(
                        currentVersion = SemVerComparator.normalizeVersion(currentVersion),
                        latestVersion = parsed.versionName
                    )
                }
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("无法连接 GitHub 检查更新：${e.message ?: "网络异常"}")
        }
    }

    fun parseLatestReleaseJson(rawJson: String, mirrorPrefix: String = ""): ReleaseInfo? {
        val root = try {
            json.parseToJsonElement(rawJson).jsonObject
        } catch (_: Exception) {
            return null
        }

        val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (tagName.isEmpty()) return null
        val versionName = SemVerComparator.normalizeVersion(tagName)
        val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val body = root["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val assets = root["assets"]?.jsonArray ?: return null
        val apkAsset = assets.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
            .firstOrNull { asset ->
                val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()
            } ?: return null

        val apkName = apkAsset["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawDownloadUrl = apkAsset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val apkSize = apkAsset["size"]?.jsonPrimitive?.longOrNull ?: 0L

        return ReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            htmlUrl = htmlUrl,
            releaseNotes = body,
            apkName = apkName,
            apkDownloadUrl = applyMirrorPrefix(rawDownloadUrl, mirrorPrefix),
            apkSizeBytes = apkSize
        )
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/shaojiaqi/CueKey/releases/latest"
        const val USER_AGENT = "CueKey-Android"

        fun applyMirrorPrefix(downloadUrl: String, mirrorPrefix: String): String {
            val cleanUrl = downloadUrl.trim()
            val cleanPrefix = mirrorPrefix.trim()
            if (cleanPrefix.isEmpty()) return cleanUrl
            val normalizedPrefix = if (cleanPrefix.endsWith("/")) cleanPrefix else "$cleanPrefix/"
            if (cleanUrl.startsWith(normalizedPrefix, ignoreCase = true)) return cleanUrl
            return normalizedPrefix + cleanUrl
        }

        private fun defaultClient(): OkHttpClient = com.cuekey.keyboard.core.SharedHttpClients.apiClient
            .newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

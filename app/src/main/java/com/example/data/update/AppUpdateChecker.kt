package com.example.data.update

import com.example.BuildConfig
import com.example.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        return when {
            preRelease == null && other.preRelease == null -> 0
            preRelease == null -> 1 // stable > pre-release
            other.preRelease == null -> -1
            else -> comparePreRelease(preRelease, other.preRelease)
        }
    }

    private fun comparePreRelease(left: String, right: String): Int {
        val leftParts = left.split('.')
        val rightParts = right.split('.')
        val minLen = minOf(leftParts.size, rightParts.size)
        for (i in 0 until minLen) {
            val l = leftParts[i]
            val r = rightParts[i]
            if (l == r) continue
            val lNum = l.toLongOrNull()
            val rNum = r.toLongOrNull()
            return when {
                lNum != null && rNum != null -> lNum.compareTo(rNum)
                lNum != null -> -1 // numeric identifiers always have lower precedence than non-numeric
                rNum != null -> 1
                else -> l.compareTo(r)
            }
        }
        return leftParts.size.compareTo(rightParts.size)
    }

    override fun toString(): String =
        if (preRelease.isNullOrBlank()) "$major.$minor.$patch" else "$major.$minor.$patch-$preRelease"

    companion object {
        private val SEMVER_REGEX = Regex("""^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z.-]+))?$""")

        fun parse(raw: String): SemVer? {
            val match = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            val pre = match.groupValues[4].takeIf { it.isNotBlank() }
            return SemVer(major, minor, patch, pre)
        }
    }
}

sealed interface UpdateCheckResult {
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class UpdateAvailable(
        val currentVersion: String,
        val latestVersion: String,
        val releaseNotes: String,
        val releaseUrl: String
    ) : UpdateCheckResult
    data object NotConfigured : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

class ReleaseFeedNotFoundException(
    message: String = "No published GitHub Releases found yet"
) : IllegalStateException(message)

fun interface ReleaseFeedFetcher {
    fun fetchLatestReleaseJson(apiUrl: String): String
}

private data class ResolvedReleaseCandidate(
    val semVer: SemVer,
    val tagName: String,
    val htmlUrl: String,
    val body: String
)

/**
 * On-demand, zero-tracking GitHub Releases & Tags update checker.
 * Strictly communicates over HTTPS with api.github.com only when explicitly triggered by the user,
 * validates returned release URLs against https://github.com/<owner>/<repo>/releases, and never
 * downloads or executes code (Google Play compliant).
 */
class AppUpdateChecker(
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val repositorySlug: String = BuildConfig.GITHUB_REPOSITORY,
    private val fetcher: ReleaseFeedFetcher = DefaultGitHubReleaseFetcher()
) {
    suspend fun checkForUpdates(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val slug = repositorySlug.trim()
        if (!isValidRepositorySlug(slug)) {
            AppLogger.i(AppLogger.TAG_UPDATE, "GitHub repository slug not configured; skipping update check")
            return@withContext UpdateCheckResult.NotConfigured
        }

        val currentSemVer = SemVer.parse(currentVersionName)
            ?: return@withContext UpdateCheckResult.Error("Invalid installed version format")

        try {
            val candidate = resolveLatestReleaseOrTag(slug)
                ?: return@withContext UpdateCheckResult.Error("No published GitHub Releases or version tags found yet")

            val fallbackUrl = "https://github.com/$slug/releases/tag/${candidate.tagName}"
            val safeReleaseUrl = if (isTrustedReleaseUrl(candidate.htmlUrl, slug)) candidate.htmlUrl else fallbackUrl

            if (candidate.semVer > currentSemVer) {
                AppLogger.i(AppLogger.TAG_UPDATE, "Update available: ${candidate.semVer} (current=$currentSemVer)")
                UpdateCheckResult.UpdateAvailable(
                    currentVersion = currentSemVer.toString(),
                    latestVersion = candidate.semVer.toString(),
                    releaseNotes = candidate.body.take(800),
                    releaseUrl = safeReleaseUrl
                )
            } else {
                AppLogger.d(AppLogger.TAG_UPDATE, "App is up to date ($currentSemVer)")
                UpdateCheckResult.UpToDate(currentVersion = currentSemVer.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(AppLogger.TAG_UPDATE, "Failed checking GitHub Releases/Tags for updates", e)
            UpdateCheckResult.Error(e.message?.takeIf { it.isNotBlank() } ?: "Unable to reach GitHub Releases")
        }
    }

    private fun resolveLatestReleaseOrTag(slug: String): ResolvedReleaseCandidate? {
        // 1. Prefer the official latest non-draft, non-prerelease GitHub Release
        val latestUrl = "https://api.github.com/repos/$slug/releases/latest"
        try {
            val latestJson = JSONObject(fetcher.fetchLatestReleaseJson(latestUrl))
            parseReleaseCandidate(latestJson)?.let { return it }
        } catch (e: ReleaseFeedNotFoundException) {
            AppLogger.d(AppLogger.TAG_UPDATE, "No /releases/latest entry for $slug; checking releases list & Git tags")
        }

        // 2. Fallback to /releases (covers pre-releases when no stable release is published yet)
        val releasesUrl = "https://api.github.com/repos/$slug/releases?per_page=10"
        val releasesCandidate = try {
            val arr = JSONArray(fetcher.fetchLatestReleaseJson(releasesUrl))
            (0 until arr.length())
                .mapNotNull { idx -> arr.optJSONObject(idx) }
                .filter { !it.optBoolean("draft", false) }
                .mapNotNull { parseReleaseCandidate(it) }
                .maxByOrNull { it.semVer }
        } catch (e: ReleaseFeedNotFoundException) {
            null
        }
        if (releasesCandidate != null) {
            return releasesCandidate
        }

        // 3. Fallback to Git tags (/tags) so version tags (e.g. v0.2.0 / v0.3.0) are read even without a Release object
        val tagsUrl = "https://api.github.com/repos/$slug/tags?per_page=30"
        return try {
            val tagsArr = JSONArray(fetcher.fetchLatestReleaseJson(tagsUrl))
            (0 until tagsArr.length())
                .mapNotNull { idx -> tagsArr.optJSONObject(idx) }
                .mapNotNull { tagObj ->
                    val tagName = tagObj.optString("name", "").trim()
                    val parsedSemVer = SemVer.parse(tagName) ?: return@mapNotNull null
                    ResolvedReleaseCandidate(
                        semVer = parsedSemVer,
                        tagName = tagName,
                        htmlUrl = "https://github.com/$slug/releases/tag/$tagName",
                        body = ""
                    )
                }
                .maxByOrNull { it.semVer }
        } catch (e: ReleaseFeedNotFoundException) {
            null
        }
    }

    private fun parseReleaseCandidate(json: JSONObject): ResolvedReleaseCandidate? {
        val tagName = json.optString("tag_name", "").trim()
        val parsed = SemVer.parse(tagName) ?: return null
        return ResolvedReleaseCandidate(
            semVer = parsed,
            tagName = tagName,
            htmlUrl = json.optString("html_url", "").trim(),
            body = json.optString("body", "").trim()
        )
    }

    companion object {
        private val REPO_SLUG_REGEX = Regex("""^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$""")

        fun isValidRepositorySlug(slug: String): Boolean {
            val trimmed = slug.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.equals("OWNER/REPO", ignoreCase = true)) return false
            return REPO_SLUG_REGEX.matches(trimmed)
        }

        fun isTrustedReleaseUrl(url: String, slug: String): Boolean {
            if (!url.startsWith("https://github.com/", ignoreCase = true)) return false
            return try {
                val parsed = URL(url)
                parsed.protocol.equals("https", ignoreCase = true) &&
                    parsed.host.equals("github.com", ignoreCase = true) &&
                    parsed.path.startsWith("/$slug/releases", ignoreCase = true)
            } catch (_: Exception) {
                false
            }
        }
    }
}

class DefaultGitHubReleaseFetcher : ReleaseFeedFetcher {
    override fun fetchLatestReleaseJson(apiUrl: String): String {
        val parsed = URL(apiUrl)
        require(parsed.protocol.equals("https", ignoreCase = true)) { "HTTPS is required" }
        require(parsed.host.equals("api.github.com", ignoreCase = true)) { "Untrusted update host" }

        val connection = (parsed.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "AgendaWidget-Android/${BuildConfig.VERSION_NAME}")
        }

        return try {
            val statusCode = connection.responseCode
            if (statusCode == HttpURLConnection.HTTP_NOT_FOUND) {
                throw ReleaseFeedNotFoundException("No published GitHub Releases found yet")
            }
            if (statusCode !in 200..299) {
                throw IllegalStateException("GitHub API responded with HTTP $statusCode")
            }
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                reader.readText()
            }
        } finally {
            connection.disconnect()
        }
    }
}

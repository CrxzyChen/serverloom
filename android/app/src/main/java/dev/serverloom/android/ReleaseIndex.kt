package dev.serverloom.android

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

internal const val RELEASES = "https://github.com/CrxzyChen/serverloom/releases"
private const val API = "https://api.github.com/repos/CrxzyChen/serverloom/releases?per_page=100"
internal const val APK_LIMIT = 384L * 1024 * 1024
internal const val OFFER_LIFETIME = 24L * 3600
private const val INDEX_LIMIT = 4 * 1024 * 1024
private const val NUMBER = "(0|[1-9][0-9]{0,8})"
private val versionPattern = Regex("$NUMBER\\.$NUMBER\\.$NUMBER(?:-beta\\.$NUMBER)?")
private val shaPattern = Regex("sha256:[0-9a-f]{64}")

internal data class AndroidVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val beta: Int?,
) : Comparable<AndroidVersion> {
    override fun compareTo(other: AndroidVersion) =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.beta ?: Int.MAX_VALUE })

    companion object {
        fun parse(name: String): AndroidVersion? {
            val parts = versionPattern.matchEntire(name)?.groupValues ?: return null
            return AndroidVersion(parts[1].toInt(), parts[2].toInt(), parts[3].toInt(), parts[4].toIntOrNull())
        }
    }
}

internal data class AndroidAsset(val name: String, val size: Long, val sha256: String?, val armOnly: Boolean)

internal data class AndroidRelease(val version: String, val tag: String, val assets: List<AndroidAsset>) {
    val page get() = "$RELEASES/tag/$tag"
    val recommended get() = assets.first()
    val download get() = "$RELEASES/download/$tag/${recommended.name}"
}

// Retain only the chosen public files. Never cache the API response, picked
// document, local hash or certificate details. Reapply all selection rules on read.
internal fun AndroidRelease.cacheEntry(at: Long, current: String, beta: Boolean, abi: String): String {
    val files = JSONArray()
    for (file in assets) {
        files.put(JSONObject().apply {
            put("name", file.name)
            put("size", file.size)
            if (file.sha256 != null) put("digest", "sha256:${file.sha256}")
            put("state", "uploaded")
            put("browser_download_url", "$RELEASES/download/$tag/${file.name}")
        })
    }
    val release = JSONObject().put("draft", false).put("tag_name", tag)
        .put("prerelease", '-' in tag).put("assets", files)
    return JSONObject().put("at", at).put("current", current).put("beta", beta)
        .put("abi", abi).put("release", release).toString()
}

internal fun cachedOffer(raw: String?, now: Long, current: String, beta: Boolean, abi: String): Pair<Long, AndroidRelease>? {
    if (raw.isNullOrEmpty() || raw.length > 4096) return null
    return runCatching {
        val record = JSONObject(raw)
        val at = record.getLong("at")
        if (at <= 0 || at > now || now - at >= OFFER_LIFETIME || record.opt("current") != current ||
            record.opt("beta") != beta || record.opt("abi") != abi) return null
        val index = JSONArray().put(record.getJSONObject("release"))
        val offer = selectRelease(index.toString(), current, beta, abi) ?: return null
        at to offer
    }.getOrNull()
}

// The GitHub tag belongs to the desktop release. Android uses its own version
// sequence and ABI, and old releases may contain additional compatibility ZIPs.
internal fun selectRelease(json: String, current: String, includeBeta: Boolean, abi: String): AndroidRelease? {
    val installed = requireNotNull(AndroidVersion.parse(current))
    require(abi == "arm64-v8a" || abi == "x86_64")
    val index = JSONArray(json)
    require(index.length() <= 100)
    val offers = mutableListOf<AndroidRelease>()
    for (i in 0 until index.length()) {
        val release = index.getJSONObject(i)
        require(release.opt("draft") is Boolean && release.opt("prerelease") is Boolean)
        if (release.getBoolean("draft")) continue
        val tag = release.optString("tag_name")
        if (!tag.startsWith("v")) continue
        val desktop = AndroidVersion.parse(tag.drop(1)) ?: continue
        if (!includeBeta && (desktop.beta != null || release.getBoolean("prerelease"))) continue
        val assets = release.getJSONArray("assets")
        val entries = mutableMapOf<String, MutableList<AndroidAsset>>()
        val seen = mutableSetOf<String>()
        val duplicates = mutableSetOf<String>()
        for (j in 0 until assets.length()) {
            val asset = assets.getJSONObject(j)
            val name = asset.optString("name")
            if (!name.startsWith("NodeTern-Android-") || !name.endsWith(".apk")) continue
            val armOnly = name.endsWith("-arm64.apk")
            if (armOnly && abi != "arm64-v8a") continue
            val version = name.removePrefix("NodeTern-Android-").removeSuffix(".apk").removeSuffix("-arm64")
            val parsed = AndroidVersion.parse(version) ?: continue
            if (parsed <= installed || (!includeBeta && parsed.beta != null)) continue
            if (!seen.add(name)) {
                duplicates += name
                continue
            }
            val item = parseAsset(asset, name, tag, armOnly) ?: continue
            entries.getOrPut(version) { mutableListOf() }.add(item)
        }
        for ((version, files) in entries) {
            val accepted = files.filterNot { it.name in duplicates }.sortedByDescending { it.armOnly }
            if (accepted.isNotEmpty()) offers += AndroidRelease(version, tag, accepted)
        }
    }
    return offers.maxByOrNull { requireNotNull(AndroidVersion.parse(it.version)) }
}

private fun parseAsset(asset: JSONObject, name: String, tag: String, armOnly: Boolean): AndroidAsset? {
    if (asset.opt("state") != "uploaded" ||
        asset.opt("browser_download_url") != "$RELEASES/download/$tag/$name"
    ) return null
    val size = when (val number = asset.opt("size")) {
        is Long -> number
        is Int -> number.toLong()
        else -> return null
    }
    if (size !in 1..APK_LIMIT) return null
    val digest = if (asset.isNull("digest")) null else {
        val raw = asset.optString("digest")
        if (!shaPattern.matches(raw)) return null
        raw.removePrefix("sha256:")
    }
    return AndroidAsset(name, size, digest, armOnly)
}

internal class ReleaseLimit : Exception()

internal fun InputStream.readReleaseIndex(check: () -> Unit): String {
    val bytes = ByteArrayOutputStream()
    val block = ByteArray(16 * 1024)
    while (true) {
        check()
        val n = read(block)
        if (n < 0) break
        require(n > 0 && n <= INDEX_LIMIT - bytes.size())
        bytes.write(block, 0, n)
    }
    return bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
}

// Only the fixed public index is requested by the app. The system browser
// handles the release page and APK download after separate user actions.
internal suspend fun readPublicReleases(): String = withContext(Dispatchers.IO) {
    withTimeout(25_000) {
        val http = URL(API).openConnection() as HttpsURLConnection
        try {
            http.instanceFollowRedirects = false
            http.connectTimeout = 9_000
            http.readTimeout = 10_000
            http.useCaches = false
            http.setRequestProperty("User-Agent", "NodeTern-Android")
            http.setRequestProperty("Accept", "application/vnd.github+json")
            when (http.responseCode) {
                403, 429 -> throw ReleaseLimit()
                200 -> {
                    require(http.contentLengthLong <= INDEX_LIMIT)
                    http.inputStream.use { input -> input.readReleaseIndex { ensureActive() } }
                }
                else -> error("Release index unavailable")
            }
        } finally {
            http.disconnect()
        }
    }
}

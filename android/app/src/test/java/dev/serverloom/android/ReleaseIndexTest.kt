package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseIndexTest {
    private val tag = "v0.11.0-beta.8"
    private val current = "0.1.0-beta.4"
    private val newer = "0.1.0-beta.10"

    private fun asset(version: String, phone: Boolean = false, id: String = tag): JSONObject {
        val name = "NodeTern-Android-" + version + (if (phone) "-arm64.apk" else ".apk")
        return JSONObject()
            .put("name", name).put("size", 1024).put("state", "uploaded")
            .put("browser_download_url", "$RELEASES/download/$id/$name")
            .put("digest", "sha256:" + "a".repeat(64))
    }

    private fun row(vararg files: JSONObject, id: String = tag) = JSONObject()
        .put("tag_name", id).put("draft", false).put("prerelease", '-' in id)
        .put("assets", JSONArray(files.toList()))

    private fun choose(vararg releases: JSONObject, beta: Boolean = true, abi: String = "arm64-v8a") =
        selectRelease(JSONArray(releases.toList()).toString(), current, beta, abi)

    @Test fun androidVersionIsComparedNumericallyAndIndependentlyOfDesktop() {
        val first = row(asset("0.1.0-beta.9"))
        val second = row(asset(newer))
        assertEquals(newer, choose(first, second)!!.version)
        assertEquals("0.1.0", choose(first, row(asset("0.1.0")), second)!!.version)
        assertNull(choose(row(asset(current), asset("0.1.0-beta.3"))))
        assertNull(choose(row(asset("0.1.0-alpha.99"), asset("0.1.0-rc.9"))))
        assertNull(choose(second.put("draft", true)))
    }

    @Test fun stableNeverOffersPreviewFilesOrPreviewTags() {
        val stable = "v0.11.0"
        val public = row(asset("0.1.0", id = stable), id = stable)
        assertNull(choose(row(asset("0.1.0")), beta = false))
        assertNull(choose(row(asset(newer, id = stable), id = stable), beta = false))
        assertEquals("0.1.0", choose(public, beta = false)!!.version)
        assertNull(choose(public.put("prerelease", true), beta = false))
    }

    @Test fun nativeAbiWinsAndOnlySupportedPackagesAreOffered() {
        val both = row(asset(newer), asset(newer, true))
        val phone = choose(both)!!
        assertTrue(phone.recommended.armOnly)
        assertEquals(2, phone.assets.size)
        assertEquals("$RELEASES/tag/$tag", phone.page)
        assertEquals("$RELEASES/download/$tag/NodeTern-Android-$newer-arm64.apk", phone.download)
        assertFalse(choose(both, abi = "x86_64")!!.recommended.armOnly)
        assertNull(choose(row(asset(newer, true)), abi = "x86_64"))
        assertFalse(choose(row(asset(newer)))!!.recommended.armOnly)
        assertThrows(IllegalArgumentException::class.java) { choose(both, abi = "arm") }
    }

    @Test fun noExternalUrlsAmbiguityOrMislabelledAssets() {
        val other = asset(newer).put("browser_download_url", "https://example.com/unsafe.apk")
        assertNull(choose(row(other)))
        assertNull(choose(row(asset(newer), asset(newer))))
        assertNull(choose(row(asset(newer), id = "../test")))
        assertNull(choose(row(asset(newer).put("state", "pending"))))
        assertNull(choose(row(asset(newer).put("size", APK_LIMIT + 1))))
        assertNull(choose(row(asset(newer).put("size", 1.5))))
        assertNull(choose(row(asset(newer).put("digest", "sha256:bad"))))
        assertNull(choose(row(asset(newer).put("digest", JSONObject.NULL)))!!.recommended.sha256)
        assertNull(choose(row(asset("0.1.0-beta.011"))))
        assertNull(choose(row(asset("0.1.0-beta.2147483648"))))
        assertNull(choose(row(asset("0.1.0-beta.5-compat"))))
    }

    @Test fun metadataHasSizeAndEncodingLimits() {
        assertEquals("[]", "[]".byteInputStream().readReleaseIndex {})
        assertThrows(IllegalArgumentException::class.java) {
            ByteArray(4 * 1024 * 1024 + 1).inputStream().readReleaseIndex {}
        }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            byteArrayOf(-1, -2).inputStream().readReleaseIndex {}
        }
        assertThrows(Exception::class.java) { selectRelease("{}", current, true, "arm64-v8a") }
    }

    @Test fun lastPublicOfferIsBoundToTimeChannelArchitectureAndInstalledVersion() {
        val offer = choose(row(asset(newer), asset(newer, true)))!!
        val raw = offer.cacheEntry(100, current, true, "arm64-v8a")
        fun read(at: Long = 120, version: String = current, beta: Boolean = true, abi: String = "arm64-v8a") =
            cachedOffer(raw, at, version, beta, abi)
        assertEquals(100L to offer, read())
        assertEquals(offer, read(99 + OFFER_LIFETIME)!!.second)
        assertNull(read(100 + OFFER_LIFETIME))
        assertNull(read(99))
        assertNull(read(version = newer))
        assertNull(read(beta = false))
        assertNull(read(abi = "x86_64"))
        assertNull(cachedOffer(raw.replace("github.com", "example.com"), 100, current, true, "arm64-v8a"))
        assertNull(cachedOffer("broken", 100, current, true, "arm64-v8a"))
    }
}

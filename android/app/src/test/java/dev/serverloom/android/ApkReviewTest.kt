package dev.serverloom.android

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class ApkReviewTest {
    private val current = ApkIdentity("dev.serverloom.android", "0.1.0-beta.4", 105, setOf("original"), false)
    private val next = current.copy(version = "0.1.0-beta.5", code = 106)
    private val digest = "f".repeat(64)
    private val universal = setOf("arm64-v8a", "x86_64")
    private val apk = ApkDetails(next, 98, digest, universal, 29)
    private val asset = AndroidAsset("test.apk", 98, digest, false)
    private val offer = AndroidRelease(next.version, "v0.11.0-beta.5", listOf(asset))

    @Test fun manualComparisonAcceptsOnlyOneWholeDigestOrApkChecksumLine() {
        assertEquals(digest, expectedApkHash(digest.uppercase()))
        assertEquals(digest, expectedApkHash("sha256:$digest"))
        assertEquals(digest, expectedApkHash("$digest  NodeTern-Android-0.1.0-beta.4-arm64.apk\r\n"))
        assertEquals(digest, expectedApkHash("$digest *NodeTern.apk"))
        for (wrong in listOf(digest.take(63), digest + "a", digest + "\n" + digest,
            "$digest  bad.zip", "value: $digest", "$digest  ../other.apk", "  ".repeat(140) + digest))
            assertNull(expectedApkHash(wrong))
    }
    private fun status(
        file: ApkDetails = apk,
        release: AndroidRelease? = offer,
        abi: String = "x86_64",
    ) = reviewApk(current, file, abi, 37, release).status

    @Test fun publishedFileNeedsMatchingBytesAndSigners() {
        assertEquals(ApkStatus.Verified, status())
        assertEquals(ApkStatus.Local, status(release = null))
        assertEquals(ApkStatus.Local, status(release = offer.copy(assets = listOf(asset.copy(sha256 = null)))))
        assertEquals(ApkStatus.Digest, status(apk.copy(size = 99)))
        assertEquals(ApkStatus.Digest, status(apk.copy(sha256 = "a".repeat(64))))
        assertEquals(ApkStatus.Signer, status(apk.copy(identity = next.copy(signers = setOf("someone")))))
        assertEquals(ApkStatus.Signer, status(apk.copy(identity = next.copy(signers = setOf("original", "new")))))
        assertEquals(ApkStatus.Signer, status(apk.copy(identity = next.copy(signers = emptySet()))))
        assertEquals(ApkStatus.DifferentApp, status(apk.copy(identity = next.copy(id = "other"))))
        assertEquals(ApkStatus.DifferentApp, status(apk.copy(identity = next.copy(debug = true))))
    }

    @Test fun rejectDowngradesAndMismatchedVersionCodes() {
        assertEquals(ApkStatus.Same, status(apk.copy(identity = current)))
        assertEquals(ApkStatus.Older, status(apk.copy(identity = next.copy(code = 104))))
        assertEquals(ApkStatus.Older, status(apk.copy(identity = next.copy(version = "0.1.0-beta.1"))))
        assertEquals(ApkStatus.Version, status(apk.copy(identity = next.copy(code = 105))))
        assertEquals(ApkStatus.Version, status(apk.copy(identity = next.copy(version = current.version))))
        assertEquals(ApkStatus.Version, status(apk.copy(identity = next.copy(version = "0.1.0-beta.6"))))
        assertEquals(ApkStatus.Version, status(apk.copy(identity = next.copy(version = "0.1.0-foo"))))
    }

    @Test fun anOlderNativeLayoutCannotBeMistakenForAnUpgradeOrWrongPhone() {
        val older = apk.copy(identity = current.copy(code = current.code - 1), abis = emptySet())
        assertEquals(ApkStatus.Older, status(older))
        assertEquals(ApkStatus.Signer, status(older.copy(identity = older.identity.copy(signers = emptySet()))))
        assertEquals(ApkStatus.Unsupported, status(apk.copy(abis = emptySet())))
        assertEquals(ApkStatus.Unsupported, status(apk.copy(identity = current, abis = emptySet())))
    }

    @Test fun bothArmAndUniversalFilesCanMatchButNotViaAnEmulatedBridge() {
        val both = offer.copy(assets = listOf(asset.copy(armOnly = true), asset))
        val phone = apk.copy(abis = setOf("arm64-v8a"))
        assertEquals(ApkStatus.Verified, status(phone, both, "arm64-v8a"))
        assertEquals(ApkStatus.Verified, status(apk, both, "arm64-v8a"))
        assertEquals(ApkStatus.Unsupported, status(phone, both))
        assertEquals(ApkStatus.Unsupported, status(apk.copy(minSdk = 38)))
        assertEquals(ApkStatus.Digest, status(phone, offer, "arm64-v8a"))
    }

    @Test fun streamHashesExactlyTheInspectedSnapshotAndStopsBeforeOverflow() {
        val bytes = "NodeTern 文件".toByteArray()
        val output = ByteArrayOutputStream()
        val (size, hash) = bytes.inputStream().copyApk(output, bytes.size.toLong()) {}
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals(bytes.size.toLong(), size)
        assertEquals(bodyDigest("NodeTern 文件"), hash)
        assertThrows(IllegalArgumentException::class.java) {
            bytes.inputStream().copyApk(ByteArrayOutputStream(), 3) {}
        }
        assertThrows(IllegalArgumentException::class.java) {
            ByteArray(0).inputStream().copyApk(ByteArrayOutputStream()) {}
        }
    }
}

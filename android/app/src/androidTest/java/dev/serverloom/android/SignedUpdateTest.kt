package dev.serverloom.android

import android.content.ContextWrapper
import android.os.Build
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/** Run on an API 29 test emulator with the original signed previous release
 * installed. The debug runner can then query the public installed identity
 * without any package-visibility permission in the production manifest. */
@RunWith(AndroidJUnit4::class)
class SignedUpdateTest {
    @Test fun compareReleaseBeforeUpgrade() {
        val expected = InstrumentationRegistry.getArguments().getString("loomCandidateSHA256").orEmpty()
        Assume.assumeTrue(expected.isNotEmpty())
        check(BuildConfig.DEBUG && Build.VERSION.SDK_INT == 29 && Build.MODEL.contains("sdk", ignoreCase = true))
        check(expected.matches(Regex("[a-f0-9]{64}")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(checkNotNull(context.getExternalFilesDir(null)), "sameApk.apk")
        val root = File(context.cacheDir, "synthetic-trees")
        root.mkdirs()
        val snapshot = source.copyTo(File(root, newId() + ".apk"))
        val uri = DocumentsContract.buildDocumentUri(context.packageName + ".testtree", snapshot.name)
        // Use the actual previous release as the comparison target. Storage,
        // URI access and the cache all stay with the isolated debug process.
        val comparison = object : ContextWrapper(context) {
            override fun getPackageName() = "dev.serverloom.android"
        }
        @Suppress("DEPRECATION")
        val prior = context.packageManager.getPackageInfo(comparison.packageName, 0)
        check(prior.longVersionCode < BuildConfig.VERSION_CODE)
        val tag = "v0.11.0-beta.9"
        val name = "NodeTern-Android-${BuildConfig.VERSION_NAME}.apk"
        val index = """[{"draft":false,"prerelease":true,"tag_name":"$tag","assets":[
            {"name":"$name","state":"uploaded","size":${source.length()},"digest":"sha256:$expected",
            "browser_download_url":"$RELEASES/download/$tag/$name"}
        ]}]"""
        val offer = checkNotNull(selectRelease(index, checkNotNull(prior.versionName), true, "x86_64"))
        fun inspect(release: AndroidRelease?) = runBlocking {
            inspectApk(comparison, uri, "x86_64", release) {}
        }
        val verified = inspect(offer)
        assertEquals(verified.detail, ApkStatus.Verified, verified.status)
        assertEquals(expected, verified.sha256)
        assertEquals(ApkStatus.Local, inspect(null).status)
        val wrong = offer.copy(assets = listOf(offer.recommended.copy(sha256 = "0".repeat(64))))
        assertEquals(ApkStatus.Digest, inspect(wrong).status)
        assertFalse(File(context.cacheDir, "selected-update.apk").exists())
        assertEquals(source.length(), snapshot.length())
    }
}

package dev.serverloom.android

import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import mobilecore.Mobilecore
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in checks for an isolated emulator. Never connect to a non-fixture inventory. */
@RunWith(AndroidJUnit4::class)
class LanImportTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun model(mode: String): LoomModel {
        assumeTrue(InstrumentationRegistry.getArguments().getString("loomLan") == mode)
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[LoomModel::class.java] }
        compose.waitUntil(15_000) { vm.ready && !vm.locked }
        return vm
    }

    @Test
    fun invalidQrAndFileFallback() {
        val vm = model("empty")
        check(vm.inventory.hosts.isEmpty())
        compose.onNodeWithContentDescription("添加连接").performClick()
        compose.onNodeWithText("扫一扫").performClick()
        compose.onNodeWithText("改用 .servers 文件").performClick()
        compose.onNodeWithText("选择 .servers 文件").assertExists()
        compose.onNodeWithText("扫一扫").performClick()
        compose.runOnIdle { vm.receiveMigration("https://example.invalid/untrusted") }
        compose.waitUntil(10_000) { !vm.previewBusy && !vm.scanning && vm.error.isNotEmpty() }
        compose.onNodeWithText("知道了").performClick()
        compose.onNodeWithText("选择 .servers 文件").assertExists()
        compose.runOnIdle {
            assertTrue(vm.preview.isEmpty())
            assertTrue(vm.inventory.hosts.isEmpty())
            assertTrue(vm.pairingCode.isEmpty())
        }
    }

    @Test
    fun encryptedMultiHostInventorySurvivesRestart() {
        val vm = model("three")
        val hosts = Inventory.read(vm.vault.load()!!).hosts
        check(hosts.size == 3 && hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        assertEquals(setOf("demo", "db", "clock"), hosts.map { it.user }.toSet())
        assertEquals(hosts, compose.runOnIdle { vm.inventory.hosts })
        assertEquals(3, hosts.map { it.keyBox }.toSet().size)
        val rawVault = File(compose.activity.noBackupFilesDir, "inventory.vault").readBytes().decodeToString()
        assertFalse(rawVault.contains("127.0.0.1") || rawVault.contains("PRIVATE KEY"))
        for (h in hosts) {
            assertNull(h.missing)
            assertEquals(1, h.pins.size)
            val key = vm.vault.openIdentity(h)
            try {
                assertTrue(Mobilecore.publicIdentity(key, "").startsWith("ssh-ed25519"))
            } finally {
                key.fill(0)
            }
        }
        compose.onNodeWithText("检查全部").performClick()
        compose.waitUntil(35_000) {
            !vm.groupRunning && hosts.all { vm.statuses[it.id]?.cached == false }
        }
        assertEquals(
            mapOf("demo" to "ok", "db" to "ok", "clock" to "clock"),
            compose.runOnIdle { hosts.associate { it.user to vm.statuses.getValue(it.id).state } },
        )
    }
}

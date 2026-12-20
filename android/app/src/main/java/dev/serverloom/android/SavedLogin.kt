package dev.serverloom.android

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val LOGIN_VAULT = "assistant-login"

internal suspend fun <T> SavedLogin?.during(
    operation: SavedLogin.Operation,
    block: suspend () -> T,
): T = if (this == null) block() else access(operation, block)

// Core manages browser authorization and token refresh. Keep its credential document
// opaque. Only the encrypted vault is authoritative across process restarts.
internal class SavedLogin(context: Context, test: Boolean) {
    private val suffix = if (test) "-test" else ""
    val home = File(context.noBackupFilesDir, "codex-session$suffix")
    private val working = File(home, "auth.json")
    private val vault = Vault(context.applicationContext, LOGIN_VAULT + suffix)
    private var callback: ByteArray? = null
    val exists
        get() = vault.exists

    enum class Operation {
        Start,
        Use,
        Confirm,
        Logout,
    }

    // Serialize stops, opens and rotations, including rapid lock/unlock or recreation.
    // A delayed close from a previous process must not touch a newer login attempt.
    companion object {
        private const val LIMIT = 128 * 1024
        private val gate = Mutex()
        private val owners = mutableMapOf<File, SavedLogin>()
        private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // A force-stop can interrupt a Core operation before its finally block.
        // Remove only the disposable copy on the next app launch, even if the
        // user never opens the assistant. Never open the vault in a worker.
        fun discardAbandoned(context: Context) {
            io.launch {
                gate.withLock {
                    val session = SavedLogin(context.applicationContext, false)
                    if (session.home !in owners) runCatching { session.discard() }
                }
            }
        }
    }

    private fun discard() {
        check(!working.exists() || working.delete()) { "未能清除临时登录，请重新启动助手" }
    }

    private fun stage(bytes: ByteArray) {
        check(bytes.size in 1..LIMIT)
        val mode =
            OsConstants.O_CREAT or
                OsConstants.O_EXCL or
                OsConstants.O_WRONLY or
                OsConstants.O_NOFOLLOW or
                OsConstants.O_CLOEXEC
        val fd = Os.open(working.path, mode, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        try {
            FileOutputStream(fd).use { it.write(bytes) }
        } finally {
            Os.close(fd)
        }
    }

    private fun readWorking(): ByteArray {
        val length = working.length()
        check(length in 1L..LIMIT.toLong()) { "未获得可保存的登录，请重新登录" }
        val bytes = ByteArray(length.toInt())
        try {
            FileInputStream(working).use { file ->
                java.io.DataInputStream(file).readFully(bytes)
                check(file.read() == -1) { "登录信息已变化，请重试" }
            }
            return bytes
        } catch (e: Exception) {
            bytes.fill(0)
            throw e
        }
    }

    private fun seal(prior: ByteArray?) {
        val bytes = readWorking()
        try {
            if (prior == null || !prior.contentEquals(bytes)) vault.saveBytes(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    // The browser can stay in front for several minutes after a successful callback.
    // Remove Core's working copy while we wait for foreground account verification.
    suspend fun holdCallback() = gate.withLock {
        check(owners[home] === this)
        withContext(Dispatchers.IO) {
            try {
                check(callback == null)
                callback = readWorking()
            } finally {
                discard()
            }
        }
    }

    private fun clearCallback() {
        callback?.fill(0)
        callback = null
    }

    suspend fun <T> access(operation: Operation, block: suspend () -> T): T = gate.withLock {
        val start = operation == Operation.Start
        val confirm = operation == Operation.Confirm
        val logout = operation == Operation.Logout
        if (start) owners[home] = this
        check(owners[home] === this) { "账号会话已变化，请重新进入助手" }
        var prior: ByteArray? = null
        var staged = false
        var confirmed = false
        try {
            withContext(Dispatchers.IO) {
                if (confirm) {
                    try {
                        callback?.let { stage(it) }
                    } finally {
                        clearCallback()
                    }
                } else {
                    // Never adopt leftovers from an unconfirmed callback or a crash.
                    discard()
                    if (start) check(home.isDirectory || home.mkdirs()) { "无法准备登录目录" }
                    try {
                        prior = vault.loadBytes()
                    } finally {
                        // Local sign-out must survive a timeout or an offline Core.
                        if (logout) vault.forget()
                    }
                    prior?.let {
                        stage(it)
                        staged = true
                    }
                }
            }
            block().also { confirmed = confirm }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    if (confirmed) seal(null)
                    else if (staged && !logout && working.exists()) seal(prior)
                } finally {
                    prior?.fill(0)
                    discard()
                }
            }
        }
    }

    fun closed() {
        io.launch {
            gate.withLock {
                clearCallback()
                if (owners[home] === this@SavedLogin) {
                    owners.remove(home)
                    runCatching { discard() }
                }
            }
        }
    }

    suspend fun forget() =
        withContext(Dispatchers.IO) {
            gate.withLock {
                discard()
                vault.forget()
            }
        }
}

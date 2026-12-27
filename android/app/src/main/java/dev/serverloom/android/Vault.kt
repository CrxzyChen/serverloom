package dev.serverloom.android

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import mobilecore.Mobilecore
import org.json.JSONArray
import org.json.JSONObject

internal fun ByteArray.b64(): String = Base64.getEncoder().encodeToString(this)

internal fun String.un64(): ByteArray = Base64.getDecoder().decode(this)

internal fun Context.readBounded(uri: Uri, maximum: Int): ByteArray {
    require(uri.scheme == "content") { "请通过系统文件选择器选取文件" }
    return requireNotNull(contentResolver.openInputStream(uri)) { "无法打开选定的文件" }
        .use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val b = ByteArray(8192)
            while (true) {
                val count = stream.read(b)
                if (count < 0) break
                require(count > 0 && out.size() + count <= maximum) { "文件过大或无法读取" }
                out.write(b, 0, count)
            }
            b.fill(0)
            out.toByteArray()
        }
}

// The inbox worker uses a separate key. An enabled on-device patrol also
// opens the inventory, but only uses identities matching its pinned targets.
internal class Vault(private val context: Context, private val store: String) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "$store.vault"))
    private val alias = "ServerLoom.$store.aes.v1"
    val exists: Boolean
        get() = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()

    private fun secret(create: Boolean): SecretKey =
        synchronized(Vault::class.java) {
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = keys.getKey(alias, null) as? SecretKey
            if (key != null) return@synchronized key
            check(create && !exists) { "此设备的密钥已失效，原台账仍保留" }
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                generateKey()
            }
        }

    private fun crypt(bytes: ByteArray, purpose: String, encrypt: Boolean): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (encrypt) cipher.init(Cipher.ENCRYPT_MODE, secret(true))
        else {
            require(bytes.size >= 28)
            cipher.init(Cipher.DECRYPT_MODE, secret(false), GCMParameterSpec(128, bytes, 0, 12))
        }
        cipher.updateAAD("$alias/$purpose".toByteArray())
        return if (encrypt) {
            require(cipher.iv.size == 12)
            cipher.iv + cipher.doFinal(bytes)
        } else cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    fun sealIdentity(id: String, data: ByteArray) = crypt(data, "ssh/$id", true).b64()

    fun openIdentity(host: Host) = crypt(host.keyBox.un64(), "ssh/${host.id}", false)

    fun load(): JSONObject? {
        val plain = loadBytes() ?: return null
        return try {
            JSONObject(String(plain, Charsets.UTF_8))
        } finally {
            plain.fill(0)
        }
    }

    fun save(value: JSONObject) {
        val data = value.toString().toByteArray()
        try {
            saveBytes(data)
        } finally {
            data.fill(0)
        }
    }

    private fun loadBytes(): ByteArray? = if (exists) crypt(file.readFully(), "records", false) else null

    private fun saveBytes(data: ByteArray) {
        val wrapped = crypt(data, "records", true)
        val out = file.startWrite()
        try {
            out.write(wrapped)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        check(file.readFully().contentEquals(wrapped)) { "存储未完成，请检查剩余空间" }
    }

    fun attachKey(host: Host, raw: ByteArray, passphrase: String): Host {
        require(raw.size in 1..65536) { "私钥上限为 64 KiB" }
        Mobilecore.publicIdentity(raw, passphrase)
        return host.copy(keyBox = sealIdentity(host.id, raw), encrypted = passphrase.isNotEmpty())
    }

    fun preview(
        bytes: ByteArray,
        phrase: String,
        inventory: Inventory,
        keyTarget: Host? = null,
    ): List<ImportRow> = previewDecoded(Mobilecore.decodeBundle(bytes, phrase), inventory, keyTarget)

    fun previewDecoded(
        decoded: String,
        inventory: Inventory,
        keyTarget: Host?,
    ): List<ImportRow> {
        val payload = JSONArray(decoded)
        val rows = payload.mapObjects { it }
        val selected =
            if (keyTarget == null) rows
            else {
                val match = rows.singleOrNull { Host.read(it).endpoint == keyTarget.endpoint }
                requireNotNull(match) { "连接包中没有匹配的主机、端口和 SSH 用户名，请检查导出项" }
                listOf(match)
            }
        return selected.map { row ->
            var next = Host.read(row)
            val existing = inventory.hosts.singleOrNull { it.endpoint == next.endpoint }
            if (existing != null)
                next =
                    next.copy(
                        id = existing.id,
                        notes = if (row.has("notes")) next.notes else existing.notes,
                    )
            val conflict =
                (existing != null &&
                    existing.pins.isNotEmpty() &&
                    next.pins.isNotEmpty() &&
                    next.pins.toSet() != existing.pins.toSet()) ||
                    inventory.hosts.any { next.conflictsWith(it) }
            var warning = ""
            val encoded = row.optString("key")
            if (encoded.isNotEmpty()) {
                val key = encoded.un64()
                try {
                    next =
                        try {
                            attachKey(next, key, "")
                        } catch (error: Exception) {
                            if (error.message.orEmpty().contains("需要口令")) {
                                warning = "已包含加密私钥，连接时需输入该私钥的口令"
                                next.copy(keyBox = sealIdentity(next.id, key), encrypted = true)
                            } else {
                                warning = "私钥格式不支持，请另配身份"
                                next
                            }
                        }
                } finally {
                    key.fill(0)
                }
            } else {
                warning =
                    when {
                        row.optString("authType") == "sshAgent" -> "Windows SSH Agent 中的密钥无法导出"
                        keyTarget != null -> "连接包未包含私钥。请在电脑上勾选「包含私钥」重新导出"
                        else -> "连接包未包含私钥"
                    }
                if (existing != null && existing.keyBox.isNotEmpty()) {
                    next = next.copy(keyBox = existing.keyBox, encrypted = existing.encrypted)
                    warning += "，保留手机凭据"
                }
            }
            if (next.pins.isEmpty() && existing != null)
                next = next.copy(pins = existing.pins, hostBlobs = existing.hostBlobs)
            if (existing != null && existing.keyBox.isNotEmpty() && next.keyBox.isEmpty()) {
                next = next.copy(keyBox = existing.keyBox, encrypted = existing.encrypted)
                warning += "，已保留手机原有凭据"
            }
            if (existing != null && existing.sameAccess(next))
                next = next.copy(revision = existing.revision)
            val result = ImportRow(next, existing, conflict, warning)
            if (keyTarget == null) result else result.forMissingKey(keyTarget)
        }
    }
}

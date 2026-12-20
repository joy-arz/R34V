package dev.r34v.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl

internal interface SessionStore {
    fun read(): List<Cookie>

    fun save(cookies: List<Cookie>)

    fun delete()
}

internal class EncryptedSession(context: Context, filename: String = "member.session") :
    SessionStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, filename))
    private val alias = "r34v.session.v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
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

    @Synchronized
    override fun read(): List<Cookie> {
        if (!file.baseFile.exists()) return emptyList()
        return try {
            val bytes = file.readFully()
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            val plain = cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
            plain
                .lines()
                .mapNotNull { Cookie.parse(site().toHttpUrl(), it) }
                .filter { it.domain == SITE_HOST && it.expiresAt > System.currentTimeMillis() }
        } catch (_: Exception) {
            delete()
            emptyList()
        }
    }

    @Synchronized
    override fun save(cookies: List<Cookie>) {
        if (cookies.isEmpty()) {
            delete()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        require(cipher.iv.size == 12)
        val encrypted = cipher.doFinal(cookies.joinToString("\n").encodeToByteArray())
        val output = file.startWrite()
        try {
            output.write(cipher.iv)
            output.write(encrypted)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    @Synchronized
    override fun delete() {
        file.delete()
    }
}

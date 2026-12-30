package dev.r34v.app

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class SessionTest {
    @Test
    fun keystoreRestoresAfterClientRecreationAndRejectsDamagedStorage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "session-instrumentation.bin"
        val file = File(context.noBackupFilesDir, name)
        fun store() = EncryptedSession(context, name)
        val url = site().toHttpUrl()
        val cookie = Cookie.parse(url, "session=sample-only; Path=/; Secure; HttpOnly")!!
        try {
            store().apply {
                owner = accountKey("test-user")
                save(listOf(cookie))
            }
            assertFalse(file.readBytes().decodeToString().contains(cookie.value))
            assertEquals(listOf(cookie), store().read())
            val client = MemberClient(store = store())
            assertTrue(client.restore())
            assertEquals(accountKey("test-user"), client.owner)
            client.forget()
            assertFalse(MemberClient(store = store()).restore())
            store().save(listOf(cookie))
            val bytes = file.readBytes()
            bytes[13] = (bytes[13].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertTrue(store().read().isEmpty())
        } finally {
            store().delete()
        }
    }
}

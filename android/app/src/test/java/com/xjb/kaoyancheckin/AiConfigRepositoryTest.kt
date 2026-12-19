package com.xjb.kaoyancheckin

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiConfigRepositoryTest {
    @Test
    fun configRepositoryEncryptsAndIsolatesApiKey() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val fakeCipher = object : SecretCipher {
            override fun encrypt(plain: String): String = "enc:$plain"
            override fun decrypt(encoded: String): String? = encoded.removePrefix("enc:").takeIf { encoded.startsWith("enc:") }
        }
        val repo = AiConfigRepository(app, fakeCipher)
        repo.clear()
        val saved = AiConfig("https://example.com/v1", "sk-secret", "deepseek-chat")
        repo.save(saved)
        val loaded = repo.load()
        assertEquals(saved, loaded)
        assertTrue(loaded.isConfigured)

        val prefs = app.getSharedPreferences(AiConfigRepository.PREFERENCES, 0)
        assertNotEquals("sk-secret", prefs.getString("api_key_enc", ""))
    }
}

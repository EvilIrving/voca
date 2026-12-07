package com.voca.speaker.data.settings

import android.content.Context
import android.content.SharedPreferences
import com.voca.speaker.data.SeedContent
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import java.security.GeneralSecurityException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 语音识别、语音合成存取与旧版实时设置迁移、旧版出厂提示词升级验证。
 */
@RunWith(RobolectricTestRunner::class)
class SpeechSettingsStoreTest {

    private val prefs: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("speech_test", Context.MODE_PRIVATE)

    @Before
    fun clear() {
        prefs.edit().clear().commit()
    }

    @Test
    fun `语音识别与语音合成凭据与音色写入后原样读出`() {
        val asr = AsrSettings(qwenApiKey = "sk-qwen", doubaoApiKey = "db-key").select(AsrVendor.Doubao)
        val tts = TtsSettings(qwenApiKey = "sk-qwen", doubaoApiKey = "db-key")
            .withVoice(TtsVendor.Qwen, "xunanchuan_v3.1")
            .withVoice(TtsVendor.Doubao, "multi_female_xiaohe_taiwan_v3_uranus_bigtts")
            .select(TtsVendor.Qwen)

        prefs.edit().putAsr(asr).putTts(tts).commit()

        val loadedAsr = readAsr(prefs)
        assertEquals(AsrVendor.Doubao, loadedAsr.provider)
        assertEquals("sk-qwen", loadedAsr.qwenApiKey)
        assertEquals("db-key", loadedAsr.doubaoApiKey)

        val loadedTts = readTts(prefs)
        assertEquals(TtsVendor.Qwen, loadedTts.provider)
        assertEquals("xunanchuan_v3.1", loadedTts.voice)
        assertEquals("multi_female_xiaohe_taiwan_v3_uranus_bigtts", loadedTts.voiceOf(TtsVendor.Doubao))
    }

    @Test
    fun `旧版 live 密钥无缝迁入语音识别与语音合成不丢凭据`() {
        prefs.edit()
            .putString("live_api_key", "AIza-legacy")
            .putString("live_qwen_api_key", "sk-qwen-legacy")
            .putString("live_doubao_api_key", "db-legacy")
            .putString("live.gemini.voice", "Puck")
            .putString("azure_key", "az-key")
            .putString("azure_region", "eastasia")
            .commit()

        val asr = readAsr(prefs)
        assertNull("首次迁移时 provider 留空由初始化按优先级选定", asr.provider)
        assertEquals("AIza-legacy", asr.geminiKey)
        assertEquals("sk-qwen-legacy", asr.qwenApiKey)
        assertEquals("db-legacy", asr.doubaoApiKey)

        val tts = readTts(prefs)
        assertEquals("sk-qwen-legacy", tts.qwenApiKey)
        assertEquals("Puck", tts.voiceOf(TtsVendor.Gemini))
        assertEquals("az-key", tts.azureKey)
        assertEquals("eastasia", tts.azureRegion)
    }

    @Test
    fun `腾讯云语音识别与语音合成首次继承评测凭据，独立清除后不再回填`() {
        prefs.edit()
            .putBoolean("asr_v1", true)
            .putBoolean("tts_v1", true)
            .putString("tencent_app_id", "130001")
            .putString("tencent_secret_id", "AKID_DEMO")
            .putString("tencent_secret_key", "SECRET_DEMO")
            .commit()

        val inheritedAsr = readAsr(prefs)
        assertEquals("130001", inheritedAsr.tencentAppId)
        assertEquals("AKID_DEMO", inheritedAsr.tencentSecretId)
        assertEquals("SECRET_DEMO", inheritedAsr.tencentSecretKey)

        val inheritedTts = readTts(prefs)
        assertEquals("130001", inheritedTts.tencentAppId)
        assertEquals("AKID_DEMO", inheritedTts.tencentSecretId)
        assertEquals("SECRET_DEMO", inheritedTts.tencentSecretKey)

        prefs.edit().putAsr(inheritedAsr.cleared(AsrVendor.Tencent)).commit()
        val afterClear = readAsr(prefs)
        assertEquals("", afterClear.tencentAppId)
        assertEquals("", afterClear.tencentSecretId)
        assertEquals("", afterClear.tencentSecretKey)
    }

    @Test
    fun `历代旧版出厂提示词自动升级，用户手改的提示词原样保留`() {
        prefs.edit().putString("prompt", SeedContent.LegacyPrompt).commit()
        assertEquals(SeedContent.DefaultPrompt, readPrompt(prefs, SeedContent.DefaultPrompt))

        prefs.edit().putString("prompt", SeedContent.LegacyPureChatPrompt).commit()
        assertEquals(SeedContent.DefaultPrompt, readPrompt(prefs, SeedContent.DefaultPrompt))

        prefs.edit().putString("prompt", SeedContent.LegacyRecastPrompt).commit()
        assertEquals(SeedContent.DefaultPrompt, readPrompt(prefs, SeedContent.DefaultPrompt))

        prefs.edit().putString("prompt", "我自定义的角色提示词").commit()
        assertEquals("我自定义的角色提示词", readPrompt(prefs, SeedContent.DefaultPrompt))
    }

    @Test
    fun `托管令牌过期时间读写往返与过期判定口径一致`() {
        val noExpiry = HostedSettings(
            enabled = true,
            baseUrl = "https://hosted.voca.test",
            sessionToken = "voca_tok_1",
            expiresAt = null,
        )
        assertFalse(noExpiry.isExpired(nowMs = 1_900_000_000_000L))
        assertFalse(noExpiry.copy(expiresAt = 0L).isExpired(nowMs = 1_900_000_000_000L))
        assertFalse(noExpiry.copy(expiresAt = -1L).isExpired(nowMs = 1_900_000_000_000L))

        val expMs = 1_893_456_000_000L
        val withExpiry = noExpiry.copy(expiresAt = expMs)
        assertFalse(withExpiry.isExpired(nowMs = expMs - 1L))
        assertTrue(withExpiry.isExpired(nowMs = expMs))
        assertTrue(withExpiry.isExpired(nowMs = expMs + 1_000L))

        prefs.edit().putHosted(withExpiry).commit()
        assertEquals(expMs, prefs.getLong("hosted_expires_at", -1L))
        assertEquals(expMs, readHosted(prefs).expiresAt)

        // 清空或写 0 时落盘移除过期键，读回 null。
        prefs.edit().putHosted(withExpiry.copy(expiresAt = null)).commit()
        assertFalse(prefs.contains("hosted_expires_at"))
        assertNull(readHosted(prefs).expiresAt)

        prefs.edit().putLong("hosted_expires_at", 0L).commit()
        assertNull(readHosted(prefs).expiresAt)
    }

    @Test
    fun `Keystore 损坏时清理坏配置与密钥别名后重建且不崩溃`() {
        val app = RuntimeEnvironment.getApplication()
        var attempts = 0
        var deleted = false
        var clearedKeystore = false

        val recovered = openEncryptedPrefs(
            context = app,
            createPrefs = {
                attempts += 1
                if (attempts == 1) throw GeneralSecurityException("AEADBadTagException")
                prefs
            },
            deletePrefs = {
                deleted = true
                true
            },
            clearKeystore = {
                clearedKeystore = true
            },
        )

        assertSame(prefs, recovered)
        assertEquals(2, attempts)
        assertTrue(deleted)
        assertTrue(clearedKeystore)

        val store = SettingsStore(recovered)
        val expMs = 1_900_000_000_000L
        store.update { it.copy(hosted = it.hosted.copy(sessionToken = "tok-after-reset", expiresAt = expMs)) }
        assertEquals("tok-after-reset", store.settings.value.hosted.sessionToken)
        assertEquals(expMs, store.settings.value.hosted.expiresAt)
    }
}

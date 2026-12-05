package com.voca.speaker.data.settings

import android.content.Context
import android.content.SharedPreferences
import com.voca.speaker.data.SeedContent
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

        prefs.edit().putString("prompt", "我自定义的角色提示词").commit()
        assertEquals("我自定义的角色提示词", readPrompt(prefs, SeedContent.DefaultPrompt))
    }
}

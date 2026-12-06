package com.voca.speaker.data

import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.speech.asrFaultNotice
import com.voca.speaker.data.speech.ttsFaultNotice
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderFaultTest {

    @Test
    fun `额度、限流、密钥、地区与配置错误各归其类`() {
        assertEquals(ProviderFault.Quota, ProviderFault.message("429", "RESOURCE_EXHAUSTED", "spending cap"))
        assertEquals(ProviderFault.Quota, ProviderFault.message("3022", "The resource pack allowance has been exhausted"))
        assertEquals(ProviderFault.Quota, ProviderFault.message("4004", "资源包耗尽，请开通后付费或者购买资源包"))
        assertEquals(ProviderFault.Quota, ProviderFault.message("账户余额不足，请充值"))
        assertEquals(ProviderFault.Busy, ProviderFault.message("429", "Too many requests"))
        assertEquals(ProviderFault.Key, ProviderFault.message("401", "Incorrect API key"))
        assertEquals(ProviderFault.Region, ProviderFault.message("User location is not supported"))
        assertEquals(ProviderFault.Config, ProviderFault.message("400", "Model not found"))
        assertNull(ProviderFault.message("something odd happened upstream"))
    }

    @Test
    fun `权限不足优先归类为密钥错误，配额不足与裸 429 分别归入额度与限流`() {
        assertEquals(ProviderFault.Key, ProviderFault.message("Insufficient Permission"))
        assertEquals(ProviderFault.Key, ProviderFault.message("403", "Insufficient Permission"))
        assertEquals(ProviderFault.Quota, ProviderFault.message("insufficient_quota"))
        assertEquals(ProviderFault.Quota, ProviderFault.message("429", "insufficient_quota"))
        assertEquals(ProviderFault.Quota, ProviderFault.message("insufficient balance"))
        assertEquals(ProviderFault.Quota, ProviderFault.message("insufficient_balance"))
        assertEquals(ProviderFault.Busy, ProviderFault.message("429"))
        assertEquals(ProviderFault.Busy, ProviderFault.classifyHttp(429, ""))
        assertEquals(ProviderFault.Key, ProviderFault.classifyHttp(403, "Insufficient Permission"))
        assertEquals(ProviderFault.Quota, ProviderFault.classifyHttp(402, ""))
        assertEquals(ProviderFault.NETWORK_FAILED, ProviderFault.classifyException(IOException("reset")))
        assertEquals(ProviderFault.SERVICE_FAILED, ProviderFault.classifyException(IllegalStateException("boom")))
    }

    @Test
    fun `语音识别、语音合成与发音评测各自带出环节名`() {
        assertEquals("语音识别：${ProviderFault.Key}", asrFaultNotice(401, "unauthorized"))
        assertEquals("语音合成：${ProviderFault.Quota}", ttsFaultNotice(429, "quota exceeded"))
        assertEquals("发音评测：${ProviderFault.Key}", AssessFailure.Key.notice)
        assertEquals("语音识别：${ProviderFault.HOSTED_RELOGIN}", ProviderFault.hostedStageFault("语音识别", ProviderFault.ASR_FAILED, 401))
        assertEquals("语音合成：${ProviderFault.Quota}", ProviderFault.hostedStageFault("语音合成", ProviderFault.TTS_FAILED, 402))
    }
}

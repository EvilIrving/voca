package com.voca.speaker.data

import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.speech.asrFaultNotice
import com.voca.speaker.data.speech.ttsFaultNotice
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
    fun `语音识别、语音合成与发音评测各自带出环节名`() {
        assertEquals("语音识别：${ProviderFault.Key}", asrFaultNotice(401, "unauthorized"))
        assertEquals("语音合成：${ProviderFault.Quota}", ttsFaultNotice(429, "quota exceeded"))
        assertEquals("发音评测：${ProviderFault.Key}", AssessFailure.Key.notice)
    }
}

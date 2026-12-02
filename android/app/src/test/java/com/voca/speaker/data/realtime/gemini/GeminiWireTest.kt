package com.voca.speaker.data.realtime.gemini

import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gemini Live setup 报文验收：关闭自动断句、开启滑动窗口上下文压缩、开启双向转写与续接。
 */
class GeminiWireTest {

    @Test
    fun `setup 报文关闭自动断句并开启滑动窗口上下文压缩`() {
        val root = GeminiWire.setup(
            model = "gemini-3.8-live",
            voice = "Aoede",
            systemPrompt = "你是口语搭档",
            resumeHandle = null,
            seeding = false,
        )
        val setup = root.getValue("setup").jsonObject
        val vad = setup.getValue("realtimeInputConfig").jsonObject
            .getValue("automaticActivityDetection").jsonObject
        val compression = setup.getValue("contextWindowCompression").jsonObject

        assertEquals("models/gemini-3.8-live", setup.getValue("model").jsonPrimitive.content)
        assertTrue(vad.getValue("disabled").jsonPrimitive.boolean)
        assertNotNull(compression["slidingWindow"]?.jsonObject)
    }
}

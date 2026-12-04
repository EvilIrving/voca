package com.voca.speaker.ui.chat

import com.voca.speaker.domain.TurnEvent

/**
 * 助手流式文本的合帧缓冲。模型几十毫秒推来一块，把连续同属一轮的增量并成一条放行，
 * 更新频率跟屏幕对齐；换轮或别的回合事件到达之前先把攒着的交出去，顺序与轮次不变。
 * 只在消费事件的单条协程里使用，主线程独享，不设锁。
 */
internal class TranscriptBuffer {

    private val text = StringBuilder()
    private var owner: String? = null

    /** 收下这一块。换了一轮时把上一轮攒着的那段交出来，调用方先放行再收这一块。 */
    fun hold(chunk: String, turnId: String): TurnEvent.AssistantDelta? {
        val handed = if (owner != null && owner != turnId) drain() else null
        owner = turnId
        text.append(chunk)
        return handed
    }

    /** 取出攒到现在的那一段，没有就返回 null。 */
    fun drain(): TurnEvent.AssistantDelta? {
        val id = owner ?: return null
        if (text.isEmpty()) return null
        val taken = TurnEvent.AssistantDelta(id, text.toString())
        text.setLength(0)
        owner = null
        return taken
    }
}

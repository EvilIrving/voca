package com.voca.speaker.data.realtime

interface RealtimeSession {
    val capabilities: Capabilities
    fun connect()
    fun startTurn()
    fun sendAudio(frame: ShortArray)
    fun sendText(text: String)
    fun endTurn()

    /**
     * 整段音频突发提交（burstUplink 线路专用）：将十六千赫兹单声道十六位裸 PCM
     * 分块灌入服务端缓冲并立即触发回复，收音期间无需占用长连接。
     */
    fun sendAudioTurn(pcm: ByteArray) = Unit

    /** 取消这一轮：通知服务端别生成，并把 turnId 记进短命黑名单，迟到的事件带着它回来。 */
    fun cancelTurn(turnId: String)
    fun interrupt()
    fun close()
}

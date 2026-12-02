package com.voca.speaker.ui.chat

import com.voca.speaker.domain.admitMemory
import com.voca.speaker.domain.shouldRefreshDailyMemory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 全局记忆的账：初始种入、每日一次跨会话刷新与设置页手写共用同一份正文与互斥锁。
 * 对练进行中不触发改写；跨天后汇总上次更新以来的历史对话只发一次文本请求。
 */
class MemoryLedger(
    seed: String = "",
    private val persist: suspend (String) -> Unit = {},
) {

    private val state = MutableStateFlow(seed)

    /** 当下这份记忆。建连接时接在系统提示词后面进 setup，设置页照着它显示。 */
    val text: StateFlow<String> = state.asStateFlow()

    private val writing = Mutex()

    /**
     * 每日一次跨会话记忆刷新：上次更新早于今天零点且期间有新对话时，
     * 汇总成单次文本请求改写全局记忆并落库；模型明确返回与原正文一致的文本时，
     * 同样写回以推进更新时间戳，防止当天内重复发起相同请求。
     */
    suspend fun refreshDaily(
        lastUpdatedAt: Long,
        todayStart: Long,
        materialProvider: suspend () -> String?,
        rewrite: suspend (memory: String, material: String) -> String?,
    ): Boolean {
        if (!shouldRefreshDailyMemory(lastUpdatedAt, todayStart)) return false
        val material = materialProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val candidate = rewrite(state.value, material)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return writing.withLock {
            val current = state.value
            val admitted = admitMemory(current, candidate)
            when {
                admitted != null -> {
                    state.value = admitted
                    persist(admitted)
                    true
                }

                candidate == current.trim() -> {
                    // 模型确认今天无需增删事实：写回原正文刷新 updatedAt，当天后续启动直接跳过。
                    persist(current)
                    true
                }

                else -> false
            }
        }
    }

    /** 设置页手写的整段：写什么就是什么，空也照收，空就是往后建连接不再带记忆。 */
    suspend fun replace(value: String) {
        val next = value.trim()
        writing.withLock {
            if (state.value == next) return
            state.value = next
            persist(next)
        }
    }

    /**
     * 开场就位：库里留着上一场写下的那份就用它，库里没有这一行才种下出厂的起点。
     * 种下来的那份当场写库，下一次冷启动读到的是它，不再重种一遍。
     */
    suspend fun seedWith(value: String) {
        if (state.value.isNotBlank()) return
        state.value = value
        if (value.isNotBlank()) persist(value)
    }
}

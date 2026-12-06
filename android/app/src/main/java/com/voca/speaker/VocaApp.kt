package com.voca.speaker

import android.app.Application
import android.os.SystemClock
import com.voca.speaker.audio.VoiceRecorder
import com.voca.speaker.data.CrashGuard
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.Telemetry

class VocaApp : Application() {

    override fun onCreate() {
        // 以 Application.onCreate 起点记录冷启动基线，排除仅类加载未真正初始化的偏移。
        processStartElapsedMs = SystemClock.elapsedRealtime()
        super.onCreate()
        DiagLog.init(this)
        Telemetry.init(this)
        CrashGuard.install(this)
        AppGraph.init(this)
        pruneOrphanVoiceCacheAsync()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        AppGraph.onTrimMemory(level)
    }

    // 异常退出可能留下未收尾的 cache/voice/*.ogg，放到低优先级守护线程清理以免阻塞冷启动主线程。
    private fun pruneOrphanVoiceCacheAsync() {
        val appContext = applicationContext ?: this
        Thread(
            {
                runCatching { VoiceRecorder.pruneOrphanCache(appContext, maxAgeMs = 0L) }
                    .onFailure { error -> DiagLog.w(TAG, "orphan cache prune failed", error = error) }
            },
            "voca-cache-prune",
        ).apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    companion object {
        private const val TAG = "VocaApp"

        @Volatile
        var processStartElapsedMs: Long = SystemClock.elapsedRealtime()
            private set
    }
}

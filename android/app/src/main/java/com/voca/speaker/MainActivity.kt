package com.voca.speaker

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.Telemetry
import com.voca.speaker.ui.VocaRoot
import com.voca.speaker.ui.theme.VocaTheme
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    // 统一承接冷启动与 onNewIntent 传入的深链，处理完即清空，避免同一链接重复触发或再次点击被 StateFlow 合并。
    private val deepLink = MutableStateFlow<String?>(null)

    private val frameLock = Any()
    private var totalFrames: Long = 0L
    private var jankFrames: Long = 0L
    private var frozenFrames: Long = 0L
    private var maxFrameMs: Long = 0L
    private var frameMetricsThread: HandlerThread? = null
    private var frameMetricsAttached: Boolean = false

    private val frameMetricsListener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val durationNs = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (durationNs < 0L) return@OnFrameMetricsAvailableListener
        val frameMs = durationNs / 1_000_000L
        synchronized(frameLock) {
            totalFrames += 1L
            if (durationNs > JANK_FRAME_NS) jankFrames += 1L
            if (durationNs > FROZEN_FRAME_NS) frozenFrames += 1L
            if (frameMs > maxFrameMs) maxFrameMs = frameMs
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            deepLink.value = intent?.dataString
        }
        setContent {
            VocaTheme {
                val activeDeepLink by deepLink.collectAsStateWithLifecycle()
                VocaRoot(
                    initialDeepLink = activeDeepLink,
                    onDeepLinkHandled = { handled ->
                        deepLink.compareAndSet(handled, null)
                    },
                )
            }
        }
        scheduleColdStartReport()
        startFrameMetrics()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLink.value = intent.dataString
    }

    override fun onStop() {
        flushFrameMetrics()
        super.onStop()
    }

    override fun onDestroy() {
        stopFrameMetrics()
        super.onDestroy()
    }

    // 首帧渲染排到主线程消息队列后才结算冷启动，并用进程级标志挡住配置变更重建的误报。
    private fun scheduleColdStartReport() {
        if (coldStartReported.get()) return
        window.decorView.post {
            if (isDestroyed || isFinishing) return@post
            if (!coldStartReported.compareAndSet(false, true)) return@post
            runCatching { reportFullyDrawn() }
            val elapsed = (SystemClock.elapsedRealtime() - VocaApp.processStartElapsedMs).coerceAtLeast(0L)
            DiagLog.i(PERF_TAG, "cold_start ms=$elapsed")
            Telemetry.recordTiming("cold_start", elapsed, ok = true)
        }
    }

    private fun startFrameMetrics() {
        val thread = HandlerThread("voca-frame-metrics", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val looper = thread.looper
        if (looper == null) {
            thread.quitSafely()
            return
        }
        val attached = runCatching {
            window.addOnFrameMetricsAvailableListener(frameMetricsListener, Handler(looper))
            true
        }.onFailure { error ->
            DiagLog.w(PERF_TAG, "frame metrics attach failed", error = error)
            thread.quitSafely()
        }.getOrDefault(false)
        if (attached) {
            frameMetricsThread = thread
            frameMetricsAttached = true
        }
    }

    private fun flushFrameMetrics() {
        val total: Long
        val jank: Long
        val frozen: Long
        val maxMs: Long
        synchronized(frameLock) {
            if (totalFrames <= 0L) return
            total = totalFrames
            jank = jankFrames
            frozen = frozenFrames
            maxMs = maxFrameMs
            totalFrames = 0L
            jankFrames = 0L
            frozenFrames = 0L
            maxFrameMs = 0L
        }
        Telemetry.record(
            "ui_frames",
            "total" to total,
            "jank" to jank,
            "frozen" to frozen,
            "max_ms" to maxMs,
        )
        if (jank * 100L > total * JANK_LOG_PERCENT) {
            val jankPct = String.format(Locale.US, "%.1f", jank * 100.0 / total)
            DiagLog.w(
                PERF_TAG,
                "ui_frames total=$total jank=$jank ($jankPct%) frozen=$frozen max_ms=$maxMs",
            )
        }
    }

    private fun stopFrameMetrics() {
        if (frameMetricsAttached) {
            frameMetricsAttached = false
            runCatching { window.removeOnFrameMetricsAvailableListener(frameMetricsListener) }
        }
        frameMetricsThread?.quitSafely()
        frameMetricsThread = null
    }

    private companion object {
        const val PERF_TAG = "PERF"
        const val JANK_FRAME_NS = 16_670_000L
        const val FROZEN_FRAME_NS = 700_000_000L
        const val JANK_LOG_PERCENT = 5L
        val coldStartReported = AtomicBoolean(false)
    }
}

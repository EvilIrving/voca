package com.voca.speaker.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.voca.speaker.data.DiagLog

/** 播放器瞬时时钟快照：以硬件播放头和已入队音频的毫秒数为真源。 */
data class PlaybackClock(
    val playedMs: Long,
    val enqueuedMs: Long,
    val active: Boolean,
)

/**
 * 下行播放：二十四千赫兹单声道十六位，写入走独立线程，界面线程只投递数据块。
 * 播放器持有音频焦点，来电或其他应用抢占时暂停，拿回焦点后继续。
 *
 * 音轨与它那一段 [PlaybackSession] 绑在一起，播放状态只有「当前这一段是谁」一个变量：
 * 停止只作用于当前这一段，句柄由持有它的写入线程释放，下一代会话读不到上一代的退出标记。
 */
class AudioPlayer(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val lock = Any()

    /** 当前播放会话，null 表示没有在播。 */
    private var output: Output? = null

    /** 这一段会话投进来的总字节数，用于换算已入队音频总时长。 */
    private var enqueuedBytes = 0L

    /** 这一段会话开始时的播放头基准，用于扣除同一音轨上一轮已经走过的帧数。 */
    private var headBase = 0L

    private var focusRequest: AudioFocusRequest? = null

    private inner class Output(val track: AudioTrack) {
        val session = PlaybackSession(
            write = { pcm -> track.write(pcm, 0, pcm.size) },
            onFinished = { finish(this) },
        )
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        synchronized(lock) {
            val current = output?.track ?: return@OnAudioFocusChangeListener
            try {
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                    -> current.pause()

                    AudioManager.AUDIOFOCUS_GAIN -> current.play()
                }
            } catch (e: IllegalStateException) {
                DiagLog.w(TAG, "focus change on dead track", error = e)
            }
        }
    }

    fun enqueue(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        val current = synchronized(lock) {
            val fresh = output ?: startLocked()
            if (fresh != null) enqueuedBytes += pcm.size
            fresh
        } ?: return
        current.session.offer(pcm)
    }

    /** 新一轮音频开始：总字节与播放头基准一起归零，不混入上一轮已播帧数。 */
    fun beginSource() {
        synchronized(lock) {
            enqueuedBytes = 0L
            headBase = output?.track?.playbackHeadPosition?.toLong()?.and(0xFFFFFFFFL) ?: 0L
        }
    }

    /** 返回当前播放会话的硬件已播时长与已入队时长；没有活跃音轨时返回 null。 */
    fun snapshot(): PlaybackClock? {
        synchronized(lock) {
            val current = output ?: return null
            val totalFrames = enqueuedBytes / 2L
            if (totalFrames <= 0L) return PlaybackClock(0L, 0L, active = true)
            val head = current.track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            if (head < headBase) headBase = 0L
            val playedFrames = (head - headBase).coerceIn(0L, totalFrames)
            val playedMs = playedFrames * 1000L / SAMPLE_RATE
            val enqueuedMs = totalFrames * 1000L / SAMPLE_RATE
            return PlaybackClock(playedMs, enqueuedMs, active = true)
        }
    }

    /** 基于瞬时时钟快照换算 0 到 1 的已播比例；没有活跃音轨时返回 null。 */
    fun progress(): Float? {
        val snap = snapshot() ?: return null
        if (snap.enqueuedMs <= 0L) return 0f
        return (snap.playedMs.toFloat() / snap.enqueuedMs).coerceIn(0f, 1f)
    }

    /** 关闭当前音轨并重置计数，确保下一次播放从全新音轨的零点起步，规避 HAL 复位竞态与残音。 */
    fun flush() {
        stop()
    }

    private fun startLocked(): Output? {
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferSize = maxOf(minBuffer, SAMPLE_RATE * 2 / 4)
        val created = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)
                .build()
        } catch (e: Exception) {
            DiagLog.w(TAG, "无法创建播放器", error = e)
            return null
        }
        enqueuedBytes = 0L
        headBase = 0L
        requestFocusLocked()
        val fresh = Output(created)
        output = fresh
        try {
            created.play()
        } catch (e: IllegalStateException) {
            DiagLog.w(TAG, "play failed", error = e)
        }
        fresh.session.start()
        return fresh
    }

    /** 一段会话的写入线程收尾：还是当前这一段才撤焦点，音轨一律由它自己释放。 */
    private fun finish(finished: Output) {
        synchronized(lock) {
            if (output === finished) {
                output = null
                abandonFocusLocked()
            }
        }
        release(finished.track)
    }

    /** 只发停止信号并归零计数，句柄由写入线程自己释放，主线程不做 join。 */
    fun stop() {
        val stopped = synchronized(lock) {
            enqueuedBytes = 0L
            headBase = 0L
            val current = output
            if (current != null) {
                output = null
                abandonFocusLocked()
            }
            current
        } ?: return
        stopped.session.finish()
    }

    private fun release(target: AudioTrack) {
        try {
            target.pause()
            target.flush()
        } catch (e: IllegalStateException) {
            DiagLog.w(TAG, "pause on dead track", error = e)
        }
        try {
            target.release()
        } catch (e: Exception) {
            DiagLog.w(TAG, "release failed", error = e)
        }
    }

    private fun requestFocusLocked() {
        val manager = audioManager ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        manager.requestAudioFocus(request)
    }

    private fun abandonFocusLocked() {
        val manager = audioManager ?: return
        focusRequest?.let { manager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val TAG = "AudioPlayer"
    }
}

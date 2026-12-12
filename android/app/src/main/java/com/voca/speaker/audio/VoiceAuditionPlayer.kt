package com.voca.speaker.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.speech.SpeechSynthesizerFactory
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVoiceCatalog
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class VoiceAuditionState(
    val activeKey: String? = null,
    val loading: Boolean = false,
)

/**
 * 音色试听播放器：优先拉取官网静态短音频并缓存到 cache/voice_previews，
 * 静态样例缺席且已填凭据时复用现有合成引擎实时生成短句并缓存播放。
 */
class VoiceAuditionPlayer(
    context: Context,
    private val client: OkHttpClient = sharedClient,
) {
    private val cacheDir = File(context.cacheDir, "voice_previews")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(VoiceAuditionState())
    val state: StateFlow<VoiceAuditionState> = _state.asStateFlow()

    private var job: Job? = null
    private var player: MediaPlayer? = null

    fun toggle(
        vendorKey: String,
        voiceId: String,
        fallbackSettings: TtsSettings? = null,
        onNotice: (String) -> Unit = {},
    ) {
        val key = keyOf(vendorKey, voiceId)
        if (_state.value.activeKey == key) {
            stop()
            return
        }
        stop()
        _state.value = VoiceAuditionState(activeKey = key, loading = true)
        job = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    resolveAudioFile(vendorKey, voiceId, fallbackSettings)
                }
                if (_state.value.activeKey != key) return@launch
                if (file == null) {
                    _state.value = VoiceAuditionState()
                    onNotice(if (fallbackSettings != null) "试听生成失败，请稍后重试" else "请先填写凭据试听")
                    return@launch
                }
                playFile(key, file, onNotice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagLog.log("AUDITION", "fail key=$key err=${e.message}")
                if (_state.value.activeKey == key) {
                    _state.value = VoiceAuditionState()
                    onNotice("试听失败，请稍后重试")
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        releasePlayer()
        _state.value = VoiceAuditionState()
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private suspend fun resolveAudioFile(
        vendorKey: String,
        voiceId: String,
        fallbackSettings: TtsSettings?,
    ): File? {
        cacheDir.mkdirs()
        val safeId = voiceId.trim().replace(":", "_")
        val baseName = "${vendorKey.lowercase()}_$safeId"
        val mp3File = File(cacheDir, "$baseName.mp3")
        if (mp3File.exists() && mp3File.length() > MIN_AUDIO_BYTES) return mp3File
        val wavFile = File(cacheDir, "$baseName.wav")
        if (wavFile.exists() && wavFile.length() > MIN_AUDIO_BYTES) return wavFile

        val staticBytes = fetchStaticPreview(TtsVoiceCatalog.previewUrl(vendorKey, voiceId))
        if (staticBytes != null && staticBytes.size > MIN_AUDIO_BYTES) {
            mp3File.writeBytes(staticBytes)
            return mp3File
        }

        if (fallbackSettings == null) return null
        val synth = SpeechSynthesizerFactory.create(fallbackSettings) ?: return null
        val pcmOut = ByteArrayOutputStream()
        val result = synth.synthesize(SAMPLE_TEXT) { chunk ->
            synchronized(pcmOut) { pcmOut.write(chunk) }
        }
        if (result !is TtsResult.Done) return null
        val pcm = pcmOut.toByteArray()
        if (pcm.size < MIN_AUDIO_BYTES) return null
        wavFile.writeBytes(Pcm.wavBytes(pcm, sampleRate = Pcm.DOWNLINK_RATE))
        return wavFile
    }

    private fun fetchStaticPreview(url: String): ByteArray? = runCatching {
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body.bytes()
        }
    }.getOrNull()

    private fun playFile(key: String, file: File, onNotice: (String) -> Unit) {
        releasePlayer()
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener {
                if (_state.value.activeKey == key) {
                    releasePlayer()
                    _state.value = VoiceAuditionState()
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                if (_state.value.activeKey == key) {
                    releasePlayer()
                    _state.value = VoiceAuditionState()
                    onNotice("试听播放失败")
                }
                true
            }
            mp.prepare()
            mp.start()
            player = mp
            _state.value = VoiceAuditionState(activeKey = key, loading = false)
        } catch (e: Exception) {
            runCatching { mp.release() }
            DiagLog.log("AUDITION", "play err=${e.message}")
            _state.value = VoiceAuditionState()
            onNotice("试听播放失败")
        }
    }

    private fun releasePlayer() {
        val mp = player ?: return
        player = null
        runCatching {
            if (mp.isPlaying) mp.stop()
        }
        runCatching { mp.release() }
    }

    companion object {
        private const val MIN_AUDIO_BYTES = 1024
        const val SAMPLE_TEXT =
            "Hey! Ready to practice some natural English today? Take your time, and just say whatever comes to mind."

        private val sharedClient: OkHttpClient by lazy {
            VocaNet.client(connectSec = 8, readSec = 15, writeSec = 10)
        }

        fun keyOf(vendorKey: String, voiceId: String): String =
            "${vendorKey.lowercase()}:${voiceId.trim()}"
    }
}

package com.voca.speaker

import android.content.Context
import com.voca.speaker.audio.TurnAudioStore
import com.voca.speaker.data.ClientReporter
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.RemoteConfigStore
import com.voca.speaker.data.SessionStore
import com.voca.speaker.data.analysis.ModelCatalogStore
import com.voca.speaker.data.db.VocaDatabase
import com.voca.speaker.data.db.VocaDb
import com.voca.speaker.data.hosted.HostedAccountClient
import com.voca.speaker.data.net.NetworkMonitor
import com.voca.speaker.data.settings.SettingsStore
import com.voca.speaker.domain.CoreLexicon
import com.voca.speaker.domain.CoreLexiconAssetName
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

interface DispatcherProvider {
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
    val main: CoroutineDispatcher
}

object DefaultDispatcherProvider : DispatcherProvider {
    override val io: CoroutineDispatcher
        get() = Dispatchers.IO

    override val default: CoroutineDispatcher
        get() = Dispatchers.Default

    override val main: CoroutineDispatcher
        get() = Dispatchers.Main
}

/**
 * 进程级单实例依赖容器：全部成员按需惰性初始化，冷启动不提前触发 Keystore、数据库或网络回调，
 * 同时确保会话库与模型清单共用同一份 [VocaDatabase]。
 */
class AppContainer(
    appContext: Context,
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    private val appCtx: Context = appContext.applicationContext ?: appContext

    val db: VocaDatabase by lazy { VocaDb.open(appCtx) }
    val settingsStore: SettingsStore by lazy { SettingsStore(appCtx) }
    val sessionStore: SessionStore by lazy { SessionStore(db) }
    val modelCatalogStore: ModelCatalogStore by lazy { ModelCatalogStore(db) }
    val turnAudioStore: TurnAudioStore by lazy { TurnAudioStore(appCtx) }
    val hostedClient: HostedAccountClient by lazy { HostedAccountClient() }

    private val networkMonitorLazy = lazy { NetworkMonitor(appCtx) }
    val networkMonitor: NetworkMonitor by networkMonitorLazy

    val remoteConfigStore: RemoteConfigStore by lazy { RemoteConfigStore(appCtx) }
    val clientReporter: ClientReporter by lazy { ClientReporter() }
    val coreLexicon: CoreLexicon by lazy {
        runCatching {
            appCtx.assets.open(CoreLexiconAssetName).bufferedReader().use { CoreLexicon.parse(it.readText()) }
        }.getOrDefault(CoreLexicon.Empty)
    }

    internal fun close() {
        if (networkMonitorLazy.isInitialized()) {
            runCatching { networkMonitorLazy.value.close() }
        }
    }
}

/**
 * 单一应用依赖图入口：按 applicationContext 幂等缓存进程级 [AppContainer]，
 * 兼顾生产冷启动与跳过 [VocaApp.onCreate] 的单元测试环境。
 */
object AppGraph {

    private const val TAG = "AppGraph"

    private class Holder(
        val ownerContext: Context,
        val container: AppContainer,
    )

    @Volatile
    private var holder: Holder? = null

    private val trimCallbacks = CopyOnWriteArrayList<(Int) -> Unit>()

    fun init(context: Context) {
        get(context)
    }

    fun get(context: Context): AppContainer {
        val appContext = context.applicationContext ?: context
        val current = holder
        if (current != null && current.ownerContext === appContext) {
            return current.container
        }
        return synchronized(this) {
            val cached = holder
            if (cached != null && cached.ownerContext === appContext) {
                cached.container
            } else {
                // 单测会在用例之间切换 Application 实例；先释放旧容器的网络回调再重建。
                if (cached != null && cached.ownerContext !== appContext) {
                    holder = null
                    cached.container.close()
                }
                val created = AppContainer(appContext)
                holder = Holder(appContext, created)
                created
            }
        }
    }

    fun registerTrimCallback(callback: (Int) -> Unit): () -> Unit {
        if (!trimCallbacks.contains(callback)) {
            trimCallbacks.add(callback)
        }
        return { trimCallbacks.remove(callback) }
    }

    fun unregisterTrimCallback(callback: (Int) -> Unit) {
        trimCallbacks.remove(callback)
    }

    fun onTrimMemory(level: Int) {
        DiagLog.w(TAG, "trim_memory", mapOf("level" to level))
        for (callback in trimCallbacks) {
            runCatching { callback(level) }
                .onFailure { error ->
                    DiagLog.w(TAG, "trim callback failed", mapOf("level" to level), error)
                }
        }
    }

    internal fun resetForTest() {
        val previous = synchronized(this) {
            val cached = holder
            holder = null
            cached
        }
        previous?.container?.close()
        trimCallbacks.clear()
    }
}

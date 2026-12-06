package com.voca.speaker.data.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 监听具备公网可达且通过连通性校验的网络集合，避免 Wi-Fi 与蜂窝切换瞬间误报断网。
 * 在无系统权限或单测环境抛 SecurityException 时回落为在线，不误拦截请求。
 */
class NetworkMonitor internal constructor(
    private val connectivityManager: ConnectivityManager?,
) : Closeable {

    constructor(context: Context) : this(
        runCatching {
            val app = context.applicationContext ?: context
            app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull(),
    )

    private val lock = Any()
    private val validatedNetworks = mutableSetOf<Network>()
    private val closed = AtomicBoolean(false)
    private var registered = false

    private val _isOnline = MutableStateFlow(initialOnlineState())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(lock) {
                validatedNetworks += network
                _isOnline.value = true
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            synchronized(lock) {
                if (networkCapabilities.isValidatedInternet()) {
                    validatedNetworks += network
                } else {
                    validatedNetworks -= network
                }
                _isOnline.value = validatedNetworks.isNotEmpty()
            }
        }

        override fun onLost(network: Network) {
            synchronized(lock) {
                validatedNetworks -= network
                _isOnline.value = validatedNetworks.isNotEmpty()
            }
        }

        override fun onUnavailable() {
            synchronized(lock) {
                if (validatedNetworks.isEmpty()) {
                    _isOnline.value = false
                }
            }
        }
    }

    init {
        val cm = connectivityManager
        if (cm != null) {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .build()
            try {
                cm.registerNetworkCallback(request, callback)
                registered = true
            } catch (_: SecurityException) {
                _isOnline.value = true
            } catch (_: RuntimeException) {
                _isOnline.value = true
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (registered) {
            registered = false
            runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
        }
        synchronized(lock) { validatedNetworks.clear() }
    }

    private fun initialOnlineState(): Boolean {
        val cm = connectivityManager ?: return true
        return try {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            if (caps.isValidatedInternet()) {
                synchronized(lock) { validatedNetworks += active }
                true
            } else {
                false
            }
        } catch (_: SecurityException) {
            true
        } catch (_: RuntimeException) {
            true
        }
    }

    private fun NetworkCapabilities.isValidatedInternet(): Boolean =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

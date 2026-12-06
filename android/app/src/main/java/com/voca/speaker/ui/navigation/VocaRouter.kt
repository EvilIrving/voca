package com.voca.speaker.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList

@Immutable
sealed interface VocaRoute {
    val key: String

    data object Chat : VocaRoute {
        override val key: String = "chat"
    }

    data object Vocab : VocaRoute {
        override val key: String = "vocab"
    }

    data object Settings : VocaRoute {
        override val key: String = "settings"
    }

    companion object {
        private const val DeepLinkScheme = "voca"

        fun fromKey(key: String): VocaRoute? = when (key.trim().lowercase()) {
            Chat.key -> Chat
            Vocab.key -> Vocab
            Settings.key -> Settings
            else -> null
        }

        // 手动拆分 scheme 与 host 而不依赖 android.net.Uri，保证纯 JVM 单元测试与运行时行为一致。
        fun fromDeepLink(uri: String): VocaRoute? {
            val trimmed = uri.trim()
            if (trimmed.isEmpty()) return null
            val schemeSeparator = trimmed.indexOf("://")
            if (schemeSeparator <= 0) return null
            if (!trimmed.substring(0, schemeSeparator).equals(DeepLinkScheme, ignoreCase = true)) {
                return null
            }
            val remainder = trimmed.substring(schemeSeparator + 3)
            val hostEnd = remainder.indexOfAny(charArrayOf('/', '?', '#')).let {
                if (it < 0) remainder.length else it
            }
            val host = remainder.substring(0, hostEnd)
            if (host.isEmpty()) return null
            val pathEnd = remainder.indexOfAny(charArrayOf('?', '#')).let {
                if (it < 0) remainder.length else it
            }
            val path = remainder.substring(hostEnd, pathEnd).trim('/')
            if (path.isNotEmpty()) return null
            return fromKey(host)
        }
    }
}

/**
 * 声明式路由栈：以 [VocaRoute.Chat] 为不可弹出的根页面，顶层页面去重且回退时不形成循环，
 * 栈状态由 [SnapshotStateList] 持有以便 Compose 直接订阅变化，并可无损编码恢复。
 */
@Stable
class VocaRouter(
    initialStack: List<VocaRoute> = listOf(VocaRoute.Chat),
    private val guard: ((VocaRoute) -> VocaRoute?)? = null,
) {
    private val _backStack: SnapshotStateList<VocaRoute> = mutableStateListOf<VocaRoute>().apply {
        addAll(normalizeStack(initialStack))
    }

    val backStack: List<VocaRoute> get() = _backStack.toList()

    val current: VocaRoute get() = _backStack.last()

    val canPop: Boolean get() = _backStack.size > 1

    fun navigate(route: VocaRoute) {
        navigateInternal(route)
    }

    fun pop(): Boolean {
        if (_backStack.size <= 1) return false
        _backStack.removeAt(_backStack.lastIndex)
        return true
    }

    fun popToRoot() {
        if (_backStack.isEmpty()) {
            _backStack.add(VocaRoute.Chat)
            return
        }
        if (_backStack[0] != VocaRoute.Chat) {
            _backStack.clear()
            _backStack.add(VocaRoute.Chat)
            return
        }
        while (_backStack.size > 1) {
            _backStack.removeAt(_backStack.lastIndex)
        }
    }

    fun handleDeepLink(uri: String): Boolean {
        val route = VocaRoute.fromDeepLink(uri) ?: return false
        return navigateInternal(route)
    }

    fun encodeState(): List<String> = _backStack.map { it.key }

    private fun navigateInternal(route: VocaRoute): Boolean {
        val target = if (guard != null) {
            guard.invoke(route) ?: return false
        } else {
            route
        }
        val existingIndex = _backStack.indexOf(target)
        if (existingIndex >= 0) {
            // 已在栈内的顶层路由直接清退其上方页面，杜绝重复压栈与来回跳转回退死循环。
            while (_backStack.size > existingIndex + 1) {
                _backStack.removeAt(_backStack.lastIndex)
            }
            return true
        }
        _backStack.add(target)
        return true
    }

    companion object {
        fun restore(
            keys: List<String>,
            guard: ((VocaRoute) -> VocaRoute?)? = null,
        ): VocaRouter {
            val routes = keys.mapNotNull(VocaRoute::fromKey)
            return VocaRouter(initialStack = normalizeStack(routes), guard = guard)
        }

        private fun normalizeStack(routes: List<VocaRoute>): List<VocaRoute> {
            val normalized = mutableListOf<VocaRoute>(VocaRoute.Chat)
            for (route in routes) {
                val existing = normalized.indexOf(route)
                if (existing >= 0) {
                    while (normalized.size > existing + 1) {
                        normalized.removeAt(normalized.lastIndex)
                    }
                } else {
                    normalized.add(route)
                }
            }
            return normalized
        }
    }
}

@Composable
fun rememberVocaRouter(
    guard: ((VocaRoute) -> VocaRoute?)? = null,
): VocaRouter {
    val currentGuard = rememberUpdatedState(guard)
    // 路由守卫常捕获最新页面状态，通过持久委托桥接避免守卫引用变化触发路由栈重建。
    val delegatingGuard: (VocaRoute) -> VocaRoute? = remember {
        { route ->
            val active = currentGuard.value
            if (active == null) route else active(route)
        }
    }
    val saver = remember(delegatingGuard) {
        listSaver<VocaRouter, String>(
            save = { it.encodeState() },
            restore = { keys -> VocaRouter.restore(keys, guard = delegatingGuard) },
        )
    }
    return rememberSaveable(saver = saver) {
        VocaRouter(guard = delegatingGuard)
    }
}

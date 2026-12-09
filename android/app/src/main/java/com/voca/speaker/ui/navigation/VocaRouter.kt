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
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.ui.chat.TopupSuccessKind

enum class NightEditorKind(val wire: String, val title: String) {
    Prompt("prompt", "系统提示词"),
    Memory("memory", "全局记忆");

    companion object {
        fun of(wire: String?): NightEditorKind? = entries.firstOrNull { it.wire == wire }
    }
}

@Immutable
sealed interface VocaRoute {
    val key: String

    data object Onboarding : VocaRoute {
        override val key: String = "onboarding"
    }

    data object Chat : VocaRoute {
        override val key: String = "chat"
    }

    data object Vocab : VocaRoute {
        override val key: String = "vocab"
    }

    data class VocabDetail(val word: String) : VocaRoute {
        override val key: String = "vocab_detail:$word"
    }

    data object BlindTest : VocaRoute {
        override val key: String = "blind_test"
    }

    data object Profile : VocaRoute {
        override val key: String = "profile"
    }

    data object Topup : VocaRoute {
        override val key: String = "topup"
    }

    data class TopupSuccess(
        val addedCredits: Long,
        val totalCredits: Long,
        val kind: TopupSuccessKind = TopupSuccessKind.Pack,
        val detail: String = "",
    ) : VocaRoute {
        override val key: String = if (kind == TopupSuccessKind.Pack && detail.isEmpty()) {
            "topup_success:$addedCredits:$totalCredits"
        } else {
            "topup_success:$addedCredits:$totalCredits:${kind.wire}:$detail"
        }
    }

    data object Settings : VocaRoute {
        override val key: String = "settings"
    }

    data class ProviderDetail(val group: ProviderGroup) : VocaRoute {
        override val key: String = "provider_detail:${group.name.lowercase()}"
    }

    data class TextEditor(val kind: NightEditorKind) : VocaRoute {
        override val key: String = "editor:${kind.wire}"
    }

    companion object {
        private const val DeepLinkScheme = "voca"

        fun fromKey(key: String): VocaRoute? {
            val raw = key.trim()
            val lower = raw.lowercase()
            return when {
                lower == Onboarding.key -> Onboarding
                lower == Chat.key -> Chat
                lower == Vocab.key -> Vocab
                lower == BlindTest.key -> BlindTest
                lower == Profile.key -> Profile
                lower == Topup.key -> Topup
                lower == Settings.key -> Settings
                raw.startsWith("vocab_detail:") -> {
                    val word = raw.removePrefix("vocab_detail:")
                    if (word.isNotBlank()) VocabDetail(word) else null
                }
                raw.startsWith("topup_success:") -> {
                    val parts = raw.removePrefix("topup_success:").split(":", limit = 4)
                    val added = parts.getOrNull(0)?.toLongOrNull() ?: return null
                    val total = parts.getOrNull(1)?.toLongOrNull() ?: return null
                    val kind = TopupSuccessKind.of(parts.getOrNull(2))
                    val detail = parts.getOrNull(3).orEmpty()
                    TopupSuccess(added, total, kind, detail)
                }
                lower.startsWith("provider_detail:") -> {
                    val gName = lower.removePrefix("provider_detail:")
                    ProviderGroup.entries.firstOrNull { it.name.lowercase() == gName }?.let(::ProviderDetail)
                }
                lower.startsWith("editor:") -> {
                    NightEditorKind.of(lower.removePrefix("editor:"))?.let(::TextEditor)
                }
                else -> null
            }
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
            return when (host.lowercase()) {
                Chat.key -> Chat
                Vocab.key -> Vocab
                Settings.key -> Settings
                Profile.key -> Profile
                Topup.key -> Topup
                else -> null
            }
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

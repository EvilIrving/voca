package com.voca.speaker.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VocaRouterTest {

    @Test
    fun `默认以对话页为根且根节点不可弹出`() {
        val router = VocaRouter()

        assertEquals(listOf(VocaRoute.Chat), router.backStack)
        assertEquals(VocaRoute.Chat, router.current)
        assertFalse(router.canPop)
        assertFalse(router.pop())
        assertEquals(VocaRoute.Chat, router.current)
    }

    @Test
    fun `入栈与逐级回退保持真实后退栈顺序`() {
        val router = VocaRouter()

        router.navigate(VocaRoute.Vocab)
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Vocab), router.backStack)
        assertEquals(VocaRoute.Vocab, router.current)
        assertTrue(router.canPop)

        router.navigate(VocaRoute.Settings)
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Vocab, VocaRoute.Settings), router.backStack)
        assertEquals(VocaRoute.Settings, router.current)

        assertTrue(router.pop())
        assertEquals(VocaRoute.Vocab, router.current)
        assertTrue(router.pop())
        assertEquals(VocaRoute.Chat, router.current)
        assertFalse(router.canPop)
        assertFalse(router.pop())
    }

    @Test
    fun `重复导航当前栈顶或栈内已有顶层页不会造成重复压栈`() {
        val router = VocaRouter()

        router.navigate(VocaRoute.Chat)
        assertEquals(listOf(VocaRoute.Chat), router.backStack)

        router.navigate(VocaRoute.Vocab)
        router.navigate(VocaRoute.Vocab)
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Vocab), router.backStack)

        router.navigate(VocaRoute.Settings)
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Vocab, VocaRoute.Settings), router.backStack)

        // 跳回栈内已存在的生词页时清退其上方设置页，避免后退死循环。
        router.navigate(VocaRoute.Vocab)
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Vocab), router.backStack)

        // 连续往返切换栈深始终封顶且无重复元素。
        repeat(6) {
            router.navigate(VocaRoute.Settings)
            router.navigate(VocaRoute.Vocab)
        }
        assertEquals(router.backStack.distinct(), router.backStack)
        assertTrue(router.backStack.size <= 3)

        router.navigate(VocaRoute.Chat)
        assertEquals(listOf(VocaRoute.Chat), router.backStack)
        assertFalse(router.canPop)
    }

    @Test
    fun `popToRoot 一次收口回对话页且幂等`() {
        val router = VocaRouter()
        router.navigate(VocaRoute.Vocab)
        router.navigate(VocaRoute.Settings)

        router.popToRoot()
        assertEquals(listOf(VocaRoute.Chat), router.backStack)
        assertFalse(router.canPop)

        router.popToRoot()
        assertEquals(listOf(VocaRoute.Chat), router.backStack)
    }

    @Test
    fun `路由守卫支持拦截与重定向`() {
        val blocking = VocaRouter(guard = { route -> if (route == VocaRoute.Settings) null else route })
        blocking.navigate(VocaRoute.Settings)
        assertEquals(VocaRoute.Chat, blocking.current)
        assertFalse(blocking.handleDeepLink("voca://settings"))

        blocking.navigate(VocaRoute.Vocab)
        assertEquals(VocaRoute.Vocab, blocking.current)

        val redirecting = VocaRouter(guard = { route -> if (route == VocaRoute.Vocab) VocaRoute.Settings else route })
        redirecting.navigate(VocaRoute.Vocab)
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Settings), redirecting.backStack)
        redirecting.navigate(VocaRoute.Vocab)
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Settings), redirecting.backStack)
    }

    @Test
    fun `深链解析覆盖合法路由、大小写与查询参数并拒绝非法链接`() {
        assertEquals(VocaRoute.Chat, VocaRoute.fromDeepLink("voca://chat"))
        assertEquals(VocaRoute.Vocab, VocaRoute.fromDeepLink("voca://vocab"))
        assertEquals(VocaRoute.Settings, VocaRoute.fromDeepLink("voca://settings"))
        assertEquals(VocaRoute.Settings, VocaRoute.fromDeepLink("  VOCA://Settings/  "))
        assertEquals(VocaRoute.Vocab, VocaRoute.fromDeepLink("voca://vocab?filter=due"))
        assertEquals(VocaRoute.Chat, VocaRoute.fromDeepLink("voca://chat#top"))

        assertNull(VocaRoute.fromDeepLink(""))
        assertNull(VocaRoute.fromDeepLink("https://vocab"))
        assertNull(VocaRoute.fromDeepLink("voca://"))
        assertNull(VocaRoute.fromDeepLink("voca://unknown"))
        assertNull(VocaRoute.fromDeepLink("voca://settings/nested"))

        val router = VocaRouter()
        assertTrue(router.handleDeepLink("voca://vocab"))
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Vocab), router.backStack)
        assertTrue(router.handleDeepLink("voca://vocab"))
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Vocab), router.backStack)
        assertFalse(router.handleDeepLink("https://voca.onecat.work/settings"))
        assertEquals(VocaRoute.Vocab, router.current)
    }

    @Test
    fun `编码与恢复无损还原路由栈并安全兜底异常键列表`() {
        val router = VocaRouter()
        router.navigate(VocaRoute.Vocab)
        router.navigate(VocaRoute.Settings)

        val encoded = router.encodeState()
        assertEquals(listOf("chat", "vocab", "settings"), encoded)

        val restored = VocaRouter.restore(encoded)
        assertEquals(router.backStack, restored.backStack)
        assertEquals(VocaRoute.Settings, restored.current)
        assertTrue(restored.canPop)

        val fallback = VocaRouter.restore(listOf("", "nonexistent"))
        assertEquals(listOf(VocaRoute.Chat), fallback.backStack)

        val anchored = VocaRouter.restore(listOf("unknown", "settings", "settings"))
        assertEquals(listOf(VocaRoute.Chat, VocaRoute.Settings), anchored.backStack)
        assertTrue(anchored.pop())
        assertEquals(VocaRoute.Chat, anchored.current)

        val guarded = VocaRouter.restore(listOf("chat"), guard = { null })
        guarded.navigate(VocaRoute.Vocab)
        assertEquals(VocaRoute.Chat, guarded.current)
    }

    @Test
    fun `fromKey 兼容大小写空白并拒绝未知键`() {
        assertEquals(VocaRoute.Chat, VocaRoute.fromKey("chat"))
        assertEquals(VocaRoute.Vocab, VocaRoute.fromKey(" VOCAB "))
        assertEquals(VocaRoute.Settings, VocaRoute.fromKey("Settings"))
        assertEquals(VocaRoute.Profile, VocaRoute.fromKey("profile"))
        assertEquals(VocaRoute.Topup, VocaRoute.fromKey("topup"))
        assertEquals(VocaRoute.BlindTest, VocaRoute.fromKey("blind_test"))
        assertEquals(VocaRoute.VocabDetail("snowed under"), VocaRoute.fromKey("vocab_detail:snowed under"))
        assertEquals(VocaRoute.TopupSuccess(1000L, 2280L), VocaRoute.fromKey("topup_success:1000:2280"))
        assertEquals(
            VocaRoute.ProviderDetail(com.voca.speaker.domain.ProviderGroup.Text),
            VocaRoute.fromKey("provider_detail:text"),
        )
        assertEquals(VocaRoute.TextEditor(NightEditorKind.Memory), VocaRoute.fromKey("editor:memory"))
        assertNull(VocaRoute.fromKey(""))
        assertNull(VocaRoute.fromKey("review"))
    }
}

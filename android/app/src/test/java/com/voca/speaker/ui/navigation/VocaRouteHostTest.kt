package com.voca.speaker.ui.navigation

import com.voca.speaker.domain.ProviderGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VocaRouteHostTest {

    @Test
    fun `水平层级页与纵向模态页的空间轴与顶栏返回语义一致`() {
        assertEquals(RoutePresentation.Horizontal, VocaRoute.Settings.presentation())
        assertEquals(RoutePresentation.Horizontal, VocaRoute.Profile.presentation())
        assertEquals(RoutePresentation.Horizontal, VocaRoute.Topup.presentation())
        assertEquals(RoutePresentation.Horizontal, VocaRoute.Vocab.presentation())
        assertEquals(RoutePresentation.Horizontal, VocaRoute.VocabDetail("snowed under").presentation())
        assertEquals(RoutePresentation.Horizontal, VocaRoute.ProviderDetail(ProviderGroup.Text).presentation())
        assertEquals(RoutePresentation.Horizontal, VocaRoute.TextEditor(NightEditorKind.Prompt).presentation())

        assertEquals(RoutePresentation.Vertical, VocaRoute.BlindTest.presentation())
        assertEquals(RoutePresentation.Vertical, VocaRoute.Onboarding.presentation())
        assertEquals(RoutePresentation.Vertical, VocaRoute.TopupSuccess(1000L, 1200L).presentation())
    }

    @Test
    fun `压入子页保持父页留在栈内不退场，弹出子页时仅子页进入退场并保留载荷`() {
        val step1 = reconcileRouteEntries(emptyList(), listOf(VocaRoute.Settings))
        assertEquals(listOf(RouteRenderEntry(VocaRoute.Settings, RoutePresentation.Horizontal, false)), step1)

        val promptRoute = VocaRoute.TextEditor(NightEditorKind.Prompt)
        val step2 = reconcileRouteEntries(step1, listOf(VocaRoute.Settings, promptRoute))
        assertEquals(2, step2.size)
        assertEquals(VocaRoute.Settings, step2[0].route)
        assertFalse(step2[0].exiting)
        assertEquals(promptRoute, step2[1].route)
        assertFalse(step2[1].exiting)

        // 返回设置页：设置页原地不动，系统提示词保留完整路由载荷并进入退场态。
        val step3 = reconcileRouteEntries(step2, listOf(VocaRoute.Settings))
        assertEquals(2, step3.size)
        assertEquals(VocaRoute.Settings, step3[0].route)
        assertFalse(step3[0].exiting)
        assertEquals(promptRoute, step3[1].route)
        assertTrue(step3[1].exiting)
    }

    @Test
    fun `退场中途再次点入同一路由原地复用并取消退场`() {
        val promptRoute = VocaRoute.TextEditor(NightEditorKind.Prompt)
        val exiting = listOf(
            RouteRenderEntry(VocaRoute.Settings, RoutePresentation.Horizontal, false),
            RouteRenderEntry(promptRoute, RoutePresentation.Horizontal, true),
        )
        val reopened = reconcileRouteEntries(exiting, listOf(VocaRoute.Settings, promptRoute))
        assertEquals(2, reopened.size)
        assertEquals(promptRoute, reopened[1].route)
        assertFalse(reopened[1].exiting)
    }

    @Test
    fun `深栈 popToRoot 直接丢弃被遮挡中间页只让可见顶层页单次退场`() {
        val success = VocaRoute.TopupSuccess(1000L, 2280L)
        val deep = listOf(
            RouteRenderEntry(VocaRoute.Profile, RoutePresentation.Horizontal, false),
            RouteRenderEntry(VocaRoute.Topup, RoutePresentation.Horizontal, false),
            RouteRenderEntry(success, RoutePresentation.Vertical, false),
        )
        val afterPopToRoot = reconcileRouteEntries(deep, emptyList())
        assertEquals(1, afterPopToRoot.size)
        assertEquals(success, afterPopToRoot[0].route)
        assertTrue(afterPopToRoot[0].exiting)
        assertEquals(RoutePresentation.Vertical, afterPopToRoot[0].presentation)
    }

    @Test
    fun `多层同时过渡时背景视差取同轴最大进度避免跳变`() {
        val entries = listOf(
            RouteRenderEntry(VocaRoute.TextEditor(NightEditorKind.Prompt), RoutePresentation.Horizontal, true),
            RouteRenderEntry(VocaRoute.TextEditor(NightEditorKind.Memory), RoutePresentation.Horizontal, false),
            RouteRenderEntry(VocaRoute.BlindTest, RoutePresentation.Vertical, false),
        )
        val progress = mapOf(
            "editor:prompt" to 0.7f,
            "editor:memory" to 0.25f,
            "blind_test" to 0.4f,
        )
        val influence = computeBackdropInfluence(entries) { progress[it] ?: 0f }
        assertEquals(0.7f, influence.horizontalProgress, 1e-6f)
        assertEquals(0.4f, influence.verticalProgress, 1e-6f)
    }
}

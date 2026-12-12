package com.voca.speaker.ui.theme

import com.voca.designsystem.VocaMotion

import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocaMotionTest {

    @Test
    fun `duration 与 bounce 反推刚度和阻尼比符合阻尼谐振子公式`() {
        val duration = VocaMotion.NavDurationSec
        val expectedOmega = (2.0 * PI / duration.toDouble()).toFloat()
        val expectedK = expectedOmega * expectedOmega

        assertEquals(expectedK, VocaMotion.stiffnessForDuration(duration), 1e-3f)
        assertEquals(1.0f, VocaMotion.dampingRatioForBounce(0f), 1e-6f)
        assertEquals(0.78f, VocaMotion.dampingRatioForBounce(VocaMotion.CelebrationBounce), 1e-6f)
        assertEquals(1e-4f, VocaMotion.dampingRatioForBounce(1.5f), 1e-6f)
    }

    @Test
    fun `所有导航与弹窗弹簧均满足临界阻尼且响应节奏按层级递进`() {
        assertEquals(1.0f, VocaMotion.navProgressSpec.dampingRatio, 1e-6f)
        assertEquals(1.0f, VocaMotion.drawerProgressSpec.dampingRatio, 1e-6f)
        assertEquals(1.0f, VocaMotion.modalProgressSpec.dampingRatio, 1e-6f)
        assertEquals(1.0f, VocaMotion.dialogProgressSpec.dampingRatio, 1e-6f)
        assertEquals(1.0f, VocaMotion.popupProgressSpec.dampingRatio, 1e-6f)
        assertEquals(1.0f, VocaMotion.toastProgressSpec.dampingRatio, 1e-6f)

        // 高频弹窗/菜单最轻快，水平导航利落居中，纵向模态略沉稳。
        assertTrue(VocaMotion.popupProgressSpec.stiffness > VocaMotion.dialogProgressSpec.stiffness)
        assertTrue(VocaMotion.dialogProgressSpec.stiffness > VocaMotion.navProgressSpec.stiffness)
        assertTrue(VocaMotion.navProgressSpec.stiffness > VocaMotion.modalProgressSpec.stiffness)

        // 庆祝动画允许温和过冲。
        assertTrue(VocaMotion.celebrationScaleSpec.dampingRatio < 1.0f)
    }

    @Test
    fun `临界阻尼解析解单调递增且在目标时长内收敛到九成八以上`() {
        val d = VocaMotion.NavDurationSec
        var prev = 0f
        for (step in 1..40) {
            val t = d * (step / 20f)
            val y = VocaMotion.settleCrit(t, d)
            assertTrue("临界阻尼曲线不可回落过冲", y >= prev && y <= 1f)
            prev = y
        }
        val atDuration = VocaMotion.settleCrit(d, d)
        assertTrue("一个目标时长内应收敛至 0.98 以上，实测=$atDuration", atDuration >= 0.985f)
    }
}

package com.voca.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class SkinTokensTest {

    private fun contrastRatio(fg: Color, bg: Color): Float {
        val l1 = fg.luminance()
        val l2 = bg.luminance()
        return (max(l1, l2) + 0.05f) / (min(l1, l2) + 0.05f)
    }

    @Test
    fun allSkinsMeetContrastAndCompletenessContract() {
        assertTrue(SkinRegistry.all.isNotEmpty())
        for (skin in SkinRegistry.all) {
            val c = skin.colors
            assertEquals("${skin.id.wire} heat stops", 5, c.heat.size)

            val pairs = listOf(
                "text1/canvas" to (c.text1 to c.canvas),
                "text2/canvas" to (c.text2 to c.canvas),
                "text3/canvas" to (c.text3 to c.canvas),
                "text1/surface" to (c.text1 to c.surface),
                "text3/surface" to (c.text3 to c.surface),
                "onYou/you" to (c.onYou to c.you),
                "onAccent/accent" to (c.onAccent to c.accent),
                "danger/canvas" to (c.danger to c.canvas),
            )
            for ((label, pair) in pairs) {
                val ratio = contrastRatio(pair.first, pair.second)
                assertTrue(
                    "${skin.id.wire} $label contrast=${"%.2f".format(ratio)} < 4.5",
                    ratio >= 4.5f,
                )
            }
        }
    }

    @Test
    fun pressedColorAlwaysDiffersFromRestingColor() {
        for (skin in SkinRegistry.all) {
            val c = skin.colors
            val samples = listOf(
                Color.Transparent,
                c.surface,
                c.surfaceRaised,
                c.you,
                c.youTint,
                c.danger,
            )
            for (resting in samples) {
                val pressed = resting.pressed(skin.press, c.surfaceRaised)
                assertNotEquals("${skin.id.wire} pressed($resting) unchanged", resting, pressed)
            }
        }
    }

    @Test
    fun registryResolvesKnownAndFallsBackToDefault() {
        assertEquals(NightSkinTokens, SkinRegistry.of("night"))
        assertEquals(SkinRegistry.default, SkinRegistry.of(null))
        assertEquals(SkinRegistry.default, SkinRegistry.of("unknown-skin"))
    }
}

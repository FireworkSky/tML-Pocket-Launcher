package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.ui.geometry.Rect
import app.com.tmlpocket.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RailItemMotionTest {
    @Test fun mainDestinationsAndChildPageSelection() {
        val routes = listOf("home", "games", "mods", "manage", "controls", "settings")
        assertEquals(routes, mainRail.map { it.first })
        for (route in routes) assertEquals(route, mainRailRoute(route))
        assertEquals(R.drawable.launcher_wrench, routeIcon("manage"))
        for (route in listOf("versions", "installed-versions")) assertEquals("games", mainRailRoute(route))
        for (route in listOf("workshop", "workshop-resources", "mod-projects")) assertEquals("mods", mainRailRoute(route))
        for (route in listOf("textures", "packs", "players", "worlds")) assertEquals("manage", mainRailRoute(route))
    }

    @Test fun tapFeedbackRespectsPreferencesAndEndsAtRest() {
        assertTrue(railTapAnimationEnabled(motionEnabled = true, returningToGame = false))
        assertEquals(false, railTapAnimationEnabled(motionEnabled = false, returningToGame = false))
        assertEquals(false, railTapAnimationEnabled(motionEnabled = true, returningToGame = true))
        assertEquals(1500, RailTapMillis)
        assertEquals(1f, railTapScale(0f), 0f)
        assertEquals(1.5f, railTapScale(.5f), .0001f)
        assertEquals(1f, railTapScale(1f), 0f)
        assertEquals(0f, railTapEmphasis(0f), 0f)
        assertEquals(1f, railTapEmphasis(.5f), .0001f)
        assertEquals(0f, railTapEmphasis(1f), 0f)
    }

    @Test fun gesturesFinishAtTheirOriginalSpeedWhileFeedbackLasts1500ms() {
        for ((route, duration) in mapOf("settings" to 650, "games" to 480, "home" to 440,
            "mods" to 440, "controls" to 440, "manage" to 440)) {
            val midpoint = duration / (2f * RailTapMillis)
            assertEquals(.5f, railGlyphProgress(route, midpoint), .0001f)
            assertEquals(1.5f, railTapScale(railGlyphProgress(route, midpoint)), .0001f)
            assertEquals(1f, railGlyphProgress(route, (duration + 1f) / RailTapMillis), .0001f)
            assertEquals(1f, railTapScale(railGlyphProgress(route, .9f)), .0001f)
        }
        assertTrue(railTapEmphasis(1490f / RailTapMillis) > 0f)
        assertEquals(0f, railTapEmphasis(1f), 0f)
    }

    @Test fun allSixSlotsArriveIn1500ms() {
        assertEquals(1500, RailEntranceMillis)
        for (index in mainRail.indices) {
            val start = 150 * index
            fun progress(ms: Int) = railItemFraction(ms.toFloat() / RailEntranceMillis, index)
            assertEquals(0f, progress(start), .0001f)
            assertEquals(.5f, progress(start + 375), .0001f)
            assertEquals(1f, progress(start + 750), .0001f)
            assertTrue(progress(start + 749) < 1f)
        }
    }

    @Test fun firstThreeTravelFromTopAndLastThreeFromBottomOnDifferentScreens() {
        for (height in listOf(300, 580, 900)) {
            for (index in mainRail.indices) {
                val top = height * index / 6f
                val slot = Rect(0f, top, 64f, top + height / 6f)
                val offset = railOffsetY(0f, index, slot, height)
                if (index < 3) assertEquals(0f, slot.bottom + offset, .001f)
                else assertEquals(height.toFloat(), slot.top + offset, .001f)
                assertTrue(abs(railOffsetY(.5f, index, slot, height)) < abs(offset))
                assertEquals(0f, railOffsetY(1f, index, slot, height), .001f)
            }
        }
    }
}

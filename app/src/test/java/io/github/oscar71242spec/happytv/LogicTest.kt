package io.github.oscar71242spec.happytv

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogicTest {
    @Test fun homeHasSixCardsWithSettingsLast() {
        assertEquals(6, HomeCard.entries.size)
        assertEquals(HomeCard.SETTINGS, HomeCard.entries.last())
    }

    @Test fun unknownSavedScreenFallsBackToHome() {
        assertNull(HomeCard.fromName(null))
        assertNull(HomeCard.fromName("constructor"))
        assertEquals(HomeCard.PETS, HomeCard.fromName("PETS"))
    }

    @Test fun clockUsesTwentyFourHours() {
        assertEquals("00:05", clockText(LocalDateTime.of(2026, 12, 28, 0, 5)))
        assertEquals("23:09", clockText(LocalDateTime.of(2026, 12, 28, 23, 9)))
    }

    @Test fun dateIsTraditionalChinese() {
        assertEquals("12月28日 星期一", dateText(LocalDateTime.of(2026, 12, 28, 0, 0)))
    }

    @Test fun clockDelayAlignsToMinuteAndNeverBusyLoops() {
        assertEquals(10_000L, clockDelayMillis(0L))
        assertEquals(1_000L, clockDelayMillis(59_000L))
        assertEquals(1L, clockDelayMillis(59_999L))
    }

    @Test fun layoutScalesWithResolution() {
        assertEquals(2f, designDensity(1920, 1080), 0f)
        assertEquals(4f, designDensity(3840, 2160), 0f)
        assertEquals(1.3333f, designDensity(1280, 720), .001f)
        assertEquals(.5f, designDensity(0, 0), 0f)
    }
}

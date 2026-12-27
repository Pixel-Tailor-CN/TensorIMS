package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test

class AiLookupLimitsTest {
    @Test
    fun recommendedDefaultsMatchHighWatermark() {
        val limits = AiLookupLimits.RECOMMENDED
        assertEquals(AiLookupLimits(), limits)
        assertEquals(AiLookupLimitMode.RECOMMENDED, limits.mode)
        assertEquals(50, limits.maxRequests)
        assertEquals(80, limits.maxTools)
        assertEquals(512, limits.maxOutputKiB)
        assertEquals(512L * 1024L, limits.maxOutputBytes)
        assertFalse(limits.isUnlimited)
        assertEquals(AiLookupLimitMode.UNLIMITED, AiLookupLimits.UNLIMITED.mode)
        assertTrue(AiLookupLimits.UNLIMITED.isUnlimited)
    }

    @Test
    fun validatesCustomBoundsAndRejectsOverflow() {
        val min = AiLookupLimits.custom(3, 1, 32)
        val max = AiLookupLimits.custom(500, 2000, 16384)
        assertEquals(AiLookupLimitMode.CUSTOM, min.mode)
        assertEquals(min, AiLookupLimits.parseCustom("3", "1", "32"))
        assertEquals(max, AiLookupLimits.parseCustom("500", "2000", "16384"))
        assertEquals(16_777_216L, max.maxOutputBytes)
        for (n in listOf(0, -1, 2, 501)) {
            assertThrows(IllegalArgumentException::class.java) { AiLookupLimits.custom(n, 1, 32) }
            assertNull(AiLookupLimits.parseCustom(n.toString(), "1", "32"))
        }
        for (n in listOf(0, -5, 2001)) {
            assertThrows(IllegalArgumentException::class.java) { AiLookupLimits.custom(3, n, 32) }
            assertNull(AiLookupLimits.parseCustom("3", n.toString(), "32"))
        }
        for (n in listOf(0, -1, 31, 16385)) {
            assertThrows(IllegalArgumentException::class.java) { AiLookupLimits.custom(3, 1, n) }
            assertNull(AiLookupLimits.parseCustom("3", "1", n.toString()))
        }
        for (preset in listOf(AiLookupLimits.RECOMMENDED, AiLookupLimits.UNLIMITED)) {
            assertThrows(IllegalArgumentException::class.java) { preset.copy(maxRequests = 51) }
            assertThrows(IllegalArgumentException::class.java) { preset.copy(maxTools = 81) }
            assertThrows(IllegalArgumentException::class.java) { preset.copy(maxOutputKiB = 513) }
        }
        for (raw in listOf("", " ", "abc", "12.5", "-3", "+50", " 50", "999999999999")) {
            assertNull(AiLookupLimits.parseRequests(raw))
            assertNull(AiLookupLimits.parseTools(raw))
            assertNull(AiLookupLimits.parseOutputKiB(raw))
        }
    }
}

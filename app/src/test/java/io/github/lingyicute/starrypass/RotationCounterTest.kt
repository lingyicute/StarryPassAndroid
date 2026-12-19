package io.github.lingyicute.starrypass

import io.github.lingyicute.starrypass.ui.parseRotationCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RotationCounterTest {
    @Test
    fun `accepts the full counter range and leading zeroes`() {
        assertEquals(1, parseRotationCounter("1"))
        assertEquals(42, parseRotationCounter("0042"))
        assertEquals(9999, parseRotationCounter("9999"))
    }

    @Test
    fun `rejects invalid pastes without truncating or joining digits`() {
        for (text in listOf("", "0", "10000", "12345", "2147483648", "-1", "1.2", "1a2")) {
            assertNull(text, parseRotationCounter(text))
        }
    }
}

package downshark.engine

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class ScheduleTest {
    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, day, h, m)

    @Test fun `same day window`() {
        val s = Schedule(9 * 60, 17 * 60)
        assertFalse(s.isOpen(at(28, 8, 59))); assertTrue(s.isOpen(at(28, 9))); assertFalse(s.isOpen(at(28, 17)))
        assertEquals(at(28, 9), s.nextOpen(at(28, 3))); assertEquals(at(29, 9), s.nextOpen(at(28, 9)))
    }

    @Test fun `overnight window belongs to its first day`() {
        val s = Schedule(22 * 60, 6 * 60, days = 1)
        assertTrue(s.isOpen(at(28, 23))); assertTrue(s.isOpen(at(29, 5, 59))); assertFalse(s.isOpen(at(28, 5))); assertFalse(s.isOpen(at(29, 23)))
        assertEquals(LocalDateTime.of(2027, 1, 4, 22, 0), s.nextOpen(at(28, 22)))
        assertNull(s.copy(days = 0).nextOpen(at(28, 1))); assertFalse(s.copy(days = 0).isOpen(at(28, 23)))
    }
}

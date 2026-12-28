package downshark.engine

import java.time.LocalDateTime
import java.time.LocalTime

data class Schedule(val from: Int, val to: Int,  val days: Int = 127) {
    private fun starts(at: LocalDateTime) = days shr (at.dayOfWeek.value - 1) and 1 == 1

    fun isOpen(now: LocalDateTime): Boolean {
        val minute = now.hour * 60 + now.minute
        return when {
            from == to -> starts(now)
            from < to -> starts(now) && minute in from until to
            minute >= from -> starts(now)
            else -> minute < to && starts(now.minusDays(1))
        }
    }

    fun nextOpen(now: LocalDateTime): LocalDateTime? = (0L..7L)
        .map { now.toLocalDate().plusDays(it).atTime(LocalTime.of(from / 60, from % 60)) }
        .firstOrNull { it > now && starts(it) }
}

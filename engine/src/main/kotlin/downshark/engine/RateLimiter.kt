package downshark.engine

import kotlinx.coroutines.delay

class RateLimiter(@Volatile var bytesPerSecond: Long = 0) {
    private var nextFree = 0L

    suspend fun acquire(bytes: Int) {
        val rate = bytesPerSecond
        if (rate <= 0) return
        val waitNanos = synchronized(this) {
            val now = System.nanoTime()
            val from = maxOf(now, nextFree)
            nextFree = from + bytes * 1_000_000_000L / rate
            nextFree - now
        }
        if (waitNanos > 1_000_000) delay(waitNanos / 1_000_000)
    }
}

package downshark.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class TsJoinerTest {
    private fun packet(pid: Int, counter: Int, payload: Boolean = true) = ByteArray(188) { 5 }.also {
        it[0] = 0x47; it[1] = (pid shr 8).toByte(); it[2] = pid.toByte(); it[3] = ((if (payload) 0x10 else 0x20) or counter).toByte()
    }
    private fun join(vararg segments: ByteArray) = ByteArrayOutputStream().also { o -> TsJoiner(o).run { segments.forEach { append(it.inputStream()) } } }.toByteArray()
    private fun counters(data: ByteArray, pid: Int) = data.toList().chunked(188).filter { it[2].toInt() == pid }.map { it[3].toInt() and 15 }

    @Test fun `counters continue across segments per stream`() {
        val first = packet(1, 14) + packet(2, 3) + packet(1, 15)
        val second = packet(1, 7) + packet(2, 3) + packet(1, 7, payload = false) + packet(1, 8)
        val out = join(first, second, second)
        assertEquals(listOf(14, 15, 0, 0, 1, 2, 2, 3), counters(out, 1))
        assertEquals(listOf(3, 4, 5), counters(out, 2))
        assertEquals(8 * 188 + 3 * 188, out.size)
    }

    @Test fun `losses inside a segment stay visible`() =
        assertEquals(listOf(0, 1, 2, 5), counters(join(packet(1, 0) + packet(1, 1), packet(1, 9) + packet(1, 12)), 1))

    @Test fun `other formats are unchanged`() {
        val a = ByteArray(1000) { it.toByte() }; val b = byteArrayOf(0x47, 1, 2)
        assertArrayEquals(a + b + a, join(a, b, a))
    }
}

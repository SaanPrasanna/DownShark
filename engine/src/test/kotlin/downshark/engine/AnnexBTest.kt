package downshark.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.random.Random

class AnnexBTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun `short codes become long and long ones stay`() {
        assertArrayEquals(hex("00000001 09f0 00000001 68cb8cb2 00000001 06"), AnnexB.longStartCodes(hex("000001 09f0 00000001 68cb8cb2 000001 06")))
        assertArrayEquals(hex("aa 00000001 01"), AnnexB.longStartCodes(hex("aa 000001 01 ff"), 5))
        val clean = hex("00000001 6500000301 0002")
        assertSame(clean, AnnexB.longStartCodes(clean))
    }

    @Test fun `matches a simple implementation on random data`() {
        val random = Random(7)
        repeat(20_000) {
            val data = ByteArray(random.nextInt(24)) { random.nextInt(3).toByte() }
            val expected = data.indices.flatMap { i ->
                val start = i + 2 < data.size && data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()
                if (start && (i == 0 || data[i - 1] != 0.toByte())) listOf(0, data[i]) else listOf(data[i])
            }.toByteArray()
            assertArrayEquals(expected, AnnexB.longStartCodes(data))
        }
    }
}

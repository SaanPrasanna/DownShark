package downshark.engine

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream

class TsJoiner(private val out: OutputStream) {
    private val last = HashMap<Int, Int>()

    fun append(input: InputStream) {
        val source = BufferedInputStream(input, 1 shl 16)
        source.mark(2 * SIZE)
        val head = ByteArray(SIZE + 1)
        val isTs = source.readNBytesCompat(head) == head.size && head[0] == SYNC && head[SIZE] == SYNC
        source.reset()
        if (!isTs) { source.copyTo(out, 1 shl 16); return }
        val shift = HashMap<Int, Int>()
        val packet = ByteArray(SIZE)
        while (true) {
            val n = source.readNBytesCompat(packet)
            if (n == SIZE && packet[0] == SYNC) renumber(packet, shift)
            out.write(packet, 0, n)
            if (n < SIZE) return
        }
    }

    private fun renumber(packet: ByteArray, shift: HashMap<Int, Int>) {
        val pid = (packet[1].toInt() and 0x1F shl 8) or (packet[2].toInt() and 0xFF)
        if (pid == NULL_PID) return
        val flags = packet[3].toInt()
        val counter = flags and 0x0F
        val by = shift.getOrPut(pid) { last[pid]?.let { (it + (if (flags and 0x10 != 0) 1 else 0) - counter) and 0x0F } ?: 0 }
        val next = (counter + by) and 0x0F
        packet[3] = ((flags and 0xF0) or next).toByte()
        last[pid] = next
    }

    private fun InputStream.readNBytesCompat(target: ByteArray): Int {
        var n = 0
        while (n < target.size) { val r = read(target, n, target.size - n); if (r < 0) break; n += r }
        return n
    }

    private companion object { const val SIZE = 188; const val SYNC: Byte = 0x47; const val NULL_PID = 0x1FFF }
}

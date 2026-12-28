package downshark.engine

import java.io.ByteArrayOutputStream

object AnnexB {
    fun longStartCodes(data: ByteArray, length: Int = data.size): ByteArray {
        var out: ByteArrayOutputStream? = null
        var copied = 0
        var i = 0
        while (i + 2 < length) {
            val third = data[i + 2].toInt()
            if (third != 0 && third != 1) { i += 3; continue }
            if (third == 1 && data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (i == 0 || data[i - 1].toInt() != 0) {
                    val target = out ?: ByteArrayOutputStream(length + 64).also { out = it }
                    target.write(data, copied, i - copied)
                    target.write(0)
                    copied = i
                }
                i += 3
            } else i++
        }
        val target = out ?: return if (length == data.size) data else data.copyOf(length)
        target.write(data, copied, length - copied)
        return target.toByteArray()
    }
}

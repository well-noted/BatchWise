package io.github.wellnoted.batchwise.core.export

/**
 * A minimal zip writer: every entry stored (not compressed), names in UTF-8, a fixed timestamp so the same input
 * always gives the same bytes. A spreadsheet file (xlsx) is a zip of XML parts, and these are small, so storing
 * them is fine and every reader accepts it.
 */
object Zip {
    /** One file in the archive. */
    class Entry(val name: String, val data: ByteArray)

    fun write(entries: List<Entry>): ByteArray {
        val out = Bytes()
        val central = Bytes()
        for (e in entries) {
            val name = e.name.encodeToByteArray()
            val crc = Crc32.of(e.data)
            val offset = out.size
            // Local file header.
            out.u32(0x04034b50); out.u16(20); out.u16(UTF8_NAMES); out.u16(STORED); out.u16(DOS_TIME); out.u16(DOS_DATE)
            out.u32(crc.toLong() and 0xFFFFFFFFL); out.u32(e.data.size.toLong()); out.u32(e.data.size.toLong())
            out.u16(name.size); out.u16(0)
            out.bytes(name); out.bytes(e.data)
            // Its entry in the central directory.
            central.u32(0x02014b50); central.u16(20); central.u16(20); central.u16(UTF8_NAMES); central.u16(STORED); central.u16(DOS_TIME); central.u16(DOS_DATE)
            central.u32(crc.toLong() and 0xFFFFFFFFL); central.u32(e.data.size.toLong()); central.u32(e.data.size.toLong())
            central.u16(name.size); central.u16(0); central.u16(0); central.u16(0); central.u16(0); central.u32(0); central.u32(offset.toLong())
            central.bytes(name)
        }
        val centralOffset = out.size
        out.bytes(central.toByteArray())
        // End of central directory.
        out.u32(0x06054b50); out.u16(0); out.u16(0); out.u16(entries.size); out.u16(entries.size)
        out.u32(central.size.toLong()); out.u32(centralOffset.toLong()); out.u16(0)
        return out.toByteArray()
    }

    private const val STORED = 0
    private const val UTF8_NAMES = 0x0800

    /** 1980-01-01 00:00, the zip epoch. */
    private const val DOS_DATE = (0 shl 9) or (1 shl 5) or 1
    private const val DOS_TIME = 0

    /** A growing little-endian byte buffer. */
    private class Bytes {
        private var buf = ByteArray(1024)
        var size = 0
            private set

        private fun room(n: Int) {
            if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
        }

        fun u16(v: Int) { room(2); buf[size++] = v.toByte(); buf[size++] = (v shr 8).toByte() }
        fun u32(v: Long) { room(4); for (i in 0 until 4) buf[size++] = (v shr (8 * i)).toByte() }
        fun bytes(b: ByteArray) { room(b.size); b.copyInto(buf, size); size += b.size }
        fun toByteArray(): ByteArray = buf.copyOf(size)
    }
}

/** CRC-32 (the zip and PNG one). */
object Crc32 {
    private val table = IntArray(256) { n ->
        var c = n
        repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor -0x12477ce0 else c ushr 1 }
        c
    }

    fun of(data: ByteArray): Int {
        var c = -1
        for (b in data) c = table[(c xor b.toInt()) and 0xFF] xor (c ushr 8)
        return c.inv()
    }
}

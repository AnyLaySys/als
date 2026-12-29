package sui.k.als

import java.nio.ByteBuffer
import java.nio.ByteOrder

// All offsets and lengths passed to read are in 512-byte sectors.
internal fun probeBoot(read: (Long, Int) -> ByteArray): String {
    val head = read(0, 8192)
    val initial = identifyBoot(head.inputStream())
    if (initial.isNotEmpty() && initial != "Linux") return initial
    fun ByteArray.le() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    val data = head.le()
    for (size in listOf(512, 4096)) {
        if (head.size < size + 92 || data.getLong(size) != 0x5452415020494645L) continue
        val table = data.getLong(size + 72)
        val stride = data.getInt(size + 84)
        if (table !in 2L..1024L || stride !in 128..4096) continue
        for (i in 0 until data.getInt(size + 80).coerceIn(0, 256)) {
            val p = table.toInt() * size + i * stride
            if (p + 48 > head.size) break
            // EFI System Partition GUID in GPT byte order.
            if (data.getLong(p) != 0x11d2f81fc12a7328L ||
                data.getLong(p + 8) != 0x3bc93ec9a0004bbaL) continue
            val start = data.getLong(p + 32)
            val end = data.getLong(p + 40)
            if (start !in 2L..end || end > Long.MAX_VALUE / 8192) continue
            val factor = size / 512
            val base = start * factor
            val boot = read(base, 1)
            if (boot.size < 512 || String(boot, 82, 5, Charsets.US_ASCII) != "FAT32") continue
            val b = boot.le()
            val bytes = b.getShort(11).toInt()
            val sectors = boot[13].toInt() and 255
            val fats = boot[16].toInt()
            val root = b.getInt(44)
            if (bytes !in listOf(512,1024,2048,4096) || sectors !in 1..128 ||
                fats !in 1..2 || root < 2 || b.getInt(36) <= 0) continue
            val first = (b.getShort(14).toInt() and 65535) + fats * b.getInt(36).toLong()
            fun directory(cluster: Int): ByteArray {
                val offset = (first + (cluster - 2L) * sectors) * (bytes / 512)
                val remaining = (end - start + 1) * factor - offset
                if (cluster < 2 || remaining <= 0) return byteArrayOf()
                return read(base + offset, minOf(remaining, sectors.toLong() * (bytes / 512), 128L).toInt())
            }
            val entries = directory(root)
            for (at in 0..entries.size - 32 step 32) {
                if (entries[at].toInt() == 0) break
                if (entries[at + 11].toInt() != 16 ||
                    String(entries, at, 11, Charsets.US_ASCII).trim() != "EFI") continue
                val cluster = (entries.le().getShort(at + 20).toInt() shl 16) or
                    (entries.le().getShort(at + 26).toInt() and 65535)
                return identifyBoot(directory(cluster).inputStream()).ifEmpty { initial }
            }
            break
        }
    }
    return initial
}

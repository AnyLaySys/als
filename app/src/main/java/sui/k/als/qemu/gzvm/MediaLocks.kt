package sui.k.als.qemu.gzvm

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock

// Called on the QEMU worker thread. A short media probe may still hold a
// shared lock when a profile is first opened. Never wait with a partial set.
internal fun acquireMediaLocks(dir: File, media: Map<String, Boolean>): List<FileLock> {
    val keys = media.keys.sorted()
    val acquired = mutableListOf<FileLock>()
    val started = System.nanoTime()
    while (true) {
        var complete = false
        try {
            for (key in keys) {
                val channel = RandomAccessFile(File(dir, key), "rw").channel
                val lock = try {
                    channel.tryLock(0L, Long.MAX_VALUE, !media.getValue(key))
                } catch (error: Throwable) {
                    channel.close()
                    throw error
                }
                if (lock == null) {
                    channel.close()
                    check(System.nanoTime() - started < 2_000_000_000L) { "Disk in use: $key" }
                    break
                }
                acquired.add(lock)
            }
            complete = acquired.size == keys.size
            if (complete) return acquired
        } finally {
            if (!complete) {
                acquired.forEach { it.channel().close() }
                acquired.clear()
            }
        }
        Thread.sleep(100)
    }
}

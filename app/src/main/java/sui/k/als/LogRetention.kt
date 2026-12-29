package sui.k.als

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal object LogRetention {
    private const val DAY = 86400000L

    @Synchronized fun prune(root: File, busy: Set<String>, now: Long, profiles: Set<String>? = null): List<String> {
        var bytes = 0L
        val counts = mutableMapOf<String, Int>()
        val removed = mutableListOf<String>()
        val runs = root.listFiles().orEmpty().filter { Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }
            .flatMap { owner -> owner.listFiles().orEmpty().filter {
                Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) &&
                    runCatching { java.util.UUID.fromString(it.name).toString() == it.name }.getOrDefault(false)
            } }.map(::RunFiles)
        fun started(log: RunFiles) = runCatching { log.started }.getOrDefault(log.base.lastModified())
        for (log in runs.sortedByDescending(::started)) {
            if (log.pin.exists() || log.run in busy) continue
            val id = log.base.parentFile!!.name
            val count = counts.getOrDefault(id, 0)
            val size = log.bytes()
            val age = now - started(log)
            val orphan = profiles != null && id != "local" && id !in profiles
            val stale = if (!log.meta.isFile || orphan) age > DAY
                else age > 7 * DAY || count >= 20 || bytes + size > 256L * 1024 * 1024
            if (stale) {
                if (!log.base.exists() || log.pin.exists()) continue
                Files.walk(log.base.toPath()).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
                removed.add(log.run)
            } else {
                bytes += size
                counts[id] = count + 1
            }
        }
        root.listFiles().orEmpty().filter {
            Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) && it.list()?.isEmpty() == true
        }.forEach { it.delete() }
        return removed
    }
}

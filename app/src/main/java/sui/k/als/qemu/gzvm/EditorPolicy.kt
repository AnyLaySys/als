package sui.k.als.qemu.gzvm

internal fun editorSection(explicit: String?) = explicit.orEmpty()

internal fun finishOnly(section: String, explicit: String?) =
    section.isNotEmpty() && explicit.isNullOrEmpty()

internal fun mediaName(current: String, path: String): String = current.ifBlank {
    val file = path.substringAfterLast('/').trim()
    val stem = file.substringBeforeLast('.').ifBlank { file }
    stem.substring(0, stem.offsetByCodePoints(0, minOf(48, stem.codePointCount(0, stem.length))))
}

internal fun QemuGzvmConfig.primaryMedia(cd: Boolean, path: String): QemuGzvmConfig {
    val paths = listOf(path) + (if (cd) isoPaths else diskPaths).drop(1)
    return if (cd) copy(cdrom = true, isoPaths = paths) else copy(disk = true, diskPaths = paths)
}

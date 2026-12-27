package sui.k.als.qemu.gzvm

import android.system.Os
import android.system.OsConstants
import sui.k.als.qemu.vm.VMBackend
import sui.k.als.qemu.vm.VMNative
import sui.k.als.qemu.vm.VMNetwork
import sui.k.als.Log
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile

object QemuGzvmPreflight {
    // A separate lock inode avoids interfering with QEMU's own byte-range locks.
    // Keep the channels alive for the worker process lifetime, including native exit.
    private val locks = mutableListOf<java.nio.channels.FileLock>()

    private fun lockMedia(config: QemuGzvmConfig) {
        val media = mutableMapOf<String, Boolean>()
        fun add(path: String, writable: Boolean): String {
            val st = Os.stat(path)
            val key = "${st.st_dev}-${st.st_ino}"
            val previous = media.put(key, writable)
            check(previous == null || (!previous && !writable)) { "Duplicate writable disk: $path" }
            return key
        }
        if (config.disk) config.diskPaths.forEachIndexed { i,path ->
            if(path.isBlank()) return@forEachIndexed
            var file = File(path)
            val seen = mutableSetOf(add(path, !path.gzvmReadOnlyDisk() && !config.options(i).readOnly))
            while (true) {
                val parent = RandomAccessFile(file, "r").use { disk ->
                    if (disk.length() < 20 || disk.readInt() != 0x514649fb || disk.readInt() !in 1..3) return@use null
                    val offset = disk.readLong()
                    if (offset == 0L) return@use null
                    val size = disk.readInt()
                    require(size in 1..4096 && offset in 20..disk.length() - size) { "Invalid backing reference: $file" }
                    disk.seek(offset)
                    val name = ByteArray(size).also { disk.readFully(it) }.decodeToString()
                    require(!name.contains(':') || name.startsWith('/')) { "Expected local backing file" }
                    file.resolveSibling(name)
                } ?: break
                check(seen.add(add(parent.path, false))) { "Backing cycle at $parent" }
                file = parent
            }
        }
        if (config.cdrom) config.isoPaths.filter(String::isNotBlank).forEach { add(it, false) }
        for (key in listOf("-kernel", "-initrd", "-dtb")) {
            val index = config.extraArgs.indexOf(key)
            if (index < 0) continue
            val path = config.extraArgs[index + 1]
            add(path, false)
            RandomAccessFile(path, "r").use { file ->
                require(file.length() > 0) { "Empty $key file" }
                if (key == "-dtb") require(file.readInt() == 0xd00dfeed.toInt()) { "Invalid DTB header" }
                if (key == "-kernel" && config.uefiPath.isBlank()) {
                    file.seek(4)
                    require(file.readInt() != 0x7a696d67) { "EFI zboot requires UEFI or an extracted ARM64 Image" }
                }
            }
        }
        val dir = sui.k.als.AppPaths.mediaLocksDir()
        dir.mkdirs()
        for ((key, write) in media) {
            val channel = RandomAccessFile(File(dir, key), "rw").channel
            locks += checkNotNull(channel.tryLock(0L, Long.MAX_VALUE, !write)) { "Disk in use: $key" }
        }
    }

    // QEMU expands external DTBs to 2 * (length + 10000). ARM64 limits the result to 2 MiB.
    internal fun prepareDtb(args: Array<String>, cache: File): File? {
        val index = args.indexOf("-dtb")
        if (index < 0) return null
        val max = 1048576 - 10000
        RandomAccessFile(args[index + 1], "r").use { input ->
            if (input.length() <= max) return null
            val header = java.nio.ByteBuffer.wrap(ByteArray(40).also { input.readFully(it) })
            val total = header.getInt(4)
            val end = header.getInt(12).toLong() + header.getInt(32)
            require(header.getInt(20) == 17 && total <= input.length() && end in 40L..max.toLong() &&
                end <= total && header.getInt(16) in 40 until header.getInt(8) &&
                header.getInt(8).toLong() + header.getInt(36) <= header.getInt(12)) {
                "External DTB too large, supply a compact v17 DTB"
            }
            val bytes = ByteArray(end.toInt())
            input.seek(0)
            input.readFully(bytes)
            java.nio.ByteBuffer.wrap(bytes).putInt(4, bytes.size)
            val copy = cache.resolve("virt-${VMNetwork.current.slot}.dtb")
            copy.writeBytes(bytes)
            args[index + 1] = copy.path
            return copy
        }
    }

    internal fun run(config: QemuGzvmConfig) {
        // Stage the signed APK's firmware as the app user before entering root.
        fun stage(asset: String, path: String) {
            val target = android.util.AtomicFile(File(path))
            val output = target.startWrite()
            try {
                sui.k.als.ALSApplication.instance.assets.open(asset).use { it.copyTo(output) }
                target.finishWrite(output)
            } catch (e: Exception) {
                target.failWrite(output)
                throw e
            }
        }
        sui.k.als.AppPaths.locksDir().mkdirs()
        sui.k.als.AppPaths.stagedFirmwareDir().mkdirs()
        RandomAccessFile(sui.k.als.AppPaths.firmwareLockFile(), "rw").use { file ->
            file.channel.lock().use {
                if (config.uefiPath == defaultGzvmFirmware) stage(bundledFirmware, defaultGzvmFirmware)
                if (config.efiVirtioRomPath == defaultGzvmRom) stage(bundledRom, defaultGzvmRom)
            }
        }
        GzvmModule.prepare()
        val error = VMNative.grantRoot()
        check(error == 0) {
            "KernelSU direct root failed: ${Os.strerror(error)} ($error)"
        }
        check(Os.geteuid() == 0) { "KernelSU did not elevate the QEMU thread" }
        Log.flush()
        Log.info("QEMU-GZVM", "root granted")
        try {
            verifyFiles(config)
            lockMedia(config)
            Log.info("Storage","Media locks acquired: ${locks.size}")
        } catch (e: Exception) {
            Log.error("Storage","Media check failed",e)
            throw e
        }
        verifyDevice("/dev/gzvm")
        if (config.displayDevice.toQemuGzvmDisplayDevice() == "virtio-gpu-kbase-pci") {
            // Mali native context forwards Guest kbase ioctls to the host GPU.
            // Fail early with a clear hint instead of an opaque QEMU realize error.
            runCatching { verifyDevice("/dev/mali0") }.onFailure {
                throw IllegalStateException(
                    "virtio-gpu-kbase needs a Mali CSF GPU (/dev/mali0). " +
                        "Check device availability and permissions.", it)
            }
        }
        if (config.network) {
            verifyDevice("/dev/tun")
            VMNetwork.current.configureNetworks(config.networks, config.tcpForwards, config.networks.associateWith { config.networkMtu })
        }
    }

    private fun verifyFiles(config: QemuGzvmConfig) {
        config.uefiPath.takeIf(String::isNotBlank)?.let { FileInputStream(it).use { } }
        config.efiVirtioRomPath.takeIf(String::isNotBlank)?.let { FileInputStream(it).use { } }
        if (config.disk) {
            config.diskPaths.forEachIndexed { i,path ->
            if(path.isBlank()) return@forEachIndexed
                Log.info("Storage","Disk $path")
                check(File(path).exists()) { "Missing disk: $path" }
                val mode = if (path.gzvmReadOnlyDisk() || config.options(i).readOnly) "r" else "rw"
                RandomAccessFile(path, mode).use { disk ->
                    // A renamed QCOW image must never be exposed as a writable raw disk.
                    if (path.gzvmDiskFormat() == "raw" && disk.length() >= 8 && disk.readInt() == 0x514649fb) {
                        val version = disk.readInt()
                        require(version !in 1..3) {
                            "QCOW header conflicts with raw disk name: $path (use " +
                                (if (version == 1) ".qcow)" else ".qcow2)")
                        }
                    }
                }
            }
        }
        if (config.cdrom) {
            config.isoPaths.filter(String::isNotBlank).forEach { Log.info("Storage","ISO $it"); FileInputStream(it).use { } }
        }
    }

    private fun verifyDevice(path: String) {
        val fd = try {
            Os.open(path, OsConstants.O_RDWR or OsConstants.O_CLOEXEC, 0)
        } catch (error: Exception) {
            throw IllegalStateException("QEMU root thread cannot open $path: ${error.message}", error)
        }
        Os.close(fd)
    }
}

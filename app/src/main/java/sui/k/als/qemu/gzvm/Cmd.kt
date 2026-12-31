package sui.k.als.qemu.gzvm

import android.content.res.Configuration
import sui.k.als.qemu.vm.VMLaunch
import sui.k.als.qemu.vm.VMBackend
import java.io.File

const val qemuGzvmDir = "/data/local/tmp/als/qemu-gzvm"

fun QemuGzvmConfig.qemuMemArgument(): String = memMiB.toString() + "M"

/** True when /proc/meminfo MemAvailable covers guest RAM plus a 1 GiB Android safety margin. */
internal fun preallocFits(memMiB: Int): Boolean = runCatching {
    val kb = File("/proc/meminfo").useLines { lines ->
        lines.first { it.startsWith("MemAvailable:") }.split(Regex("\\s+"))[1].toLong()
    }
    kb / 1024 >= memMiB.toLong() + 1024
}.getOrDefault(true)

fun QemuGzvmConfig.qemuDisplayDeviceArgument(): String? = when (launchDisplay) {
    "virtio-gpu-kbase-pci" -> buildString {
        append("virtio-gpu-kbase-pci,xres=$width,yres=$height,hostmem=${kbaseHostMemMiB}M")
        if (windowsArm64) append(",vectors=1,ramfb=on")
        if (kbaseVramMiB > 0) append(",vram=${kbaseVramMiB}M")
    }
    "virtio-gpu-gl-pci" -> "virtio-gpu-gl-pci,xres=$width,yres=$height"
    "ramfb" -> "ramfb"
    else -> null
}

private fun String.qemuDrivePath() = replace(",", ",,")

internal fun String.gzvmDiskFormat(): String = when (val ext = File(this).extension.lowercase()) {
    "qcow2", "qcow", "vdi", "vhdx", "vmdk", "vpc", "qed", "parallels" -> ext
    "vhd" -> "vpc"
    "bochs", "cloop", "dmg" -> ext
    else -> "raw"
}

internal fun String.gzvmReadOnlyDisk(): Boolean = when (gzvmDiskFormat()) {
    "bochs", "cloop", "dmg" -> true
    else -> false
}

// Match only the MediaTek platform code accepted by ArmVirtGzvm firmware.
private fun hostSoc(): String? {
    val code = Regex("MT[0-9]{4}")
    val androidModel = android.os.Build.SOC_MODEL.orEmpty().trim().uppercase()
    if (code.matches(androidModel)) return androidModel
    for (field in listOf("machine", "soc_id")) {
        val value = runCatching {
            File("/sys/devices/soc0/$field").readText().trim().uppercase()
        }.getOrNull()
        if (value != null && code.matches(value)) return value
    }
    return null
}

// Match GZVM's initial one-to-one vCPU placement. A partial set of
// policies could understate the fastest core, so omit incomplete data.
internal fun bootMaxMHz(cores: Int, root: File): Int? {
    if (cores !in 1..256) return null
    var peak = 0
    for (i in 0 until cores) {
        val khz = runCatching {
            File(root, "cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toInt()
        }.getOrNull() ?: return null
        if (khz !in 100_000..10_000_000) return null
        peak = maxOf(peak, khz)
    }
    return peak / 1000
}

fun QemuGzvmConfig.toQemuGzvmArgs(slot: Int = 0, profile: String = "config"): Array<String> {
    val vector = if (windowsArm64) ",vectors=1" else ""
    val queueCount = Runtime.getRuntime().availableProcessors()
    val args = mutableListOf(
        "./qemu-system-aarch64",
        "-M", "virt",
        "-accel", "gzvm",
        "-cpu", "host",
        "-smp", if (windowsArm64) "$cpuCores,sockets=1,cores=$cpuCores,threads=1" else cpuCores.toString(),
        "-m", qemuMemArgument()
    )
    if (windowsArm64) {
        hostSoc()?.let { args += listOf("-fw_cfg", "name=opt/als/soc,string=$it") }
        if (launchDisplay == "virtio-gpu-kbase-pci" && width in 640..4096 && height in 480..2160) {
            val mode = width.toString().padStart(4, '0') + height.toString().padStart(4, '0')
            args += listOf("-fw_cfg", "name=opt/als/ramfb-size,string=$mode")
        }
        bootMaxMHz(cpuCores, File("/sys/devices/system/cpu"))?.let {
            args += listOf("-fw_cfg", "name=opt/als/max-mhz,string=$it")
        }
    }
    uefiPath.takeIf(String::isNotBlank)?.let { args += listOf("-bios", it) }
    efiVirtioRomPath.takeIf(String::isNotBlank)?.let { rom ->
        File(rom).parent?.let { args += listOf("-L", it) }
    }
    val priority=priority()
    fun boot(id:String)=priority.indexOf(id).let{if(it<0)"" else ",bootindex="+(it+1)}
    if (disk) {
        var allocatedThreads = 0
        var index = 0
        diskPaths.forEachIndexed { i,path ->
            if(path.isBlank())return@forEachIndexed
            val opt=options(i)
            val id="dr${index++}"
            val format=path.gzvmDiskFormat()
            val aio=if(windowsArm64) "threads" else if(opt.aio!="auto")opt.aio else if(format=="raw" || format=="qcow2")"io_uring" else "threads"
            val discard=if(windowsArm64) "off" else if(opt.discard!="auto")opt.discard else if(format=="raw" || format=="qcow2")"unmap" else "ignore"
            val queues=if(opt.queues>0)opt.queues else if(format=="raw")queueCount else if(format=="qcow2")minOf(4, queueCount) else 1
            val mapCount = when {
                windowsArm64 || !iothread -> 0
                opt.scsi -> 1
                else -> minOf(opt.ioThreads, queues, queueCount, cpuCores.coerceAtLeast(1))
            }
            while (allocatedThreads < mapCount) {
                args += listOf("-object", "iothread,id=io${allocatedThreads++}")
            }
            val drive=buildString{
                append("file=${path.qemuDrivePath()},format=$format,if=none,id=$id,media=disk,cache=${opt.cache},aio=$aio,discard=$discard")
                if(format=="qcow2")append(",l2-cache-size=33554432")
                if(opt.readOnly || path.gzvmReadOnlyDisk())append(",readonly=on")
                if(opt.limitMiB>0)append(",bps=${opt.limitMiB*1048576L}")
            }
            args+=listOf("-drive",drive)
            val bootIdx = priority.indexOf(id).let { if (it < 0) -1 else it + 1 }
            if (windowsArm64) {
                args += listOf("-device", "virtio-blk-pci,drive=$id,num-queues=1,disable-legacy=on,disable-modern=off$vector${boot(id)}")
            } else if(opt.scsi){
                val thread=if(iothread)",iothread=io0" else ""
                val common="num_queues=$queues$thread,disable-legacy=on,disable-modern=off"
                args+=listOf("-device","virtio-scsi-pci,id=sc$id,$common",
                    "-device","scsi-hd,bus=sc$id.0,drive=$id${boot(id)}")
            } else if (mapCount >= 2) {
                val mapping = (0 until mapCount).joinToString(",") { """{"iothread":"io$it"}""" }
                val bootField = if (bootIdx > 0) ""","bootindex":$bootIdx""" else ""
                args += listOf(
                    "-device",
                    """{"driver":"virtio-blk-pci","drive":"$id","queue-size":1024,"num-queues":$queues,"disable-legacy":"on","disable-modern":false$bootField,"iothread-vq-mapping":[$mapping]}"""
                )
            } else {
                val thread=if(iothread)",iothread=io0" else ""
                val common="num-queues=$queues$thread,disable-legacy=on,disable-modern=off"
                args+=listOf("-device","virtio-blk-pci,drive=$id,queue-size=1024,$common${boot(id)}")
            }
        }
    }
    if (cdrom && isoPaths.any(String::isNotBlank)) {
        val cdThread = "io-cdrom"
        if (iothread) {
            args += listOf("-object", "iothread,id=$cdThread")
        }
        isoPaths.filter(String::isNotBlank).forEachIndexed { index, path ->
            val id = "cd$index"
            args += listOf(
                "-drive",
                "file=${path.qemuDrivePath()},format=raw,if=none,id=$id,media=cdrom,readonly=on,cache=unsafe,aio=threads"
            )
            args += listOf(
                "-device",
                "virtio-blk-pci,drive=$id,num-queues=1${if (iothread) ",iothread=$cdThread" else ""},disable-legacy=on,disable-modern=off$vector${boot(id)}"
            )
        }
    }
    if (network) {
        if (sui.k.als.BuildConfig.DEBUG) {
            args += listOf("-D", File(sui.k.als.ALSApplication.instance.cacheDir, "gzvm-trace-$slot.log").path)
            args += listOf("-trace", "enable=virtio_pci_mac_read", "-trace", "enable=virtio_net_mac_set")
            args += listOf("-trace", "enable=gzvm_interrupted_read")
            if (File(sui.k.als.ALSApplication.instance.cacheDir, "trace-mmio-bytes").exists()) {
                args += listOf("-trace", "enable=gzvm_byte_read")
            }
        }
        val suffix = if (profile == "config") "54:00:12:34:56"
            else profile.replace("-", "").take(10).chunked(2).joinToString(":")
        for (mode in networks) {
            val index = sui.k.als.qemu.vm.VMNetwork.index(slot, mode)
            val mac = when (mode) {
                "host" -> "06"
                "isolated" -> "0a"
                else -> if (profile == "config") "52" else "02"
            } + ":" + suffix
            args += listOf("-netdev", if (usesSwitch)
                "stream,id=net$index,server=off,addr.type=unix,addr.path=${sui.k.als.qemu.vm.UserSwitch.socket(netPrefix, slot).path}"
            else "tap,id=net$index,ifname=tap$index,script=,downscript=")
            val mtu = if (networkMtu != 1500) ",host_mtu=$networkMtu" else ""
            args += listOf("-device", "virtio-net-pci,netdev=net$index,mac=$mac$mtu,disable-legacy=on,disable-modern=off,romfile=$vector")
        }
    } else args += listOf("-nic", "none")
    // Select one input transport. Some guests enumerate virtio-input without initializing its queues.
    val usb = "-usb" in extraArgs
    if (usb) args += listOf("-device", "qemu-xhci,id=alsusb")
    if (tablet) args += listOf("-device", if (usb) "usb-tablet,bus=alsusb.0" else "virtio-tablet-pci$vector")
    if (keyboard) args += listOf("-device", if (usb) "usb-kbd,bus=alsusb.0" else "virtio-keyboard-pci$vector")
    val displayDeviceArgument = qemuDisplayDeviceArgument()
    displayDeviceArgument?.let { args += listOf("-device", it) }
    if (audioOutput) {
        args += listOf("-audiodev", "aaudio,id=aa,in.fixed-settings=on,in.frequency=48000,in.channels=1,in.format=s16")
        args += listOf("-device", "virtio-snd-pci,audiodev=aa,streams=${if (audioInput) 2 else 1}$vector")
    }
    args += listOf(
        "-display", if (displayDeviceArgument == null) "none" else "agl"
    )
    if (serial) {
        args += listOf("-serial", "mon:stdio")
    }
    // The virt board does not instantiate USB or a watchdog from policy flags alone.
    if ("-watchdog-action" in extraArgs) args += listOf("-device", "sbsa-gwdt,id=alswd")
    // -mem-prealloc touches every guest page up front; when Android lacks headroom LMKD silently
    // kills the worker mid-boot. Fall back to lazy allocation instead of losing the VM.
    val extraArgs = if ("-mem-prealloc" in extraArgs && !preallocFits(memMiB)) {
        System.err.println("ALS: MemAvailable too low for -mem-prealloc of ${memMiB}M, using lazy guest RAM")
        extraArgs - "-mem-prealloc"
    } else extraArgs
    val node = extraArgs.indexOf("-numa")
    if (node < 0) args.addAll(extraArgs) else {
        args += listOf("-object", "memory-backend-ram,id=als0,size=" + qemuMemArgument())
        args += extraArgs.mapIndexed { index, value -> if (index == node + 1) "$value,memdev=als0" else value }
    }
    return args.toTypedArray()
}

// Match VMScreen at launch without rewriting the saved profile on rotation.
internal fun QemuGzvmConfig.bootDisplayConfig(portrait: Boolean): QemuGzvmConfig {
    val swap = windowsArm64 && launchDisplay == "virtio-gpu-kbase-pci" && (width < height) != portrait
    return copy(displayDevice = launchDisplay,
        width = if (swap) height else width, height = if (swap) width else height)
}

internal fun QemuGzvmConfig.toVMLaunch(): VMLaunch {
    val app = sui.k.als.ALSApplication.instance
    val config = bootDisplayConfig(app.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
    return VMLaunch(
        width = config.width,
        height = config.height,
        workDir = app.filesDir.path,
        backend = VMBackend.Gzvm,
        configuration = config.toQemuGzvmJson(),
        hideKeyboard = hideKeyboard,
        softKeyboard = softKeyboard
    )
}

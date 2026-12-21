package sui.k.als.qemu.gzvm

import sui.k.als.qemu.vm.VMLaunch
import sui.k.als.qemu.vm.VMBackend
import java.io.File

const val qemuGzvmDir = "/data/local/tmp/als/qemu-gzvm"

fun QemuGzvmConfig.qemuMemArgument(): String = memMiB.toString() + "M"

fun QemuGzvmConfig.qemuDisplayDeviceArgument(
    device: String = displayDevice
): String? = when (device.toQemuGzvmDisplayDevice()) {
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

fun QemuGzvmConfig.toQemuGzvmArgs(slot: Int = 0, profile: String = "config"): Array<String> {
    val queueCount = Runtime.getRuntime().availableProcessors()
    val args = mutableListOf(
        "./qemu-system-aarch64",
        "-M", "virt",
        "-accel", "gzvm",
        "-cpu", "host",
        "-smp", cpuCores.toString(),
        "-m", qemuMemArgument()
    )
    uefiPath.takeIf(String::isNotBlank)?.let { args += listOf("-bios", it) }
    efiVirtioRomPath.takeIf(String::isNotBlank)?.let { rom ->
        File(rom).parent?.let { args += listOf("-L", it) }
    }
    val bootCd = (cdromFirst || !disk || diskPaths.none(String::isNotBlank)) && cdrom && isoPaths.any(String::isNotBlank)
    if (disk) {
        if (iothread) {
            args += listOf("-object", "iothread,id=io0")
        }
        diskPaths.filter(String::isNotBlank).forEachIndexed { index, path ->
            val id = "dr$index"
            val format = path.gzvmDiskFormat()
            val io = when {
                format == "raw" -> "aio=io_uring,discard=unmap"
                path.gzvmReadOnlyDisk() -> "aio=threads,readonly=on"
                else -> "aio=threads"
            }
            val queues = if (format == "raw") queueCount else 1
            args += listOf(
                "-drive",
                "file=${path.qemuDrivePath()},format=$format,if=none,id=$id,media=disk,cache=writeback,$io"
            )
            args += listOf(
                "-device",
                "virtio-blk-pci,drive=$id,num-queues=$queues${if (iothread) ",iothread=io0" else ""},disable-legacy=on,disable-modern=off${if (index == 0) ",bootindex=${if (bootCd) 2 else 1}" else ""}"
            )
        }
    }
    if (cdrom) {
        if (iothread) {
            args += listOf("-object", "iothread,id=io1")
        }
        isoPaths.filter(String::isNotBlank).forEachIndexed { index, path ->
            val id = "cd$index"
            args += listOf(
                "-drive",
                "file=${path.qemuDrivePath()},format=raw,if=none,id=$id,media=cdrom,readonly=on,cache=unsafe,aio=threads"
            )
            args += listOf(
                "-device",
                "virtio-blk-pci,drive=$id,num-queues=1${if (iothread) ",iothread=io1" else ""},disable-legacy=on,disable-modern=off${if (index == 0 && bootCd) ",bootindex=1" else ""}"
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
            args += listOf("-netdev", "tap,id=net$index,ifname=tap$index,script=no,downscript=no")
            val mtu = links[mode]?.let { ",host_mtu="+it.mtu }.orEmpty()
            args += listOf("-device", "virtio-net-pci,netdev=net$index,mac=$mac$mtu")
        }
    } else args += listOf("-nic", "none")
    // Select one input transport. Some guests enumerate virtio-input without initializing its queues.
    val usb = "-usb" in extraArgs
    if (usb) args += listOf("-device", "qemu-xhci,id=alsusb")
    if (tablet) args += listOf("-device", if (usb) "usb-tablet,bus=alsusb.0" else "virtio-tablet-pci")
    if (keyboard) args += listOf("-device", if (usb) "usb-kbd,bus=alsusb.0" else "virtio-keyboard-pci")
    val displayDeviceArgument = qemuDisplayDeviceArgument()
    displayDeviceArgument?.let { args += listOf("-device", it) }
    if (audioOutput) {
        args += listOf("-audiodev", "aaudio,id=aa,in.fixed-settings=on,in.frequency=48000,in.channels=1,in.format=s16")
        args += listOf("-device", "virtio-snd-pci,audiodev=aa,streams=${if (audioInput) 2 else 1}")
    }
    args += listOf(
        "-display", if (displayDeviceArgument == null) "none" else "agl"
    )
    if (serial) {
        args += listOf("-serial", "mon:stdio")
    }
    // The virt board does not instantiate USB or a watchdog from policy flags alone.
    if ("-watchdog-action" in extraArgs) args += listOf("-device", "sbsa-gwdt,id=alswd")
    val node = extraArgs.indexOf("-numa")
    if (node < 0) args.addAll(extraArgs) else {
        args += listOf("-object", "memory-backend-ram,id=als0,size=" + qemuMemArgument())
        args += extraArgs.mapIndexed { index, value -> if (index == node + 1) "$value,memdev=als0" else value }
    }
    return args.toTypedArray()
}

internal fun QemuGzvmConfig.resolvedNetworks(): QemuGzvmConfig {
    if (links.isEmpty()) return this
    val library = savedLinks()
    return copy(links = links.mapValues { (_, link) ->
        library.find { it.id == link.id && it.mode == link.mode } ?: link
    })
}

internal fun QemuGzvmConfig.toVMLaunch() = VMLaunch(
    width = width,
    height = height,
    workDir = sui.k.als.ALSApplication.instance.filesDir.path,
    backend = VMBackend.Gzvm,
    configuration = resolvedNetworks().toQemuGzvmJson(),
    hideKeyboard = hideKeyboard,
    softKeyboard = softKeyboard
)

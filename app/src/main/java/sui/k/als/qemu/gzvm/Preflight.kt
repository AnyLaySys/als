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
        if (config.uefiPath == defaultGzvmFirmware) stage(bundledFirmware, defaultGzvmFirmware)
        if (config.efiVirtioRomPath == defaultGzvmRom) stage(bundledRom, defaultGzvmRom)
        GzvmModule.prepare()
        val error = VMNative.grantRoot()
        check(error == 0) {
            "KernelSU direct root failed: ${Os.strerror(error)} ($error)"
        }
        check(Os.geteuid() == 0) { "KernelSU did not elevate the QEMU thread" }
        Log.flush()
        Log.info("QEMU-GZVM", "root granted")
        verifyFiles(config)
        verifyDevice("/dev/gzvm")
        if (config.network) {
            verifyDevice("/dev/tun")
            VMNetwork.configure(VMBackend.Gzvm)
        }
    }

    private fun verifyFiles(config: QemuGzvmConfig) {
        config.uefiPath.takeIf(String::isNotBlank)?.let { FileInputStream(it).use { } }
        config.efiVirtioRomPath.takeIf(String::isNotBlank)?.let { FileInputStream(it).use { } }
        if (config.disk) {
            config.diskPaths.filter(String::isNotBlank).forEach { path ->
                check(File(path).exists()) { "Missing disk: $path" }
                val mode = if (path.gzvmReadOnlyDisk()) "r" else "rw"
                RandomAccessFile(path, mode).use { }
            }
        }
        if (config.cdrom) {
            config.isoPaths.filter(String::isNotBlank).forEach { FileInputStream(it).use { } }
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

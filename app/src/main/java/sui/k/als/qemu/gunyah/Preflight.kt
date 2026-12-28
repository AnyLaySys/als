package sui.k.als.qemu.gunyah

import android.system.Os
import android.system.OsConstants
import sui.k.als.qemu.vm.VMBackend
import sui.k.als.qemu.vm.VMNetwork
import sui.k.als.Log
import java.io.FileInputStream
import java.io.RandomAccessFile

object QemuGunyahPreflight {
    internal fun run(config: QemuGunyahConfig) {
        sui.k.als.RootHost.requireRoot()
        Log.flush()
        Log.info("QEMU-Gunyah", "root process verified")
        verifyFiles(config)
        verifyDevice("/dev/gunyah")
        if (config.network) {
            verifyDevice("/dev/tun")
            VMNetwork.current.configure(VMBackend.Gunyah)
        }
    }

    private fun verifyFiles(config: QemuGunyahConfig) {
        config.uefiPath.takeIf(String::isNotBlank)?.let { FileInputStream(it).use { } }
        config.efiVirtioRomPath.takeIf(String::isNotBlank)?.let { FileInputStream(it).use { } }
        config.diskPaths.filter(String::isNotBlank).forEach { RandomAccessFile(it, "rw").use { } }
        if (config.cdrom) {
            config.isoPaths.filter(String::isNotBlank).forEach { FileInputStream(it).use { } }
        }
    }

    private fun verifyDevice(path: String) {
        val fd = try {
            Os.open(path, OsConstants.O_RDWR or OsConstants.O_CLOEXEC, 0)
        } catch (error: Exception) {
            throw IllegalStateException("QEMU root process cannot open $path: ${error.message}", error)
        }
        Os.close(fd)
    }
}

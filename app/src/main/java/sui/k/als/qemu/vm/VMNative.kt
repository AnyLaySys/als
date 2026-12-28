package sui.k.als.qemu.vm

internal enum class VMBackend(internal val libraryName: String) {
    Gunyah("qemu-gunyah"), Gzvm("qemu-gzvm")
}

internal const val qemuRestartStatus = 82

internal object VMNative {
    private var loadedLibrary: String? = null

    @Synchronized
    fun load(backend: VMBackend) {
        val library = backend.libraryName
        check(loadedLibrary == null || loadedLibrary == library) {
            "VM backend is already loaded: $loadedLibrary"
        }
        if (loadedLibrary == null) {
            val directory = sui.k.als.ALSApplication.instance.applicationInfo.nativeLibraryDir
            System.load(java.io.File(directory, System.mapLibraryName(library)).path)
            loadedLibrary = library
        }
    }

    // Required by the packaged JNI RegisterNatives table. Launch never calls this legacy entry.
    external fun grantRoot(): Int
    external fun run(workDir: String, args: Array<String>, audioInputFd: Int): Int
    external fun pointer(x: Float, y: Float, buttons: Int)
    external fun scroll(x: Float, y: Float)
    external fun key(scanCode: Int, down: Boolean)
    external fun stop()
    external fun setNetworkHandle(handle: Long)
    external fun attachConsole(consolePid: Int, ownerUid: Int): Int
    external fun redirectStdio(consolePid: Int): Int
    external fun rebindOutput(consolePid: Int): Int
    external fun restoreStdio()
    external fun bindSocketToDevice(fd: Int, iface: String): Int
}

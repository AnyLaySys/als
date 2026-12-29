package sui.k.als.qemu.gzvm

import org.json.JSONObject
import sui.k.als.AppPaths
import sui.k.als.qemu.vm.QemuEditorState
import sui.k.als.qemu.vm.QemuResolution
import sui.k.als.qemu.vm.readPaths
import sui.k.als.qemu.vm.toJsonArray

internal const val gzvmSchemaVersion = 11
internal const val bundledFirmware = "edk2-aarch64-gzvm.fd"
internal const val bundledRom = "efi-virtio.rom"
internal val defaultGzvmRom: String
    get() = AppPaths.stagedFirmwareDir().resolve(bundledRom).path
internal val defaultGzvmFirmware: String
    get() = AppPaths.stagedFirmwareDir().resolve(bundledFirmware).path

enum class NetworkUplink { AUTO, VPN, DIRECT }

data class QemuGzvmConfig(
    override val name: String = "Ubuntu",
    override val uefiPath: String = defaultGzvmFirmware,
    override val efiVirtioRomPath: String = defaultGzvmRom,
    override val isoPaths: List<String> = emptyList(),
    override val diskPaths: List<String> = listOf(""),
    override val cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    override val memMiB: Int = 4096,
    override val width: Int = QemuResolution.width,
    override val height: Int = QemuResolution.height,
    override val cdrom: Boolean = false,
    override val disk: Boolean = true,
    override val iothread: Boolean = true,
    override val network: Boolean = true,
    val extraArgs: List<String> = emptyList(),
    val netPrefix: String = "",
    val poolStart: Int = 10,
    val poolEnd: Int = 200,
    val dnsServers: String = "",
    val userSwitch: Boolean = false,
    val networkId: String = "",
    val uplink: NetworkUplink = NetworkUplink.AUTO,
    val networks: List<String> = listOf("nat"),
    val networkMtu: Int = 1500,
    val tcpForwards: Map<Int, Int> = emptyMap(),
    override val tablet: Boolean = true,
    override val keyboard: Boolean = true,
    override val hideKeyboard: Boolean = true,
    override val softKeyboard: Boolean = false,
    override val displayDevice: String = "virtio-gpu-kbase-pci",
    val kbaseHostMemMiB: Int = 256,
    val kbaseVramMiB: Int = 0,
    override val audioOutput: Boolean = true,
    override val audioInput: Boolean = false,
    val diskOptions: List<DiskOptions> = emptyList(),
    val bootOrder: List<String>? = null,
    val cdromFirst: Boolean = false,
    override val serial: Boolean = true,
    val windowsArm64: Boolean = false,
) : QemuEditorState

fun QemuGzvmConfig.toQemuGzvmJson(): String =
    JSONObject()
        .put("schemaVersion", gzvmSchemaVersion)
        .put("name", name)
        .put("uefiPath", uefiPath)
        .put("efiVirtioRomPath", efiVirtioRomPath)
        .put("diskOptions", org.json.JSONArray(diskOptions.map { it.json() }))
        .put("isoPaths", isoPaths.toJsonArray())
        .put("diskPaths", diskPaths.toJsonArray())
        .put("cpuCores", cpuCores)
        .put("memMiB", memMiB)
        .put("width", width)
        .put("height", height)
        .put("bootOrder", bootOrder?.toJsonArray())
        .put("windowsArm64", windowsArm64)
        .put("cdromFirst", cdromFirst)
        .put("cdrom", cdrom)
        .put("disk", disk)
        .put("iothread", iothread)
        .put("tcpForwards", JSONObject(tcpForwards.mapKeys { it.key.toString() }))
        .put("network", network)
        .put("netPrefix", netPrefix)
        .put("poolStart", poolStart)
        .put("poolEnd", poolEnd)
        .put("dnsServers", dnsServers)
        .put("userSwitch", userSwitch)
        .put("networkId", networkId)
        .put("uplink", uplink.name)
        .put("networks", networks.toJsonArray())
        .put("networkMtu", networkMtu)
        .put("tablet", tablet)
        .put("keyboard", keyboard)
        .put("hideKeyboard", hideKeyboard)
        .put("softKeyboard", softKeyboard)
        .put("displayDevice", displayDevice)
        .put("kbaseHostMemMiB", kbaseHostMemMiB)
        .put("kbaseVramMiB", kbaseVramMiB)
        .put("audioOutput", audioOutput)
        .put("audioInput", audioInput)
        .put("serial", serial)
        .put("extraArgs", extraArgs.toJsonArray())
        .toString(2)

fun parseQemuGzvmConfigJson(text: String): QemuGzvmConfig {
    val base = QemuGzvmConfig()
    val json = JSONObject(text)
    val version = json.optInt("schemaVersion")
    require(version in 1..gzvmSchemaVersion) { "Unsupported schemaVersion $version" }
    val windows = json.optBoolean("windowsArm64", false)
    val display = json.optString("displayDevice", if (windows) "ramfb" else base.displayDevice)
    val prefix = json.optString("netPrefix")
    if (prefix.isNotEmpty()) {
        require(sui.k.als.AppConfig.isValidSubnetBase(prefix) && prefix == sui.k.als.AppConfig.normalizeSubnetBase(prefix))
        val start = json.optInt("poolStart", 10)
        require(start in 2..250 && json.optInt("poolEnd", 200) in start..254 && validDns(json.optString("dnsServers")))
    }
    return QemuGzvmConfig(
        name = json.optString("name", base.name),
        uefiPath = json.optString("uefiPath", base.uefiPath).let {
            if (it == "$qemuGzvmDir/$bundledFirmware" || it.endsWith("/files/firmware/$bundledFirmware")) base.uefiPath else it
        },
        efiVirtioRomPath = json.optString("efiVirtioRomPath", base.efiVirtioRomPath).let {
            if (it == "$qemuGzvmDir/$bundledRom" || it.endsWith("/files/firmware/$bundledRom")) base.efiVirtioRomPath else it
        },
        isoPaths = json.readPaths("isoPaths", "isoPath", base.isoPaths),
        diskOptions = json.optJSONArray("diskOptions")?.let { a -> List(a.length()) { DiskOptions(a.getJSONObject(it)) } }.orEmpty(),
        diskPaths = json.readPaths("diskPaths", "diskPath", base.diskPaths),
        cpuCores = json.optInt("cpuCores", base.cpuCores),
        memMiB = json.optInt("memMiB", base.memMiB),
        width = if (version < 2) base.width else json.optInt("width", base.width),
        height = if (version < 2) base.height else json.optInt("height", base.height),
        bootOrder = json.optJSONArray("bootOrder")?.let { array -> List(array.length()) { array.getString(it) } },
        windowsArm64 = windows,
        cdromFirst = json.optBoolean("cdromFirst", false),
        cdrom = json.optBoolean("cdrom", base.cdrom),
        disk = json.optBoolean("disk", base.disk),
        iothread = json.optBoolean("iothread", base.iothread),
        network = json.optBoolean("network", base.network),
        extraArgs = json.extraArguments(),
        netPrefix = json.optString("netPrefix", ""),
        poolStart = json.optInt("poolStart", 10),
        poolEnd = json.optInt("poolEnd", 200),
        dnsServers = json.optString("dnsServers", ""),
        userSwitch = json.optBoolean("userSwitch"),
        networkId = json.optString("networkId"),
        uplink = NetworkUplink.valueOf(json.optString("uplink", NetworkUplink.AUTO.name)),
        networks = json.optJSONArray("networks")?.let { array ->
            List(array.length()) { array.getString(it) }.also { names ->
                require(
                    names.isNotEmpty() && names.distinct().size == names.size &&
                        names.all { it in listOf("nat", "host", "isolated") }
                ) { "Invalid network list" }
                require(names.first() == "nat" || (json.optJSONObject("tcpForwards")?.length() ?: 0) == 0)
            }
        } ?: base.networks,
        networkMtu = json.optInt("networkMtu", base.networkMtu).coerceIn(1280, 1500),
        tcpForwards = json.optJSONObject("tcpForwards")?.let { ports ->
            ports.keys().asSequence().associate { key ->
                val host = key.toInt()
                val guest = ports.getInt(key)
                require(host in 1024..65535 && key == host.toString() && guest in 1..65535) { "Invalid TCP port" }
                host to guest
            }
        }.orEmpty(),
        tablet = json.optBoolean("tablet", base.tablet),
        keyboard = json.optBoolean("keyboard", base.keyboard),
        hideKeyboard = json.optBoolean("hideKeyboard", base.hideKeyboard),
        softKeyboard = json.optBoolean("softKeyboard", base.softKeyboard),
        // Older Windows profiles stored the Linux selection even when running ramfb.
        displayDevice = resolveDisplay(display, windows, version),
        kbaseHostMemMiB = json.optInt("kbaseHostMemMiB", base.kbaseHostMemMiB)
            .let { if (it in listOf(256, 512, 1024)) it else base.kbaseHostMemMiB },
        kbaseVramMiB = json.optInt("kbaseVramMiB", base.kbaseVramMiB)
            .let { if (it == 0 || it in 512..16384) it else base.kbaseVramMiB },
        audioOutput = json.optBoolean("audioOutput", json.optBoolean("audio", base.audioOutput)),
        audioInput = json.optBoolean("audioInput", base.audioInput),
        serial = json.optBoolean("serial", base.serial),
    ).also { c ->
        c.bootOrder?.let { ids ->
            require(ids.distinct().size == ids.size && ids.all { it in c.devices() }) { "Boot order contains duplicate or invalid devices" }
        }
    }
}

internal fun QemuGzvmConfig.devices() = buildMap<String, String> {
    if (disk) diskPaths.filter(String::isNotBlank).forEachIndexed { i, path -> put("dr$i", path) }
    if (cdrom) isoPaths.filter(String::isNotBlank).forEachIndexed { i, path -> put("cd$i", path) }
}

internal fun QemuGzvmConfig.priority(): List<String> {
    val media = devices()
    return bootOrder ?: if (cdromFirst || "dr0" !in media) listOf("cd0", "dr0").filter { it in media }
    else listOf("dr0")
}

internal val QemuGzvmConfig.launchDisplay: String
    get() = resolveDisplay(displayDevice, windowsArm64, gzvmSchemaVersion)

internal fun resolveDisplay(device: String, windows: Boolean, version: Int): String = when {
    !windows -> device.toQemuGzvmDisplayDevice()
    device == "off" -> "off"
    version >= 11 && device == "virtio-gpu-kbase-pci" -> device
    else -> "ramfb"
}

fun String.toQemuGzvmDisplayDevice(): String = when (this) {
    "virtio-gpu-kbase-pci", "virtio-gpu-gl-pci", "ramfb", "off" -> this
    else -> "virtio-gpu-kbase-pci"
}


internal fun QemuGzvmConfig.prefix(mode: String, index: Int): String =
    if (netPrefix.isEmpty()) sui.k.als.qemu.vm.VMNetwork.prefixFor(index)
    else shiftedPrefix(netPrefix, networks.indexOf(mode).coerceAtLeast(0))

internal val QemuGzvmConfig.usesSwitch: Boolean
    get() = network && userSwitch && netPrefix.isNotBlank() && networkId.isNotBlank() &&
        networks == listOf("nat")

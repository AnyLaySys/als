package sui.k.als.qemu.gzvm

import org.json.JSONObject

private val single = setOf("-no-reboot", "-mem-prealloc", "-usb", "-no-user-config", "-nodefaults")
private val valued = setOf("-name", "-uuid", "-boot", "-rtc", "-kernel", "-append", "-initrd",
    "-dtb", "-k", "-seed", "-msg", "-global", "-numa", "-overcommit", "-watchdog-action")

internal fun JSONObject.extraArguments(): List<String> {
    if (!has("extraArgs")) return emptyList()
    val array = getJSONArray("extraArgs")
    val args = List(array.length()) { array.get(it) as? String ?: error("extraArgs must contain strings") }
    val seen = mutableSetOf<String>()
    val globals = mutableSetOf<String>()
    var index = 0
    while (index < args.size) {
        val key = args[index++]
        require(key == "-global" || seen.add(key)) { "Duplicate option: $key" }
        if (key in single) continue
        require(key in valued && index < args.size) { "Unsupported or incomplete option: $key" }
        val value = args[index++]
        require(value.isNotBlank() && !value.startsWith('-') && 0.toChar() !in value) { "Invalid value for $key" }
        when (key) {
            "-uuid" -> require(runCatching { java.util.UUID.fromString(value).toString().equals(value, true) }.getOrDefault(false)) { "Invalid UUID" }
            "-kernel", "-initrd", "-dtb" -> require(java.io.File(value).isAbsolute) { "$key needs an absolute path" }
            "-numa" -> require(value == "node" || value == "node,nodeid=0" ||
                value == "node,nodeid=0,cpus=0-" + (optInt("cpuCores", Runtime.getRuntime().availableProcessors()) - 1)) {
                "Use one NUMA node spanning all vCPUs (-numa node)"
            }
            "-watchdog-action" -> require(value in setOf("reset", "shutdown", "poweroff", "pause", "debug", "none")) { "Invalid watchdog action" }
            "-overcommit" -> require(value == "mem-lock=off") {
                "ALS cannot lock the entire Android worker. Use -mem-prealloc for guest RAM"
            }
            "-name" -> require(value.split(',').none { it.startsWith("process=") }) { "ALS manages process names" }
        }
        if (key == "-global") {
            require(value.matches(Regex("""(virtio-[a-z0-9-]+|ramfb|qemu-xhci)[.][a-zA-Z0-9_-]+=[a-zA-Z0-9_.:+-]+"""))) {
                "Expected a scalar device.property=value"
            }
            val target = value.substringBefore('=')
            val property = target.substringAfter('.')
            require(globals.add(target)) { "Duplicate global property: $target" }
            require(property !in setOf("drive", "netdev", "mac", "iothread", "bootindex", "num-queues",
                "disable-legacy", "disable-modern", "audiodev", "streams", "xres", "yres")) {
                "ALS manages $property"
            }
            require(property != "event_idx" || value.substringAfter('=') == "off") {
                "GZVM disables event_idx"
            }
        }
    }
    require("-kernel" in seen || seen.none { it in listOf("-append", "-initrd", "-dtb") }) {
        "-append, -initrd and -dtb require -kernel"
    }
    return args
}

package sui.k.als.qemu.gzvm

import org.json.JSONObject

private val single = setOf("-no-reboot", "-mem-prealloc", "-usb", "-no-user-config", "-nodefaults")
private val valued = setOf("-name", "-uuid", "-boot", "-rtc", "-kernel", "-append", "-initrd",
    "-dtb", "-k", "-seed", "-msg", "-global", "-numa", "-overcommit", "-watchdog-action")

internal fun JSONObject.extraArguments(): List<String> {
    if (!has("extraArgs")) return emptyList()
    val array = getJSONArray("extraArgs")
    val args = List(array.length()) { array.getString(it) }
    var index = 0
    while (index < args.size) {
        val key = args[index++]
        if (key in single) continue
        require(key in valued && index < args.size) { "Unsupported or incomplete option: $key" }
        val value = args[index++]
        require(value.isNotBlank() && !value.startsWith('-') && 0.toChar() !in value) { "Invalid value for $key" }
        if (key == "-global") {
            require(value.matches(Regex("""(virtio-[a-z0-9-]+|ramfb|qemu-xhci)[.][a-zA-Z0-9_-]+=[a-zA-Z0-9_.:+-]+"""))) {
                "Expected a scalar device.property=value"
            }
        }
    }
    return args
}

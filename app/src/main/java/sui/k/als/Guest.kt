package sui.k.als

import sui.k.als.ui.quote
import sui.k.als.ui.su
import sui.k.als.qemu.gzvm.*

internal fun guestSystem(config:QemuGzvmConfig):String {
    val detected = runCatching { probeGuest(config) }.getOrDefault("")
    return guestFallback(detected, config.windowsArm64, "-kernel" in config.extraArgs)
}

internal fun guestFallback(os: String, windows: Boolean, kernel: Boolean) = when {
    os.isNotEmpty() -> os
    windows -> "Windows"
    kernel -> "Linux"
    else -> ""
}

private fun probeGuest(config: QemuGzvmConfig): String {
    val devices=config.devices()
    val key=config.priority().firstOrNull() ?: devices.keys.singleOrNull() ?: return ""
    val path=devices[key] ?: return ""
    // Only the volume descriptor and early boot area, never scan an entire disk.
    val media=quote(path)
    val process=ProcessBuilder(su,"-c","test -f $media && exec head -c 4194304 $media").start()
    try {
        process.inputStream.buffered(65536).use { input->
            input.mark(4)
            if(input.read()==81 && input.read()==70 && input.read()==73 && input.read()==251){
                process.destroy()
                return tool("disk","system",path).takeIf{it in systems}.orEmpty()
            }
            input.reset()
            return identifyBoot(input)
        }
    } finally { process.destroy() }
}

private val systems=listOf("Ubuntu","Alpine","Debian","Fedora","Arch","Manjaro","CentOS","Rocky","AlmaLinux","RedHat","openSUSE","Kali","Mint","Gentoo","FreeBSD","OpenBSD","NetBSD","Android","NixOS","Void","Artix","Windows","Linux","EndeavourOS","PopOS","Armbian","OpenWrt","PostmarketOS","Oracle","Deepin","Zorin","Raspbian","ChromeOS")

internal fun identifyBoot(input:java.io.InputStream):String {
    val loaders=mutableSetOf<String>()
    var volume=""
    var linux=false
    val block=ByteArray(512)
    for(sector in 0 until 8192){
        var at=0
        while(at<512){
            val n=input.read(block,at,512-at)
            if(n<=0)break
            at+=n
        }
        if(at<512)break
        fun ascii(offset:Int,length:Int)=String(block,offset,length,Charsets.US_ASCII).trim().lowercase()
        if (sector == 0 && (ascii(56, 4) == "armd" || ascii(0, 4) == "kern")) linux = true
        if(sector==0 && ascii(0,3)=="qfi")break
        if(sector==64 && block[0].toInt()==1 && ascii(1,5)=="cd001"){
            volume=ascii(40,32)
            break
        }
        // FAT short directory entries under EFI, next to the fallback BOOT folder.
        if(block[0].toInt()!=46 || block[32].toInt()!=46 || block[33].toInt()!=46)continue
        val folders=(64 until 512 step 32).filter{block[it+11].toInt()==16}.map{ascii(it,11)}
        if ("boot" in folders || folders.any { it.startsWith("micros~") }) loaders.addAll(folders)
    }
    val matches=systems.filterNot { it == "Linux" }.filter{os->
        val token=os.lowercase()
        volume.startsWith(token) || token in loaders || when(os){
            "EndeavourOS" -> volume.startsWith("endeavour") || "endeavou" in loaders
            "PopOS" -> volume.startsWith("pop!") || volume.startsWith("pop_os") || "pop" in loaders
            "PostmarketOS" -> volume.startsWith("pmos") || "postmark" in loaders
            "Oracle" -> volume.startsWith("ol-") || "oracle" in loaders
            "Raspbian" -> volume.startsWith("raspberry pi") || "raspberr" in loaders
            "ChromeOS" -> volume.startsWith("chrome os") || volume.startsWith("chromium")
            "Windows"->loaders.any { it.startsWith("micros~") } || "microsoft" in loaders || "windows boot manager" in loaders || volume.startsWith("cccoma_")
            "RedHat"->volume.startsWith("rhel") || volume.startsWith("red hat")
            "openSUSE"->"suse" in loaders
            "Mint"->volume.startsWith("linux mint")
            "Arch"->volume.startsWith("archlinux")
            else->false
        }
    }
    return matches.singleOrNull() ?: if (linux || "boot" in loaders || volume.startsWith("linux")) "Linux" else ""
}

package sui.k.als.qemu.gzvm

import sui.k.als.R
import android.app.Activity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.*
import sui.k.als.media
import sui.k.als.ui.*
import sui.k.als.qemu.vm.*

@Composable
internal fun MachineEditor(profile:GzvmProfile,start:(QemuGzvmConfig)->Unit,back:()->Unit){
    val context=LocalContext.current as Activity
    val source=context.intent.getStringExtra("source")
    var initial by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit){
        if(initial==null) runCatching { withContext(Dispatchers.IO){
            when {
                source==null -> profile.load(context)
                source.startsWith("copy:") -> GzvmProfile(source.drop(5)).load(context).let{it.copy(name=it.name+" 副本")}
                source.startsWith("json:") -> {
                    val path=quote(source.drop(5))
                    val data=rootRead("test -f $path && head -c 65537 $path")
                    require(data.toByteArray().size<=65536){"配置超过 64 KiB"}
                    parseQemuGzvmConfigJson(data)
                }
                else -> QemuGzvmConfig(name="",disk=source=="已有磁盘",cdrom=source=="安装镜像",
                    cdromFirst=source=="安装镜像",isoPaths=if(source=="安装镜像") listOf("") else emptyList(),
                    extraArgs=listOf("-usb"))
            }.toQemuGzvmJson()
        } }.onSuccess { initial=it }.onFailure { error=it.toString() }
    }
    if(error.isNotEmpty()) AlertDialog({error="";if(initial==null) back()},title={Text("请检查配置")},text={Text(error)},confirmButton={
        TextButton({error="";if(initial==null) back()}){Text("关闭")}
    })
    val base=remember(initial){initial?.let(::parseQemuGzvmConfigJson)} ?: return
    var cfg by rememberSaveable(stateSaver=Saver<QemuGzvmConfig,String>({it.toQemuGzvmJson()},{parseQemuGzvmConfigJson(it)})){mutableStateOf(base)}
    var cpu by rememberSaveable {mutableStateOf(base.cpuCores.toString())}
    var ram by rememberSaveable {mutableStateOf(base.memMiB.toString())}
    var width by rememberSaveable {mutableStateOf(base.width.toString())}
    var height by rememberSaveable {mutableStateOf(base.height.toString())}
    var vram by rememberSaveable {mutableStateOf(if(base.kbaseVramMiB>0) base.kbaseVramMiB.toString() else "")}
    val oldPorts=base.tcpForwards.entries.joinToString(","){it.key.toString()+":"+it.value}
    var ports by rememberSaveable {mutableStateOf(oldPorts)}
    val flags=listOf("-usb","-mem-prealloc","-no-reboot","-nodefaults","-no-user-config")
    val original=remember(base){
        val map=mutableMapOf<String,String>()
        val iter=base.extraArgs.iterator()
        while(iter.hasNext()){
            val k=iter.next()
            val v=if(k in flags) "1" else iter.next()
            map[k]=map[k]?.let{it+"\n"+v} ?: v
        }
        map
    }
    var args by rememberSaveable { mutableStateOf(HashMap(original)) }
    fun set(k:String,v:String){args=HashMap(args).apply{if(v.isBlank()) remove(k) else put(k,v)}}
    var discard by remember {mutableStateOf(false)}
    var preview by remember {mutableStateOf("")}
    var section by rememberSaveable {mutableStateOf(context.intent.getStringExtra("section") ?: when(source){"Linux 内核"->"启动";"安装镜像","已有磁盘"->"存储";else->""})}
    val mic=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        cfg=cfg.copy(audioInput=ok,audioOutput=ok || cfg.audioOutput)
    }
    fun leave(){
        val baseVram=if(base.kbaseVramMiB>0) base.kbaseVramMiB.toString() else ""
        if(cfg!=base || original!=args || ports!=oldPorts || cpu!=base.cpuCores.toString() || ram!=base.memMiB.toString() ||
            width!=base.width.toString() || height!=base.height.toString() || vram!=baseVram) discard=true else back()
    }
    fun up(){if(section.isNotEmpty() && !context.intent.hasExtra("section")) section="" else leave()}
    BackHandler {up()}
    fun commit(mode:Int){
        discard=false
        runCatching {
            fun positive(s:String,label:String)=s.toIntOrNull()?.takeIf {it>0} ?: error("$label 必须是正整数")
            val routes=mutableMapOf<Int,Int>()
            if(ports.isNotBlank()){
                require(cfg.networks.first()=="nat"){"转发要求第一张网卡为 NAT，请调整顺序或清空转发"}
                ports.split(",").forEach{
                    val pair=it.trim().split(":")
                    require(pair.size==2){"请使用 宿主端口:客户机端口"}
                    val h=positive(pair[0],"宿主端口")
                    require(h !in routes){"宿主端口重复"}
                    routes[h]=positive(pair[1],"客户机端口")
                }
            }
            val vramVal=if(vram.isBlank() || vram.trim()=="0") 0 else positive(vram,"独立显存").also{
                require(it in 512..16384){"独立显存上限需在 512～16384 MiB 之间（留空为自动）"}
            }
            val extra=if(args==original) base.extraArgs else args.toSortedMap().flatMap { (k,v)-> if(k in flags) listOf(k) else v.lines().filter(String::isNotBlank).flatMap{listOf(k,it)} }
            val c=cfg.copy(cpuCores=positive(cpu,"CPU"),memMiB=positive(ram,"内存"),width=positive(width,"宽度"),
                height=positive(height,"高度"),kbaseVramMiB=vramVal,extraArgs=extra,tcpForwards=routes,name=cfg.name.trim())
            require(c.media().distinct().size==c.media().size){"同一文件已挂载，请删除重复设备"}
            require(c.name.isNotEmpty()){"请填写名称"}
            require(c.validPaths()){"请使用绝对文件路径"}
            val checked=parseQemuGzvmConfigJson(c.toQemuGzvmJson())
            if(mode==2){preview=checked.toQemuGzvmArgs(profile=profile.id).joinToString("\n");return}
            require(VMRuntime.find(profile.id)?.busy!=true){"请先关闭这台虚拟机"}
            if(mode==1) require(c.media().isNotEmpty() || "-kernel" in args){"请先选择启动介质"}
            profile.save(context,checked)
            if(mode==1) start(checked)
            back()
        }.onFailure {error=it.message ?: it.toString()}
    }
    if(discard) AlertDialog({discard=false},title={Text("保存这次修改？")},confirmButton={TextButton({commit(0)}){Text("保存")}},
        dismissButton={Row{TextButton(back){Text("放弃")};TextButton({discard=false}){Text("继续编辑")}}})
    if(preview.isNotEmpty()) AlertDialog({preview=""},title={Text("启动命令预览")},text={
        SelectionContainer { Text(preview,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodySmall) }
    },confirmButton={TextButton({preview=""}){Text("关闭")}})
    val isRunning = VMRuntime.find(profile.id)?.busy == true
    ALSScaffold(section.ifEmpty{if(source==null) "虚拟机配置" else "新建虚拟机"},subtitle=cfg.name.takeIf{section.isNotEmpty()},onBack={up()},actions={
        TextButton({commit(2)}){Text("预览命令")}
    }){pad->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()){
            key(section){
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if (isRunning) {
                    Text(
                        "该虚拟机正在运行，请先关机再保存配置修改。",
                        Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.errorContainer, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                if(section.isEmpty()){
                    val hostCores = remember { Runtime.getRuntime().availableProcessors() }
                    val hostMemMiB = remember {
                        runCatching {
                            java.io.File("/proc/meminfo").useLines { lines ->
                                lines.first { it.startsWith("MemTotal:") }.split(Regex("\\s+"))[1].toLong() / 1024
                            }.toInt()
                        }.getOrDefault(0)
                    }
                    Caption("基本信息" + if (hostMemMiB > 0) "  ·  宿主机 ${hostCores} 核 / ${hostMemMiB / 1024} GiB 内存" else "  ·  宿主机 ${hostCores} 核")
                    ALSTextField("虚拟机名称",cfg.name){cfg=cfg.copy(name=it)}
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        ALSTextField("vCPU",cpu,Modifier.weight(1f),numeric=true){cpu=it}
                        ALSTextField("内存 · MiB",ram,Modifier.weight(1f),numeric=true){ram=it}
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val ramPresets = listOf(2048 to "2 GiB", 4096 to "4 GiB", 6144 to "6 GiB", 8192 to "8 GiB", 12288 to "12 GiB")
                            .filter { hostMemMiB <= 0 || it.first <= hostMemMiB - 2048 }
                        val curRam = ram.toIntOrNull() ?: 0
                        for ((mib, label) in ramPresets) {
                            if (curRam == mib) {
                                Button({ ram = mib.toString() }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                                    Text(label, style = MaterialTheme.typography.labelMedium)
                                }
                            } else {
                                OutlinedButton({ ram = mib.toString() }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                                    Text(label, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    Caption("设备与启动")
                }
                @Composable fun group(t:String,n:String,body:@Composable ()->Unit){
                    if(section==t) body()
                    else if(section.isEmpty()) Entry(when(t){
                        "存储"->R.drawable.storage
                        "启动"->R.drawable.power
                        "网络"->R.drawable.topology
                        "音频"->R.drawable.sound_vm
                        "显示与图形"->R.drawable.machines
                        else->R.drawable.controls
                    },t,n){section=t}
                }
                @Composable fun path(t:String,v:String,iso:Boolean?=null,f:(String)->Unit){
                    ALSTextField(t,v,path=true,trailing={ImagePicker(iso,v,select=f)},onValueChange=f)
                }
                Panel {
                fun changeDevices(next:QemuGzvmConfig){
                    val before=cfg.devices()
                    val after=next.devices()
                    val order=cfg.priority().mapNotNull{key->
                        after.entries.firstOrNull{it.value==before[key]}?.key ?: key.takeIf{it in after && before.size==after.size}
                    }.distinct()
                    cfg=next.copy(bootOrder=if(order.isEmpty() && cfg.bootOrder!=emptyList<String>())null else order)
                }
                group("存储",cfg.media().joinToString {it.substringAfterLast('/')}.ifEmpty{"未选择介质"}){
                    for(cd in listOf(false,true)){
                        val t=if(cd) "ISO 介质 · 只读" else "虚拟硬盘"
                        val files=if(cd) cfg.isoPaths else cfg.diskPaths
                        fun replace(list:List<String>){changeDevices(if(cd) cfg.copy(isoPaths=list,cdrom=list.isNotEmpty()) else cfg.copy(diskPaths=list,disk=list.isNotEmpty(),diskOptions=list.mapIndexed{idx,path->
                            val old=files.indexOf(path)
                            if(old>=0)cfg.options(old) else if(list.size==files.size)cfg.options(idx) else DiskOptions()
                        }))}
                        val enabled=if(cd) cfg.cdrom else cfg.disk
                        ALSSwitchRow(t,checked=enabled){on->
                            changeDevices(if(cd)cfg.copy(cdrom=on) else cfg.copy(disk=on))
                            if(on && files.isEmpty()) replace(listOf(""))
                        }
                        if(enabled){
                            files.forEachIndexed { i,v->
                                val pos=cfg.priority().indexOf(cfg.devices().entries.find{it.value==v}?.key.orEmpty())
                                Caption(if(pos<0)"仅挂载" else "启动顺序  ${pos+1}")
                                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                                    Box(Modifier.weight(1f)){path(t+" "+(i+1),v,cd){s->replace(files.toMutableList().apply{set(i,s)})}}
                                }
                                Row{
                                    if(i>0)TextButton({replace(files.toMutableList().apply{add(i-1,removeAt(i))})}){Text("上移")}
                                    if(i<files.lastIndex)TextButton({replace(files.toMutableList().apply{add(i+1,removeAt(i))})}){Text("下移")}
                                    TextButton({
                                        replace(files.filterIndexed{j,_->i!=j})
                                    }){Text("卸载")}
                                }
                                if(!cd && v.isNotBlank())DiskSettings(v,cfg.options(i),cfg.iothread){o->
                                    cfg=cfg.copy(diskOptions=files.indices.map{if(it==i)o else cfg.options(it)})
                                }
                            }
                            TextButton({replace(files+"")}){Text(if(cd)"+ 挂载 ISO" else "+ 添加硬盘")}
                        }
                    }
                    if(cfg.disk || cfg.cdrom) ALSSwitchRow("独立 I/O 线程",checked=cfg.iothread){cfg=cfg.copy(iothread=it)}

                }
                group("启动",args["-kernel"]?.substringAfterLast('/') ?: cfg.priority().mapNotNull{cfg.devices()[it]?.substringAfterLast('/')}.joinToString(" → ").ifEmpty{"UEFI 默认"}){
                    val order=cfg.priority()
                    val devices=cfg.devices()
                    fun setOrder(ids:List<String>){cfg=cfg.copy(bootOrder=ids,cdromFirst=ids.firstOrNull()?.startsWith("cd")==true)}
                    Caption("UEFI 启动顺序 · 未排序设备仍挂载，不指定 bootindex")
                    (order+devices.keys.filterNot{it in order}).forEach{key->
                        val i=order.indexOf(key)
                        Line((if(i<0)"—" else (i+1).toString())+"   "+devices.getValue(key).substringAfterLast('/'),key){
                            if(i>0)TextButton({setOrder(order.toMutableList().apply{add(i-1,removeAt(i))})}){Text("上移")}
                            if(i>=0)TextButton({setOrder(order-key)}){Text("移出")}
                            else TextButton({setOrder(order+key)}){Text("加入")}
                        }
                    }
                    TextButton({cfg=cfg.copy(bootOrder=null,cdromFirst=false)}){Text("恢复默认顺序")}
                    path("固件",cfg.uefiPath){cfg=cfg.copy(uefiPath=it)}
                    path("VirtIO ROM",cfg.efiVirtioRomPath){cfg=cfg.copy(efiVirtioRomPath=it)}
                    path("Linux 内核",args["-kernel"].orEmpty()){set("-kernel",it)}
                    if("-kernel" in args || args.keys.any{it in listOf("-initrd","-dtb","-append")}){
                        for(k in listOf("-initrd","-dtb")) path(k,args[k].orEmpty()){set(k,it)}
                        ALSTextField("内核参数",args["-append"].orEmpty()){set("-append",it)}
                    }
                    ALSTextField("启动选项 · -boot",args["-boot"].orEmpty(),placeholder="menu=on"){set("-boot",it)}
                    ALSSwitchRow("串口控制台",checked=cfg.serial){cfg=cfg.copy(serial=it)}
                    ALSSwitchRow("重启时关机",checked="-no-reboot" in args){set("-no-reboot",if(it)"1" else "")}
                }
                val sshPort = ports.split(",").firstOrNull { it.substringAfter(":", "").trim() == "22" }?.substringBefore(":")?.trim()?.takeIf { it.isNotEmpty() }
                val netSub = if(!cfg.network) "未连接" else buildString {
                    append(cfg.networks.joinToString("  /  "){cfg.resolvedNetworks().links[it]?.name ?: networkName(it)})
                    if (sshPort != null) append("  ·  SSH :$sshPort")
                }
                group("网络", netSub){
                    ALSSwitchRow("启用网络",checked=cfg.network){cfg=cfg.copy(network=it)}
                    if(cfg.network){
                        NetworkFields(cfg,{cfg=it},ports){ports=it}
                    }
                }
                val vramInt=vram.toIntOrNull() ?: 0
                val vramLabel=if(vramInt<=0)"自动显存" else if(vramInt%1024==0)"${vramInt/1024} GiB 显存" else "$vramInt MiB 显存"
                val displaySub=if(cfg.displayDevice=="virtio-gpu-kbase-pci") choiceTitle(cfg.displayDevice)+"   ·   "+vramLabel else choiceTitle(cfg.displayDevice)
                group("显示与图形",displaySub){
                    ALSChoiceField("显示设备",cfg.displayDevice,listOf("virtio-gpu-kbase-pci","virtio-gpu-gl-pci","ramfb","off")){cfg=cfg.copy(displayDevice=it)}
                    if(cfg.displayDevice=="virtio-gpu-kbase-pci") {
                        val vramPreset=when(vramInt){0->"自动";2048->"2 GiB";4096->"4 GiB";6144->"6 GiB";8192->"8 GiB";else->"自定义"}
                        ALSChoiceField("独立显存上限 · Heap 0",vramPreset,listOf("自动","2 GiB","4 GiB","6 GiB","8 GiB")){sel->
                            vram=when(sel){"2 GiB"->"2048";"4 GiB"->"4096";"6 GiB"->"6144";"8 GiB"->"8192";else->""}
                        }
                        ALSTextField("自定义显存 · MiB（留空自动）",vram,numeric=true,placeholder="自动（动态分配宿主内存）"){vram=it}
                        ALSChoiceField("共享显存窗口 · Arena","${cfg.kbaseHostMemMiB}M",listOf("256M","512M","1024M")){
                            cfg=cfg.copy(kbaseHostMemMiB=it.removeSuffix("M").toIntOrNull() ?: 256)
                        }
                        Caption("独立显存（Heap 0）与零拷贝画面缓冲（dma_heap）均不占客机内存；共享窗口（64 位高地址 BAR4）用于 CPU↔GPU 传输，支持 256M / 512M / 1 GiB。")
                    }
                    if(cfg.displayDevice=="virtio-gpu-kbase-pci" || cfg.displayDevice=="virtio-gpu-gl-pci") {
                        val curW = width.toIntOrNull() ?: 0
                        val curH = height.toIntOrNull() ?: 0
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            for((label,wh) in listOf("600×1300" to (600 to 1300),"1200×2600" to (1200 to 2600),"720p" to (1280 to 720),"1080p" to (1920 to 1080))){
                                val selected = curW == wh.first && curH == wh.second
                                if (selected) {
                                    Button({width=wh.first.toString();height=wh.second.toString()},contentPadding=PaddingValues(horizontal=12.dp,vertical=4.dp)){Text(label,style=MaterialTheme.typography.labelMedium)}
                                } else {
                                    OutlinedButton({width=wh.first.toString();height=wh.second.toString()},contentPadding=PaddingValues(horizontal=12.dp,vertical=4.dp)){Text(label,style=MaterialTheme.typography.labelMedium)}
                                }
                            }
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            ALSTextField("宽度",width,Modifier.weight(1f),numeric=true){width=it}
                            ALSTextField("高度",height,Modifier.weight(1f),numeric=true){height=it}
                        }
                    }
                }
                group("音频",if(cfg.audioOutput)"AAudio · 需要 virtio-snd 驱动" else "已关闭"){
                    ALSSwitchRow("播放",checked=cfg.audioOutput){cfg=cfg.copy(audioOutput=it,audioInput=it && cfg.audioInput)}
                    ALSSwitchRow("麦克风",checked=cfg.audioInput){if(it) mic.launch(android.Manifest.permission.RECORD_AUDIO) else cfg=cfg.copy(audioInput=false)}
                }
                group("高级参数","输入总线、内存、时钟、看门狗与设备属性"){
                    ALSSwitchRow("USB 输入总线","xHCI · 关闭后使用 VirtIO","-usb" in args){set("-usb",if(it)"1" else "")}
                    for((k,t) in listOf("-mem-prealloc" to "预分配内存","-nodefaults" to "不创建设备默认项","-numa" to "单 NUMA 节点")){
                        ALSSwitchRow(t,null,k in args){set(k,if(!it) "" else if(k=="-numa") "node" else "1")}
                    }
                    ALSChoiceField("看门狗 · 需客户机启用 SBSA 驱动",args["-watchdog-action"]?:"关闭",
                        listOf("关闭","reset","shutdown","poweroff","pause","debug","none")){set("-watchdog-action",if(it=="关闭")"" else it)}
                    for((k,t) in listOf("-name" to "QEMU 名称","-uuid" to "UUID","-rtc" to "实时时钟","-seed" to "随机种子","-msg" to "日志选项","-global" to "设备属性 · 每行一条")){
                        ALSTextField(t,args[k].orEmpty(),singleLine=k!="-global"){set(k,it)}
                    }
                }
                }
                Spacer(Modifier.height(16.dp))
            }
            }
            Row(Modifier.padding(16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                OutlinedButton({commit(0)},Modifier.weight(1f),enabled=!isRunning){Text("保存")}
                Button({commit(1)},Modifier.weight(1.5f),enabled=!isRunning){Text("保存并启动")}
            }
        }
    }
}

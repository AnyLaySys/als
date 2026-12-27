package sui.k.als

import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import sui.k.als.ui.*
import sui.k.als.qemu.gzvm.*
import kotlinx.coroutines.*
import org.json.JSONArray

@Composable
internal fun Panel(content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom=12.dp)
        .background(MaterialTheme.colorScheme.surfaceContainerLow,RoundedCornerShape(20.dp))
        .padding(horizontal=16.dp,vertical=6.dp),content=content)
}

@Composable
internal fun Caption(label:String) {
    Text(label, Modifier.padding(top=8.dp,bottom=12.dp),color=MaterialTheme.colorScheme.onSurfaceVariant,
        style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Medium)
}

@Composable
internal fun Glyph(icon:Int, tint:Color=MaterialTheme.colorScheme.primary) {
    Box(Modifier.size(40.dp).background(tint.copy(alpha=.13f),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center){
        Icon(painterResource(icon),null,Modifier.size(22.dp),tint=tint)
    }
}

@Composable
internal fun Entry(icon:Int,title:String,detail:String,go:()->Unit){
    Row(Modifier.fillMaxWidth().clickable(onClick=go).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Glyph(icon)
        Column(Modifier.weight(1f)){
            Text(title,fontWeight=FontWeight.SemiBold)
            Text(detail,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        Icon(painterResource(R.drawable.next_vm),null,Modifier.size(18.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Machine(name:String,status:String,c:QemuGzvmConfig?,files:List<String>,running:Boolean,open:()->Unit,
    menu:@Composable ()->Unit, launch:@Composable ()->Unit){
    val scheme=MaterialTheme.colorScheme
    val os by produceState("",c){
        value=if(c==null)"" else withContext(Dispatchers.IO){runCatching{guestSystem(c)}.getOrDefault("")}
    }
    val badge=systemBadges[os]
    Panel {
        Row(Modifier.fillMaxWidth().clickable(onClick=open).padding(top=9.dp),verticalAlignment=Alignment.CenterVertically){
            if(badge!=null) Box(Modifier.size(44.dp).background(badge.second,RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center){
                Icon(painterResource(badge.first),os,Modifier.size(28.dp),tint=Color.White)
            } else if(os.isNotEmpty()) Box(Modifier.size(44.dp).background(scheme.primaryContainer,RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center){
                if(os=="Windows")Canvas(Modifier.size(24.dp)){
                    val cell=size.width/2
                    for(i in 0..3)drawRect(scheme.primary,androidx.compose.ui.geometry.Offset(i%2*cell,i/2*cell),androidx.compose.ui.geometry.Size(cell-2.dp.toPx(),cell-2.dp.toPx()))
                } else Text(os.take(2),fontSize=18.sp,fontWeight=FontWeight.Bold,color=scheme.onPrimaryContainer)
            } else Glyph(R.drawable.machines)
            Column(Modifier.weight(1f).padding(start=12.dp)){
                Text(name,fontSize=19.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text("●  "+status+if(os.isBlank())"" else "  ·  $os",style=MaterialTheme.typography.bodySmall,color=when {
                    running->scheme.primary;status=="异常退出"->scheme.error;else->scheme.onSurfaceVariant
                })
            }
            menu()
        }
        Text(files.joinToString(" · "){it.substringAfterLast('/')}.ifEmpty{if(c?.extraArgs?.contains("-kernel")==true)"Linux 内核" else "未选择启动介质"},
            Modifier.fillMaxWidth().clickable(onClick=open).padding(vertical=12.dp),style=MaterialTheme.typography.bodyMedium,
            maxLines=1,overflow=TextOverflow.Ellipsis,color=scheme.onSurfaceVariant)
        HorizontalDivider(color=scheme.outlineVariant)
        Row(Modifier.fillMaxWidth().heightIn(min=58.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            if(c!=null){
                Icon(painterResource(R.drawable.chip_vm),null,Modifier.size(17.dp),tint=scheme.onSurfaceVariant)
                Text("${c.cpuCores} 核",style=MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(6.dp))
                Icon(painterResource(R.drawable.memory_vm),null,Modifier.size(17.dp),tint=scheme.onSurfaceVariant)
                Text(if(c.memMiB%1024==0)"${c.memMiB/1024} GiB" else "${c.memMiB} MiB",style=MaterialTheme.typography.labelLarge)
                val gpuTag=when(c.displayDevice){
                    "virtio-gpu-kbase-pci"->if(c.kbaseVramMiB<=0)"Mali · 自动" else if(c.kbaseVramMiB%1024==0)"Mali · ${c.kbaseVramMiB/1024}G" else "Mali · ${c.kbaseVramMiB}M"
                    "virtio-gpu-gl-pci"->"VirGL"
                    "ramfb"->"ramfb"
                    else->""
                }
                if(gpuTag.isNotEmpty()){
                    Spacer(Modifier.width(6.dp))
                    Text(gpuTag,style=MaterialTheme.typography.labelMedium,color=scheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.weight(1f))
            launch()
        }
    }
}

internal fun networkName(k:String)=when(k){"nat"->"共享上网（NAT）";"host"->"仅主机";else->"隔离网络"}

internal data class DaemonSnapshot(
    val managerRunning: Boolean = false,
    val managerPid: Int = 0,
    val socketReady: Boolean = false,
    val powerdPid: Int = 0,
    val gpuFreqMhz: Int = 0,
    val gpuOpp: Int = -1,
    val haltPollNs: Int = -1
)

internal fun probeDaemonSnapshot(): DaemonSnapshot {
    val managerUp = ManagerService.running
    val managerPid = android.os.Process.myPid()
    val script = """
        echo "SOCK=$(grep -q 'sui.k.als.manager.v1' /proc/net/unix 2>/dev/null && echo 1 || echo 0)"
        PPID_VAL=$(pidof panvk-kbase-powerd 2>/dev/null | awk '{print $1}')
        if [ -z "${'$'}PPID_VAL" ]; then
            PPID_VAL=$(ps -ef 2>/dev/null | awk '/panvk-kbase-powerd/ && !/awk/ {print $2; exit}')
        fi
        echo "POWERD=${'$'}{PPID_VAL:-0}"
        if [ -r /sys/kernel/gzvm/halt_poll_ns ]; then
            echo "HALT_POLL=$(cat /sys/kernel/gzvm/halt_poll_ns 2>/dev/null || echo -1)"
        fi
        if [ -r /proc/gpufreqv2/gpufreq_status ]; then
            grep -m1 '\[GPU   OPP\]' /proc/gpufreqv2/gpufreq_status 2>/dev/null || true
        fi
    """.trimIndent()
    var sockReady = false
    var powerdPid = 0
    var freqMhz = 0
    var opp = -1
    var haltPollNs = -1
    runCatching {
        val out = rootRead(script)
        for (line in out.lines()) {
            when {
                line.startsWith("SOCK=") -> sockReady = line.removePrefix("SOCK=").trim() == "1"
                line.startsWith("POWERD=") -> powerdPid = line.removePrefix("POWERD=").trim().toIntOrNull() ?: 0
                line.startsWith("HALT_POLL=") -> haltPollNs = line.removePrefix("HALT_POLL=").trim().toIntOrNull() ?: -1
                line.contains("Freq:") -> {
                    Regex("""Index:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { opp = it }
                    Regex("""Freq:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { freqMhz = it / 1000 }
                }
            }
        }
    }
    return DaemonSnapshot(managerUp, managerPid, sockReady || managerUp, powerdPid, freqMhz, opp, haltPollNs)
}

@Composable
internal fun DaemonStatusCard(
    snapshot: DaemonSnapshot?,
    liveWorkers: List<Pair<Int, Int>>,
    onRefresh: () -> Unit,
    onStartManager: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Caption("守护进程与服务状态")
    Panel {
        if (snapshot == null) {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("正在检测守护进程状态…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            return@Panel
        }
        val workerDetail = if (liveWorkers.isEmpty()) {
            "空闲（0 / 2 槽位）"
        } else {
            "活跃 ${liveWorkers.size} / 2 槽位 · " + liveWorkers.joinToString("，") { (slot, pid) ->
                "槽位 ${slot + 1} (PID $pid)"
            }
        }
        Line(
            title = "ALS 管理守护服务",
            note = (if (snapshot.managerRunning) "● 运行中 · PID ${snapshot.managerPid}" else "● 未运行") +
                (if (snapshot.socketReady) " · RPC 就绪" else " · RPC 未监听") +
                "\nQEMU 工作进程：$workerDetail"
        ) {
            if (!snapshot.managerRunning) {
                TextButton(onStartManager) { Text("启动") }
            } else {
                Text("正常", style = MaterialTheme.typography.labelMedium, color = scheme.primary, fontWeight = FontWeight.SemiBold)
            }
        }
        val powerdNote = buildString {
            append(if (snapshot.powerdPid > 0) "● 运行中 · PID ${snapshot.powerdPid}" else "● 未检测到（仅使用系统默认调频）")
            if (snapshot.gpuFreqMhz > 0) {
                append("\n宿主机 Mali GPU：${snapshot.gpuFreqMhz} MHz")
                if (snapshot.gpuOpp >= 0) append("（OPP ${snapshot.gpuOpp}）")
            }
        }
        Line(
            title = "Mali 调频守护进程（panvk-kbase-powerd）",
            note = powerdNote
        ) {
            Text(
                if (snapshot.powerdPid > 0) "运行中" else "未运行",
                style = MaterialTheme.typography.labelMedium,
                color = if (snapshot.powerdPid > 0) scheme.primary else scheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (snapshot.haltPollNs >= 0) {
            Line(
                title = "GZVM 内核自适应轮询",
                note = if (snapshot.haltPollNs > 0) "已启用 · 上限 ${snapshot.haltPollNs / 1000} µs（空闲自动回落 0）" else "已关闭（halt_poll_ns = 0）"
            ) {
                Text(
                    if (snapshot.haltPollNs > 0) "${snapshot.haltPollNs / 1000} µs" else "关闭",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (snapshot.haltPollNs > 0) scheme.primary else scheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onRefresh) { Text("刷新状态") }
        }
    }
}

@Composable
internal fun Driver(status:String,enabled:Boolean,details:()->Unit,change:(String)->Unit,importFile:(String)->Unit){
    val fields=status.split(" ").associate{it.substringBefore("=") to it.substringAfter("=")}
    val choices=mapOf("auto" to "自动匹配","system" to "系统","builtin" to "内置","imported" to "已导入")
    var choosing by rememberSaveable {mutableStateOf(false)}
    var importing by rememberSaveable {mutableStateOf(false)}
    var path by rememberSaveable {mutableStateOf("")}
    Caption("内核模块")
    Panel {
        Entry(R.drawable.chip_vm,"虚拟化驱动",if("source" in fields) moduleSummary(status).substringBefore("\n") else "无法读取模块状态",details)
        if(fields["blocked"]=="yes") Text("已暂停自动加载",color=MaterialTheme.colorScheme.error)
        if(enabled){
            Line("加载策略",click={choosing=!choosing}){Text(choices[fields["policy"]] ?: "选择",color=MaterialTheme.colorScheme.primary);Icon(painterResource(R.drawable.expand_more),null)}
            if(choosing) choices.forEach{(key,title)->
                Row(Modifier.fillMaxWidth().clickable{choosing=false;if(key!=fields["policy"])change(key)},verticalAlignment=Alignment.CenterVertically){
                    RadioButton(fields["policy"]==key,{choosing=false;if(key!=fields["policy"])change(key)})
                    Text(title)
                }
            }
            TextButton({importing=!importing}){Text(if(importing)"取消导入" else "导入模块文件")}
            if(importing){
                ALSTextField("模块路径",path,path=true,trailing={ImagePicker(path=path,module=true){path=it}},supporting="仅接受与当前版本校验值匹配的 .ko"){path=it}
                Button({importFile(path)},enabled=path.startsWith("/") && path.endsWith(".ko")){Text("校验并导入")}
            }
        } else Text("关闭全部虚拟机后可切换模块",Modifier.padding(bottom=12.dp))
    }
}

internal fun moduleSummary(status:String):String {
    val fields=status.trim().split(Regex("\\s+")).associate{it.substringBefore("=") to it.substringAfter("=")}
    fun label(key:String)=when(fields[key]){
        "auto"->"自动匹配"
        "builtin"->"应用内置"
        "builtin_prev"->"旧版内置"
        "system"->"系统自带"
        "imported"->"手动导入"
        else->"未知来源"
    }
    return buildString{
        appendLine(if(fields["refs"]=="missing")"尚未加载" else label("source")+" · "+if(fields["refs"]=="0")"空闲" else "使用中")
        appendLine("加载策略    "+label("policy"))
        appendLine("自动加载    "+if(fields["blocked"]=="yes")"已暂停" else "允许")
        appendLine("模块文件    gzvm.ko")
        fields["build"]?.takeIf{it.length>=8}?.let{append("构建版本    "+it.take(8))}
    }.trim()
}

// Simple Icons 13.21.0, CC0-1.0. See docs/guest-icons.md.
private val systemBadges=mapOf(
    "Ubuntu" to (R.drawable.os_ubuntu to Color(0xFFE95420)),
    "Alpine" to (R.drawable.os_alpinelinux to Color(0xFF0D597F)),
    "Debian" to (R.drawable.os_debian to Color(0xFFA81D33)),
    "Fedora" to (R.drawable.os_fedora to Color(0xFF294172)),
    "Arch" to (R.drawable.os_archlinux to Color(0xFF1793D1)),
    "Manjaro" to (R.drawable.os_manjaro to Color(0xFF20775B)),
    "CentOS" to (R.drawable.os_centos to Color(0xFF932279)),
    "Rocky" to (R.drawable.os_rockylinux to Color(0xFF08795D)),
    "AlmaLinux" to (R.drawable.os_almalinux to Color(0xFF196B88)),
    "RedHat" to (R.drawable.os_redhat to Color(0xFFB80000)),
    "openSUSE" to (R.drawable.os_opensuse to Color(0xFF387A24)),
    "Kali" to (R.drawable.os_kalilinux to Color(0xFF3672A0)),
    "Mint" to (R.drawable.os_linuxmint to Color(0xFF488735)),
    "Gentoo" to (R.drawable.os_gentoo to Color(0xFF54487A)),
    "FreeBSD" to (R.drawable.os_freebsd to Color(0xFFA01810)),
    "OpenBSD" to (R.drawable.os_openbsd to Color(0xFF946900)),
    "NetBSD" to (R.drawable.os_netbsd to Color(0xFF97491D)),
    "Android" to (R.drawable.os_android to Color(0xFF188347)),
    "NixOS" to (R.drawable.os_nixos to Color(0xFF486CAD)),
    "Void" to (R.drawable.os_voidlinux to Color(0xFF465F39)),
    "Artix" to (R.drawable.os_artixlinux to Color(0xFF297AA0))
)

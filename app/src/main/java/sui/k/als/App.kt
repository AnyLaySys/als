package sui.k.als

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*
import java.util.UUID

private val tabs = listOf("虚拟机","磁盘","网络","监控","管理")
private val icons = listOf(R.drawable.machines,R.drawable.storage,R.drawable.topology,R.drawable.pulse,R.drawable.controls)

internal fun tool(vararg args:String):String {
    val base = ALSApplication.instance.noBackupFilesDir.resolve("gzvm")
    val module = args.first()=="module"
    val path = base.resolve(if(module) "module.sh" else "als")
    val cmd = "sh " + quote(path.path) + " " + args.drop(if(module) 1 else 0).joinToString(" ") { quote(it) }
    val p = ProcessBuilder(su,"-c",cmd).redirectErrorStream(true).start()
    val result = p.inputStream.bufferedReader().use { it.readText() }.trim()
    check(p.waitFor()==0) { result.ifBlank { "执行失败" } }
    return result.ifBlank { "已完成" }
}

@Composable
internal fun Line(title:String, note:String="", click:(()->Unit)?=null, end:@Composable ()->Unit={}) {
    Row(Modifier.fillMaxWidth().then(if(click!=null) Modifier.clickable(onClick=click) else Modifier)
        .heightIn(min=56.dp).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
            if(note.isNotBlank()) Text(note,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines=3,overflow=TextOverflow.Ellipsis)
        }
        end()
    }
    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun App(onQemuGunyah:()->Unit, active:Boolean,onDisplay:()->Unit,onConsole:()->Unit,
    onStart:(QemuGzvmConfig,String)->Unit,onEdit:(String)->Unit) {
    val context=LocalContext.current
    val revision by profileRevision.collectAsState()
    val machines by produceState(emptyList<Pair<GzvmProfile,QemuGzvmConfig?>>(),revision) {
        value=withContext(Dispatchers.IO){ profiles(context) }
    }
    var once by remember { mutableStateOf<Pair<String,QemuGzvmConfig>?>(null) }
    once?.let{(id,c)->OnceDialog(id,c,{once=null},onStart)}
    val scope= rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var fromNetwork by rememberSaveable {mutableStateOf(false)}
    var monitorSection by rememberSaveable{mutableIntStateOf(0)}
    var monitorId by rememberSaveable {mutableStateOf("auto")}
    var diskSource by rememberSaveable {mutableStateOf("")}
    var disks by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String,()->Unit>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val states=rememberSaveableStateHolder()
    fun run(action:()->String) {
        if(working) return
        working=true
        scope.launch {
            result=withContext(Dispatchers.IO){ runCatching(action).getOrElse { it.message ?: it.toString() } }
            working=false
            reload++
        }
    }
    fun inspect(vararg args:String)=run { tool(*args) }
    fun new(source:String) {
        creating=false
        context.startActivity(android.content.Intent(context,MainActivity::class.java)
            .putExtra("destination", Destination.Gzvm.name).putExtra("profile",UUID.randomUUID().toString()).putExtra("source",source))
    }
    BackHandler(active || tab!=0){ if(tab==3 && fromNetwork){tab=2;fromNetwork=false} else if(tab!=0) tab=0 else (context as android.app.Activity).moveTaskToBack(true) }
    if(disks){ DiskTools(diskSource) { disks=false }; return }
    val live=VMRuntime.workers.count { it.busy }
    val gz="gzvm" in backends
    val wide=LocalConfiguration.current.screenWidthDp>=700
    Scaffold(bottomBar={
        if(!wide) NavigationBar(containerColor=MaterialTheme.colorScheme.surfaceContainerLow) {
            tabs.forEachIndexed { i,label -> NavigationBarItem(tab==i,{fromNetwork=false;tab=i},
                {Icon(painterResource(icons[i]),null)},label={ Text(label) }) }
        }
    }) { pad ->
        Row(Modifier.padding(pad).fillMaxSize()){
            if(wide) NavigationRail { tabs.forEachIndexed { i,t ->
                NavigationRailItem(tab==i,{fromNetwork=false;tab=i},{Icon(painterResource(icons[i]),null)},label={Text(t)})
            } }
            states.SaveableStateProvider(tab) {
                if(tab==3)Monitor(machines.associate {it.first.id to it.second?.name},monitorId,{monitorId=it},monitorSection,{monitorSection=it},reload,{reload++}){args->
                    if(args[1]=="delete")confirm="删除所选的 ${args.size-2} 份运行日志？" to {inspect(*args)} else inspect(*args)
                } else LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(18.dp,16.dp,18.dp,28.dp)){
                    if(tab==0 || tab==4)item {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(tabs[tab],Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                            if(tab==0 && gz) Button({ creating=true }) { Icon(painterResource(R.drawable.add),null);Text("新建") }

                            if(tab>=2) IconButton({reload++}){Icon(painterResource(R.drawable.refresh_vm),"刷新")}
                        }
                        if(working) SlowProgress()
                        Spacer(Modifier.height(12.dp))
                    }
                    when(tab) {
                        0 -> {
                            item {
                                val daemon by produceState<DaemonSnapshot?>(null, reload, live) {
                                    value = withContext(Dispatchers.IO) { probeDaemonSnapshot() }
                                }
                                if(backends.isEmpty()) TextButton({scope.launch { runCatching { detect() }.onFailure { result=it.toString() } }}){Text("未检测到设备 · 重试")}
                                if("gunyah" in backends && !gz) Button(onQemuGunyah){ Text("打开虚拟机设置") }
                                daemon?.let { d ->
                                    val scheme = MaterialTheme.colorScheme
                                    val summary = buildString {
                                        append(if (d.managerRunning) "管理服务正常" else "管理服务未启动")
                                        append("  ·  ")
                                        append(if (d.powerdPid > 0) "GPU 调频守护运行中" else "GPU 调频守护未启动")
                                        if (d.gpuFreqMhz > 0) append(" (${d.gpuFreqMhz} MHz)")
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().padding(bottom = 10.dp)
                                            .background(scheme.surfaceContainerLow, RoundedCornerShape(14.dp))
                                            .clickable { tab = 4 }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            "●",
                                            color = if (d.managerRunning && d.powerdPid > 0) scheme.primary else scheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                        Text(
                                            summary,
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text("详情", style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                                    }
                                }
                            }
                            if(gz) items(machines,key={it.first.id}) { (p,c) ->
                                val w=VMRuntime.find(p.id)
                                val running=w?.busy==true
                                var menu by remember { mutableStateOf(false) }
                                val files=c?.media().orEmpty()
                                val ready=c!=null && (files.isNotEmpty() || "-kernel" in c.extraArgs)
                                val status=when(w?.state){
                                    VMRunState.Starting -> "启动中"
                                    VMRunState.Running -> "运行中"
                                    VMRunState.Stopping -> "关机中"
                                    VMRunState.Failed -> "异常退出"
                                    else -> if(ready) "已关机" else "待配置"
                                }
                                val open={ if(running){ VMRuntime.select(w);onDisplay() } else if(c!=null) onEdit(p.id) }
                                Machine(c?.name ?: "配置读取失败",status,c,files,running,open,menu={
                                    Box {
                                        IconButton({menu=true}){Icon(painterResource(R.drawable.more_vm),"更多")}
                                        DropdownMenu(menu,{menu=false}){
                                            fun close(){menu=false}
                                            @Composable fun option(label:String,f:()->Unit){
                                                DropdownMenuItem({Text(label)},{close();f()})
                                            }
                                            if(running){
                                                if(c?.serial==true)option("串口终端"){VMRuntime.select(w);onConsole()}
                                                option("性能"){monitorId=p.id;monitorSection=0;tab=3}
                                                option("关机"){inspect("shutdown",p.id)}
                                                option("重启"){inspect("restart",p.id)}
                                                option("强制停止"){confirm="强制停止可能导致数据丢失" to {inspect("force-stop",p.id)}}
                                            } else if(c!=null) {
                                                option("编辑硬件"){onEdit(p.id)}
                                                if(ready) option("仅本次启动"){once=p.id to c}
                                                if(ready) option("后台启动"){inspect("start",p.id)}
                                                option("复制配置"){new("copy:"+p.id)}
                                                option("备份"){inspect("tasks","submit","backup",p.id,"$alsDir/backups/"+UUID.randomUUID())}
                                            }
                                            option("启动命令"){inspect("args",p.id)}
                                            option("配置 JSON"){inspect("export",p.id)}
                                            if(!running && p.id!="config") option("删除配置"){confirm="删除配置并保留磁盘？" to {inspect("delete",p.id)}}
                                        }
                                    }
                                }){
                                    Button({if(running || !ready) open() else onStart(c,p.id)},
                                        enabled=c!=null && (running || !ready || live<2),shape=RoundedCornerShape(12.dp),
                                        contentPadding=PaddingValues(horizontal=16.dp)){
                                        Icon(painterResource(if(running) R.drawable.preview else if(ready) R.drawable.play_vm else R.drawable.controls),null,Modifier.size(18.dp))
                                        Text(if(running)"  进入" else if(ready)"  启动" else "  配置")
                                    }
                                }
                            }
                        }
                        1 -> item { DiskShelf(machines,active){diskSource=it;disks=true} }
                        2 -> item {
                            Networks(machines){id->
                                if(VMRuntime.find(id)?.busy==true){fromNetwork=true;monitorId=id;monitorSection=0;tab=3}
                                else context.startActivity(android.content.Intent(context,MainActivity::class.java)
                                    .putExtra("destination",Destination.Gzvm.name).putExtra("profile",id).putExtra("section","网络"))
                            }
                        }
                        4 -> item {
                            val daemon by produceState<DaemonSnapshot?>(null, reload, live) {
                                value = withContext(Dispatchers.IO) { probeDaemonSnapshot() }
                            }
                            val liveWorkers = VMRuntime.workers.filter { it.busy }.map { it.slot to it.pid }
                            DaemonStatusCard(
                                snapshot = daemon,
                                liveWorkers = liveWorkers,
                                onRefresh = { reload++ },
                                onStartManager = {
                                    context.startForegroundService(android.content.Intent(context, ManagerService::class.java))
                                    reload++
                                }
                            )
                            val module by produceState("",reload,live){
                                value=withContext(Dispatchers.IO){runCatching {tool("module","status")}.getOrElse {it.toString()} }
                            }

                            if(gz && module.isBlank()) SlowProgress() else if(gz) Driver(module,!active,{result=module},{k->
                                confirm="切换加载策略可能需要重启手机，继续？" to {inspect("module",k)}
                            }){path->inspect("module","import",path)}
                            Caption("帮助")
                            Panel{Entry(R.drawable.terminal,"终端使用指南","连接、启动与管理虚拟机"){run{context.assets.open("cli-guide.txt").bufferedReader().use{it.readText()}}}}
                            if(gz && "gunyah" in backends) TextButton(onQemuGunyah){Text("Gunyah")}
                        }
                    }
                }
            }
        }
    }
    var restoring by rememberSaveable { mutableStateOf(false) }
    if(restoring) RestoreDialog({restoring=false}) { source ->
        restoring=false
        inspect("tasks","submit","restore",source,"$images/restored-"+UUID.randomUUID())
    }
    if(creating) AlertDialog({creating=false},title={Text("选择启动来源")},text={
        Column {
            listOf("已有磁盘","安装镜像","Linux 内核","空白虚拟机").forEach { t->Line(t,click={new(t)}){Icon(painterResource(R.drawable.arrow_forward),null)} }
            Line("从备份恢复副本",click={creating=false;restoring=true})
            ImagePicker(json=true){new("json:"+it)}
        }
    },confirmButton={TextButton({creating=false}){Text("取消")}})
    confirm?.let { (title,f)->AlertDialog({confirm=null},title={Text(title)},confirmButton={TextButton({confirm=null;f()}){Text("确认")}},dismissButton={TextButton({confirm=null}){Text("取消")}}) }
    if(result.isNotEmpty()) AlertDialog({result=""},title={Text(if(result.startsWith("在电脑"))"终端使用指南" else "操作详情")},text={
        val summary=remember(result){ describeResult(result) }
        var raw by remember(result){mutableStateOf(false)}
        Column {
            if(summary!=null) TextButton({raw=!raw}){Text(if(raw)"返回摘要" else "查看原始数据")}
            SelectionContainer { Text(if(raw || summary==null) result else summary,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodyMedium) }
        }
    },confirmButton={TextButton({result=""}){Text("关闭")}})
}

internal fun QemuGzvmConfig.media()=((if(disk) diskPaths else emptyList())+(if(cdrom) isoPaths else emptyList())).filter(String::isNotBlank)

private fun describeResult(text:String):String? {
    if(runCatching{UUID.fromString(text)}.isSuccess)return "已提交任务，进度可在监控中查看"
    if(text.startsWith("imported "))return "驱动已校验并导入，请在加载策略中选择已导入。"
    if(text=="module in use")return "驱动正在使用，请关闭虚拟机后重试"
    if(text=="unknown loaded module")return "无法确认已加载的驱动来源，未执行切换"
    if(text=="missing or invalid module")return "驱动文件缺失或版本不匹配"
    if(text=="unload failed")return "无法卸载当前驱动"
    if(text.contains("system restored"))return "切换失败，已恢复系统驱动"
    if(text=="invalid module")return "无法读取模块或文件大小不匹配"
    if(text=="unapproved module digest")return "校验值与当前版本不匹配，未导入"
    if(text=="unsupported kernel or system module")return "当前内核或系统驱动不匹配"
    if("policy=" in text && "source=" in text) return moduleSummary(text)
    if(text.startsWith("[")){
        val rows=runCatching {org.json.JSONArray(text)}.getOrNull() ?: return null
        if(rows.length()==0) return "暂无记录"
        if(rows.optJSONObject(0)?.has("mode")!=true) return null
        return buildString {
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                appendLine(networkName(row.optString("mode")))
                val ports=row.getJSONArray("ports")
                for(j in 0 until ports.length()){
                    val port=ports.getJSONObject(j)
                    append(port.optString("device"))
                    append(if(port.isNull("profile")) "  空闲" else "  已连接")
                    if(!port.isNull("subnet")) append("  "+port.optString("subnet"))
                    appendLine()
                }
                appendLine()
            }
        }.trim()
    }
    if(!text.startsWith("{")) return null
    val obj=runCatching {org.json.JSONObject(text)}.getOrNull() ?: return null
    obj.optJSONArray("instances")?.let { list->
        return if(list.length()==0) "当前没有运行中的虚拟机" else (0 until list.length()).joinToString("\n") { i->
            val vm=list.getJSONObject(i)
            "实例 "+(vm.optInt("slot")+1)+"    进程号 "+vm.optInt("pid")
        }
    }
    val state=when(obj.optString("state")){
        "Stopped"->"已关机"
        "Starting"->"启动中"
        "Running"->"运行中"
        "Failed"->"异常退出"
        else->return null
    }
    return buildString {
        appendLine("实例 "+(obj.optInt("slot")+1)+"   ·   "+state)
        if(obj.optInt("pid")>0) appendLine("进程号   "+obj.optInt("pid"))
        if(obj.has("rssPages")){
            appendLine("常驻内存   "+obj.optLong("rssPages")*obj.optLong("pageBytes")/1048576+" MiB")
            appendLine("累计 CPU 时间   "+obj.optLong("cpuTicks")/obj.optLong("ticksPerSecond").coerceAtLeast(1)+" 秒")
        }
        obj.optJSONArray("ports")?.let { ports->
            for(i in 0 until ports.length()){
                val port=ports.getJSONObject(i)
                appendLine()
                appendLine(port.optString("tap")+"   ·   "+networkName(port.optString("mode")))
                appendLine("接收 "+port.optLong("rx_bytes")/1024+" KiB   发送 "+port.optLong("tx_bytes")/1024+" KiB")
            }
        }
    }.trim()
}

@Composable
internal fun SlowProgress(modifier:Modifier=Modifier.fillMaxWidth()){
    val visible by produceState(false){delay(1000);value=true}
    if(visible) LinearProgressIndicator(modifier)
}

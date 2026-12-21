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
    val scope= rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var onlyLive by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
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
    BackHandler(active || tab!=0){ if(tab!=0) tab=0 else (context as android.app.Activity).moveTaskToBack(true) }
    if(disks){ DiskTools { disks=false }; return }
    val live=VMRuntime.workers.count { it.busy }
    val gz="gzvm" in backends
    val wide=LocalConfiguration.current.screenWidthDp>=700
    Scaffold(bottomBar={
        if(!wide) NavigationBar(containerColor=MaterialTheme.colorScheme.surfaceContainerLow) {
            tabs.forEachIndexed { i,label -> NavigationBarItem(tab==i,{tab=i},
                {Icon(painterResource(icons[i]),null)},label={ Text(label) }) }
        }
    }) { pad ->
        Row(Modifier.padding(pad).fillMaxSize()){
            if(wide) NavigationRail { tabs.forEachIndexed { i,t ->
                NavigationRailItem(tab==i,{tab=i},{Icon(painterResource(icons[i]),null)},label={Text(t)})
            } }
            states.SaveableStateProvider(tab) {
                LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(18.dp,16.dp,18.dp,28.dp)){
                    item {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(tabs[tab],Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                            if(tab==0 && gz) Button({ creating=true }) { Icon(painterResource(R.drawable.add),null);Text("新建") }
                            if(tab==1) Button({disks=true},enabled=!active){Text("磁盘工具")}
                            if(tab>=2) IconButton({reload++}){Icon(painterResource(R.drawable.refresh_vm),"刷新")}
                        }
                        if(working) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                    }
                    when(tab) {
                        0 -> {
                            item {
                                if(backends.isEmpty()) TextButton({scope.launch { runCatching { detect() }.onFailure { result=it.toString() } }}){Text("未检测到设备 · 重试")}
                                if("gunyah" in backends && !gz) Button(onQemuGunyah){ Text("打开虚拟机设置") }
                                if(gz) {
                                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                                        OutlinedTextField(query,{query=it},Modifier.weight(1f),singleLine=true,
                                            leadingIcon={Icon(painterResource(R.drawable.find_vm),null)},colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=androidx.compose.ui.graphics.Color.Transparent,unfocusedContainerColor=MaterialTheme.colorScheme.surfaceContainerLow),placeholder={Text("搜索名称或镜像",style=MaterialTheme.typography.bodyMedium)},shape=RoundedCornerShape(14.dp))
                                        FilterChip(onlyLive,{onlyLive=!onlyLive},{Text("运行中  $live")})
                                    }
                                    Spacer(Modifier.height(14.dp))
                                }
                            }
                            val filtered=machines.filter { (p,c) ->
                                (!onlyLive || VMRuntime.find(p.id)?.busy==true) && (query.isBlank() || c!=null &&
                                    (listOf(c.name)+c.diskPaths+c.isoPaths).any { it.contains(query,true) })
                            }
                            if(gz && filtered.isEmpty()) item { Text("没有符合条件的虚拟机") }
                            if(gz) items(filtered,key={it.first.id}) { (p,c) ->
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
                                                option("串口控制台"){VMRuntime.select(w);onConsole()}
                                                option("性能"){inspect("stats",p.id)}
                                                option("关机"){inspect("shutdown",p.id)}
                                                option("重启"){inspect("restart",p.id)}
                                                option("强制停止"){confirm="强制停止可能导致数据丢失" to {inspect("force-stop",p.id)}}
                                            } else if(c!=null) {
                                                option("编辑硬件"){onEdit(p.id)}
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
                        1 -> {
                            if(active) item {Text("关机后可使用磁盘工具",style=MaterialTheme.typography.bodySmall)}
                            val media=machines.flatMap { (_,c)->c?.media().orEmpty().map { it to c?.name } }.groupBy({it.first},{it.second})
                            items(media.keys.toList()){ path ->
                                Line(path.substringAfterLast('/'),media[path]!!.joinToString()+"\n"+path,{ inspect("disk","info",path) }){
                                    TextButton({inspect("disk","graph",path)}){ Text("依赖") }
                                }
                            }
                            if(media.isEmpty()) item {Text("尚未挂载磁盘或安装镜像")}
                        }
                        2 -> item {
                            key(live,revision){
                                Connections(reload,machines){ id->
                                    if(VMRuntime.find(id)?.busy==true) inspect("stats",id)
                                    else context.startActivity(android.content.Intent(context,MainActivity::class.java)
                                        .putExtra("destination",Destination.Gzvm.name).putExtra("profile",id).putExtra("section","网络"))
                                }
                            }
                        }
                        3 -> {
                            items(VMRuntime.workers.filter {it.busy}) { w ->
                                val id=w.currentLaunch?.profileId ?: return@items
                                Line(machines.find { it.first.id==id }?.second?.name ?: id,"PID "+w.pid,{inspect("stats",id)}){
                                    TextButton({inspect("diagnose",id)}){Text("诊断")}
                                }
                            }
                            item {
                                Panel { Entry(R.drawable.controls,"后台任务","查看进度和执行结果"){inspect("tasks","list")} }
                                Text("运行日志",Modifier.padding(top=22.dp),style=MaterialTheme.typography.titleLarge)
                                key(reload,live){ History(machines.associate {it.first.id to it.second?.name}) { args ->
                                    if(args[1]=="delete") confirm="删除这份运行日志？" to {inspect(*args)} else inspect(*args)
                                } }
                            }
                        }
                        4 -> item {
                            val module by produceState("读取中…",reload,live){
                                value=withContext(Dispatchers.IO){runCatching {tool("module","status")}.getOrElse {it.toString()} }
                            }
                            Caption("系统")
                            Panel {
                                Entry(R.drawable.pulse,"运行环境",backends.joinToString().uppercase()+"    ·    $live / 2 实例"){inspect("status")}
                                Entry(R.drawable.terminal,"命令行","ALS CLI  ·  用法与参数"){run{context.noBackupFilesDir.path+"/gzvm/als\n"+tool("help")}}
                            }
                            if(gz) Driver(module,!active,{result=module},{k->
                                confirm="切换加载策略可能需要重启手机，继续？" to {inspect("module",k)}
                            }){path->inspect("module","import",path)}
                            if(gz && "gunyah" in backends) TextButton(onQemuGunyah){Text("Gunyah")}
                        }
                    }
                }
            }
        }
    }
    if(creating) AlertDialog({creating=false},title={Text("选择启动来源")},text={
        Column {
            listOf("已有磁盘","安装镜像","Linux 内核","空白虚拟机").forEach { t->Line(t,click={new(t)}){Icon(painterResource(R.drawable.arrow_forward),null)} }
            ImagePicker(json=true){new("json:"+it)}
        }
    },confirmButton={TextButton({creating=false}){Text("取消")}})
    confirm?.let { (title,f)->AlertDialog({confirm=null},title={Text(title)},confirmButton={TextButton({confirm=null;f()}){Text("确认")}},dismissButton={TextButton({confirm=null}){Text("取消")}}) }
    if(result.isNotEmpty()) AlertDialog({result=""},title={Text("操作详情")},text={
        val summary=remember(result){ describeResult(result) }
        var raw by remember(result){mutableStateOf(false)}
        Column {
            if(summary!=null) TextButton({raw=!raw}){Text(if(raw)"返回摘要" else "查看原始数据")}
            SelectionContainer { Text(if(raw || summary==null) result else summary,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodyMedium) }
        }
    },confirmButton={TextButton({result=""}){Text("关闭")}})
}

internal fun QemuGzvmConfig.media()=((if(disk) diskPaths else emptyList())+(if(cdrom) isoPaths else emptyList())).filter(String::isNotBlank)

@Composable
private fun History(names:Map<String,String?>,exec:(Array<String>)->Unit){
    data class Record(val file:java.io.File,val pinned:Boolean,val owner:String?,val time:Long,val size:Long)
    val logs by produceState<List<Record>>(emptyList()){
        value=withContext(Dispatchers.IO){
            ALSApplication.instance.filesDir.resolve("runs").listFiles().orEmpty().filter{it.extension=="log"}.map{f->
                val id=f.nameWithoutExtension
                Record(f,f.resolveSibling("$id.pin").exists(),runCatching{f.resolveSibling("$id.owner").readText().trim()}.getOrNull(),f.lastModified(),f.length())
            }.sortedWith(compareByDescending<Record>{it.pinned}.thenByDescending{it.time})
        }
    }
    var selected by rememberSaveable {mutableStateOf("")}
    val record=logs.find{it.file.nameWithoutExtension==selected}
    if(record!=null){
        var filter by rememberSaveable {mutableStateOf("")}
        var version by remember {mutableIntStateOf(0)}
        val body by produceState("读取中…",selected,version){
            value=withContext(Dispatchers.IO){
                runCatching{java.io.RandomAccessFile(record.file,"r").use{f->
                    val size=f.length().coerceAtMost(131072).toInt()
                    val offset=f.length()-size
                    f.seek(offset)
                    (if(offset>0)"仅显示末尾 128 KiB\n" else "")+ByteArray(size).also{f.readFully(it)}.decodeToString()
                }}.getOrElse{it.toString()}
            }
        }
        androidx.compose.ui.window.Dialog({selected=""},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
            ALSScaffold(names[record.owner] ?: "运行日志",selected.take(8),{selected=""},actions={
                TextButton({exec(arrayOf("diagnose","history",selected));selected=""}){Text("诊断")}
                IconButton({version++}){Icon(painterResource(R.drawable.refresh_vm),"刷新")}
            }){pad->
                Column(Modifier.padding(pad).padding(horizontal=16.dp).fillMaxSize()){
                    ALSTextField("筛选日志行",filter){filter=it}
                    val lines=remember(body,filter){body.lines().filter{it.contains(filter,true)}}
                    SelectionContainer {
                        LazyColumn { items(lines){line->
                            Text(line,Modifier.padding(vertical=5.dp),fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace,
                                style=MaterialTheme.typography.bodySmall,color=if(" E/" in line)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        } }
                    }
                }
            }
        }
    }
    if(logs.isEmpty()) Text("暂无记录")
    logs.forEach { (file,pinned,owner,time,size)->
        val id=file.nameWithoutExtension
        var menu by remember(id) {mutableStateOf(false)}
        val stamp=android.text.format.DateFormat.format("MM-dd  HH:mm:ss",time)
        Line((if(pinned)"★ " else "")+(names[owner] ?: "历史实例 · "+id.take(6)),"$stamp    ·    "+android.text.format.Formatter.formatShortFileSize(LocalContext.current,size),{selected=id}){
            Box {
                IconButton({menu=true}){Icon(painterResource(R.drawable.more_vm),"日志操作")}
                DropdownMenu(menu,{menu=false}){
                    listOf("保存" to "save", (if(pinned) "取消置顶" else "置顶") to (if(pinned) "unpin" else "pin"),"删除" to "delete").forEach{ (label,k)->
                        DropdownMenuItem({Text(label)},{
                            menu=false
                            exec(if(k=="save") arrayOf("logs",k,id,"$alsDir/backups/$id.log") else arrayOf("logs",k,id))
                        })
                    }
                }
            }
        }
    }
}

private fun describeResult(text:String):String? {
    if(text.startsWith("[")){
        val rows=runCatching {org.json.JSONArray(text)}.getOrNull() ?: return null
        if(rows.length()==0) return "暂无记录"
        if(rows.optJSONObject(0)?.has("mode")!=true) return null
        return buildString {
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                appendLine(row.optString("mode").uppercase())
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
            "实例 "+(vm.optInt("slot")+1)+"    PID "+vm.optInt("pid")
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
        if(obj.optInt("pid")>0) appendLine("PID   "+obj.optInt("pid"))
        if(obj.has("rssPages")){
            appendLine("常驻内存   "+obj.optLong("rssPages")*obj.optLong("pageBytes")/1048576+" MiB")
            appendLine("累计 CPU 时间   "+obj.optLong("cpuTicks")/obj.optLong("ticksPerSecond").coerceAtLeast(1)+" 秒")
        }
        obj.optJSONArray("ports")?.let { ports->
            for(i in 0 until ports.length()){
                val port=ports.getJSONObject(i)
                appendLine()
                appendLine(port.optString("tap")+"   ·   "+port.optString("mode").uppercase())
                appendLine("接收 "+port.optLong("rx_bytes")/1024+" KiB   发送 "+port.optLong("tx_bytes")/1024+" KiB")
            }
        }
    }.trim()
}

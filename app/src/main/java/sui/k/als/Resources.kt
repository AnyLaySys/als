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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.*
import sui.k.als.qemu.gzvm.*
import sui.k.als.qemu.vm.*
import sui.k.als.ui.*
import java.io.File

private val modes=listOf("nat","host","isolated")
private fun networkHint(mode:String)=when(mode){
    "nat"->"通过手机上网"
    "host"->"仅与手机通信"
    else->"不连接手机或外网"
}
private fun defaults()=modes.map{NetLink(it,networkName(it),it)}
private fun icon(mode:String)=when(mode){"nat"->R.drawable.globe_vm;"host"->R.drawable.topology;else->R.drawable.lock_vm}
private fun QemuGzvmConfig.link(mode:String)=links[mode] ?: defaults().first{it.mode==mode}

@Composable
internal fun NetworkFields(cfg:QemuGzvmConfig,change:(QemuGzvmConfig)->Unit,ports:String,setPorts:(String)->Unit){
    val library=remember{savedLinks()}
    var picking by rememberSaveable{mutableStateOf("")}
    val choices=(library+defaults()+cfg.links.values).distinctBy{it.id}
    cfg.networks.forEachIndexed{i,k->
        val net=choices.first{it.id==cfg.link(k).id}
        Entry(icon(k),"网卡 "+(i+1)+"   /   "+net.name,networkHint(k)+" · "+net.mtu+" 字节"){picking=k}
        if(cfg.networks.size>1)Row{
            if(i>0)TextButton({change(cfg.copy(networks=listOf(k)+(cfg.networks-k)))},enabled=ports.isBlank()){Text("设为首卡")}
            TextButton({change(cfg.copy(networks=cfg.networks-k,links=cfg.links-k))},enabled=k!="nat" || ports.isBlank()){Text("移除")}
        }
    }
    if(cfg.networks.size<3)Action("＋ 添加网卡"){picking="+"}
    if(picking!=""){
        androidx.compose.ui.window.Dialog({picking=""}){
        Surface(shape=RoundedCornerShape(24.dp)){
        Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp)){
        Text("选择网络",fontSize=20.sp,fontWeight=FontWeight.Bold)
        Caption("每种连接方式可用一张网卡")
        choices.filter{(it.mode==picking || it.mode !in cfg.networks) && (picking!="nat" || ports.isBlank() || it.mode=="nat")}.forEach{net->
            Entry(icon(net.mode),net.name,networkName(net.mode)+"    ·    "+net.mtu+" 字节"){
                val next=if(picking=="+")cfg.networks+net.mode else cfg.networks.map{if(it==picking)net.mode else it}
                val map=cfg.links-picking
                change(cfg.copy(networks=next,links=if(net.id in modes) map else map+(net.mode to net)))
                picking=""
            }
        }
        TextButton({picking=""}){Text("取消")}
        }}}
    }
    if(cfg.networks.first()=="nat"){
        val context = LocalContext.current
        val rows = if(ports.isBlank()) emptyList() else ports.split(",").filter { it.isNotBlank() }
        val sshEntry = rows.firstOrNull { it.substringAfter(":", "").trim() == "22" }
        val sshHostPort = sshEntry?.substringBefore(":")?.trim()?.takeIf { it.isNotEmpty() }
        Caption("SSH 远程访问")
        ALSSwitchRow(
            "快捷 SSH 端口转发",
            if (sshHostPort != null) "已映射 127.0.0.1:$sshHostPort → 客户机 :22" else "自动转发本机 2222 → 客户机 22（需客户机启用 sshd）",
            checked = sshEntry != null
        ) { enable ->
            if (enable) {
                val used = rows.mapNotNull { it.substringBefore(":").trim().toIntOrNull() }.toSet()
                val freePort = (2222..2299).firstOrNull { it !in used } ?: 2222
                setPorts((rows + "$freePort:22").joinToString(","))
            } else {
                setPorts(rows.filterNot { it.substringAfter(":", "").trim() == "22" }.joinToString(","))
            }
        }
        val sshDirect = "ssh ubuntu@100.99.99.10"
        val sshFwd = sshHostPort?.let { "ssh -p $it ubuntu@127.0.0.1" }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("本机直连：$sshDirect", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sshFwd != null) {
                    Text("转发地址：$sshFwd", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            TextButton({
                val cmd = sshFwd ?: sshDirect
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("SSH", cmd))
                android.widget.Toast.makeText(context, "已复制：$cmd", android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("复制") }
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Caption("端口转发 · 本机 → 虚拟机（TCP）")
        rows.forEachIndexed{i,pair->
            val h=pair.substringBefore(":")
            val g=pair.substringAfter(":","")
            fun update(v:String){setPorts(rows.toMutableList().apply{set(i,v)}.joinToString(","))}
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                ALSTextField("本机",h,Modifier.weight(1f),numeric=true){update("$it:$g")}
                Text("→")
                ALSTextField("客户机",g,Modifier.weight(1f),numeric=true){update("$h:$it")}
                IconButton({setPorts(rows.filterIndexed{j,_->i!=j}.joinToString(","))}){Icon(painterResource(R.drawable.delete),"删除转发")}
            }
        }
        TextButton({setPorts((rows+":").joinToString(","))}){Text("＋ 添加端口转发")}
    }else Caption("首卡选择 NAT 可启用 SSH 与 TCP 端口转发")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Networks(profiles:List<Pair<GzvmProfile,QemuGzvmConfig?>>,edit:(String)->Unit){
    var expanded by rememberSaveable{mutableStateOf("")}
    var links by remember{mutableStateOf(savedLinks())}
    val used=profiles.flatMap{it.second?.links?.values.orEmpty()}
    val all=(links+defaults()+used).distinctBy{it.id}
    var selected by rememberSaveable{mutableStateOf("")}
    val net=all.find{it.id==selected}
    if(selected!=""){
        val ime=WindowInsets.isImeVisible
        BackHandler(!ime){selected=""}
        var name by rememberSaveable{mutableStateOf(net?.name.orEmpty())}
        var mode by rememberSaveable{mutableStateOf(net?.mode ?: "nat")}
        var mtu by rememberSaveable{mutableStateOf(net?.mtu?.toString() ?: "1500")}
        Panel{
            Head(if(net==null)"新建网络" else "编辑网络",if(net==null)"" else "下次启动时生效"){Action("返回"){selected=""}}
            if(net==null)Strip(listOf("共享上网","仅主机","隔离"),modes.indexOf(mode)){mode=modes[it]}
            ALSTextField("网络名称",name){name=it}
            ALSTextField("最大传输单元（MTU）",mtu,numeric=true,supporting="1280–1500 字节，通常保留 1500"){mtu=it}
            Caption(when(mode){"nat"->"自动跟随手机上行，支持本机 TCP 转发";"host"->"仅连接手机，无默认网关";else->"无 DHCP，不连接宿主或外网"})
            val valid=name.isNotBlank() && all.none{it.id!=selected && it.name==name.trim()} && (mtu.toIntOrNull() ?: 0) in 1280..1500
            if(name.isNotBlank() && !valid)Text("请检查重名或 MTU 范围",color=MaterialTheme.colorScheme.error)
            Row(verticalAlignment=Alignment.CenterVertically){
                TextButton({selected=""}){Text("取消")}
                if(net!=null && used.none{it.id==net.id})TextButton({saveLink(net,true);links=savedLinks();selected="";expanded=""}){Text("移除网络")}
                Spacer(Modifier.weight(1f))
                if(valid)Action("保存"){saveLink(NetLink(net?.id ?: java.util.UUID.randomUUID().toString(),name.trim(),mode,mtu.toInt()));links=savedLinks();selected=""}
            }
        }
        return
    }
    if(expanded.isEmpty())Head("网络",""){Action("＋ 新建"){selected="+"}}
    else {
        BackHandler{expanded=""}
        Head("网络详情","连接与转发"){Action("返回"){expanded=""}}
    }
    val runtime=VMRuntime.workers.filter{it.busy}.mapNotNull{w->w.currentLaunch?.takeIf{it.backend==VMBackend.Gzvm}?.let{it.profileId to (w.slot to parseQemuGzvmConfigJson(it.configuration))}}.toMap()
    all.forEach{link->
        val k=link.mode
        val devices=profiles.filter{(p,c)->
            val conf=runtime[p.id]?.second ?: c
            conf?.network==true && k in conf.networks && conf.link(k).id==link.id
        }
        if(expanded.isEmpty()){
            if(link==all.first()) Caption(if(link.id in modes)"内置网络" else "我的网络")
            else if(link.id==modes.first())Caption("内置网络")
            Panel{
                val online=devices.count{it.first.id in runtime}
                Entry(icon(k),link.name,if(link.id in modes)networkHint(k) else networkName(k)){expanded=link.id}
                if(devices.isNotEmpty())Row(Modifier.fillMaxWidth().clickable{expanded=link.id}.padding(bottom=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(devices.joinToString("、"){it.second?.name.orEmpty()},Modifier.weight(1f),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,fontSize=13.sp)
                    Text(if(online>0)"$online 台在线" else "全部离线",fontSize=13.sp,color=if(online>0)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if(expanded==link.id) Panel{
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp),modifier=Modifier.padding(vertical=10.dp)){
                Glyph(icon(k))
                Column(Modifier.weight(1f)){
                    Text(link.name,fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text((if(link.id in modes)"" else networkName(k)+"  ·  ")+"最大包长 "+link.mtu+" 字节"+"  ·  "+devices.size+" 台",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(link.id !in modes)TextButton({selected=link.id}){Text("编辑")} else Text("内置",fontSize=12.sp)
            }
            Caption(networkHint(k))
            HorizontalDivider()
            Caption("连接设备")
            if(devices.isEmpty())Caption("在虚拟机配置中选择「网络」，点击网卡并选择此网络。")
            devices.forEach{(p,c)->
                val live=runtime[p.id]
                val conf=live?.second ?: c!!
                val i=live?.let{VMNetwork.index(it.first,k)}
                val detail=if(i==null) "已关机 · 网卡 "+(conf.networks.indexOf(k)+1) else  "已连接 · "+if(k=="isolated")"无子网" else "100.99."+ (99+i)+".10 (/24)"
                val ctx = LocalContext.current
                Row(verticalAlignment=Alignment.CenterVertically){
                    val tint=if(live==null)MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
                    Canvas(Modifier.width(34.dp).height(60.dp)){
                        val x=16.dp.toPx()
                        drawLine(tint,androidx.compose.ui.geometry.Offset(x,0f),androidx.compose.ui.geometry.Offset(x,center.y),2.dp.toPx())
                        drawLine(tint,androidx.compose.ui.geometry.Offset(x,center.y),androidx.compose.ui.geometry.Offset(size.width,center.y),2.dp.toPx())
                        drawCircle(tint,4.dp.toPx(),androidx.compose.ui.geometry.Offset(x,center.y))
                    }
                    Box(Modifier.weight(1f).padding(start=8.dp)){Line(conf.name,detail,{edit(p.id)}){
                        if (i != null && k != "isolated") {
                            val sshCmd = conf.tcpForwards.entries.firstOrNull { it.value == 22 }
                                ?.let { "ssh -p ${it.key} ubuntu@127.0.0.1" }
                                ?: "ssh ubuntu@100.99.${99 + i}.10"
                            TextButton({
                                ctx.getSystemService(android.content.ClipboardManager::class.java)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("SSH", sshCmd))
                                android.widget.Toast.makeText(ctx, "已复制：$sshCmd", android.widget.Toast.LENGTH_SHORT).show()
                            }) { Text("SSH") }
                        }
                        Icon(painterResource(R.drawable.next_vm),null)
                    }}
                }
                if(k=="nat" && conf.networks.first()==k)conf.tcpForwards.forEach{(h,g)->Caption("端口转发   手机 $h   →   虚拟机 $g" + if(g==22)"（SSH）" else "")}
            }
        }
    }
}

@Composable
internal fun catalog(iso:Boolean,revision:Int=0):List<String>{
    val dir=if(iso)"$alsDir/iso" else images
    val paths by produceState(emptyList<String>(),dir,revision){
        value=withContext(Dispatchers.IO){runCatching{rootRead("find $dir -maxdepth 1 -type f -print0").split('\u0000').filter{it.isNotBlank() && !it.contains('\n')}.sorted()}.getOrDefault(emptyList())}
    }
    val refs=remember(iso,revision){ALSApplication.instance.getSharedPreferences("media",0).getStringSet(if(iso)"iso" else "disk",emptySet()).orEmpty()}
    return (paths+refs).distinct()
}
@Composable
internal fun DiskShelf(profiles:List<Pair<GzvmProfile,QemuGzvmConfig?>>,active:Boolean,tools:(String)->Unit){
    var tab by rememberSaveable{mutableIntStateOf(0)}
    var selected by rememberSaveable{mutableStateOf("")}
    val iso=tab==1
    var revision by remember{mutableIntStateOf(0)}
    val kind=if(iso)"iso" else "disk"
    val local=catalog(iso,revision)
    val scope=rememberCoroutineScope()
    var feedback by remember(tab){mutableStateOf("")}
    var pathInput by rememberSaveable(tab){mutableStateOf("")}
    var adding by rememberSaveable(tab){mutableStateOf(false)}
    val refs=remember(iso,revision){ALSApplication.instance.getSharedPreferences("media",0).getStringSet(kind,emptySet()).orEmpty()}
    fun register(op:String,path:String){
        scope.launch{
            runCatching{withContext(Dispatchers.IO){tool("media",op,kind,path)}}.onSuccess{
                revision++;adding=false;selected="";pathInput="";feedback=if(op=="add")"已加入资源库" else "已移除引用，原文件和虚拟机配置保持不变"
            }.onFailure{feedback=it.message.orEmpty()}
        }
    }
    val owners=profiles.flatMap{(_,c)->if(c==null)emptyList() else (if(iso)c.isoPaths else c.diskPaths).filter{it.isNotBlank()}.map{it to c.name}}.groupBy({it.first},{it.second})
    val paths=(local+owners.keys).distinct()
    val sizes by produceState(emptyMap<String,Long>(),paths){
        value=withContext(Dispatchers.IO){paths.mapNotNull{path->runCatching{path to rootRead("stat -c %b "+quote(path)).trim().toLong()*512}.getOrNull()}.toMap()}
    }
    if(!active && !iso && selected.isEmpty())PendingDisks(owners){revision++}
    if(selected.isNotEmpty()){
        BackHandler{selected=""}
        Head("介质详情",File(selected).name){Action("返回"){selected=""}}
        Panel{
            SelectionContainer{Caption(selected)}
            Caption("引用   ·   "+(owners[selected]?.joinToString() ?: "无"))
            Caption("实际占用   ·   "+(sizes[selected]?.let(::bytes) ?: "未采集"))
            if(selected in refs)TextButton({register("remove",selected)}){Text("移除资源库引用")}
            if(selected !in local)TextButton({register("add",selected)}){Text("加入资源库")}
            if(feedback.isNotBlank())Caption(feedback)
            if(!active && !iso)Action("转换或创建差分盘"){tools(selected)}
        }
        if(active){Caption("所有实例关机后可检查磁盘链");return}
        var page by remember(selected){mutableIntStateOf(0)}
        var version by remember(selected){mutableIntStateOf(0)}
        if(!iso)Strip(listOf("详情","快照","依赖树"),page){page=it}
        if(page==2){DependencyTree(selected,paths,owners){selected=it};return}
        val chain by produceState("",selected,version){
            value=withContext(Dispatchers.IO){runCatching{tool("disk","info",selected)}.getOrElse{it.toString()}}
        }
        if(chain.isEmpty())SlowProgress()
        else if(page==1 && chain.startsWith("["))Snapshots(selected,JSONArray(chain).getJSONObject(0)){version++;revision++}
        else if(chain.startsWith("["))JSONArray(chain).rows().forEachIndexed{i,node->
            Panel{
                Caption(if(i==0)"当前文件" else "↳  上级 $i")
                Text(File(node.getString("filename")).name,fontWeight=FontWeight.Bold)
                Text(diskSummary(node),style=MaterialTheme.typography.bodyMedium)
            }
        }else Text(chain)
        if(!iso && page==0 && chain.startsWith("["))OfflineDisk(selected,JSONArray(chain))
        return
    }
    Head("磁盘","资源库与外部引用"){if(!active)Action("＋ 新建"){tools("")}}
    Strip(listOf("虚拟磁盘","ISO 介质"),tab){tab=it}
    TextButton({adding=!adding}){Text(if(adding)"取消" else "＋ 引用已有文件")}
    if(adding)Panel{
        ALSTextField("外部路径",pathInput,path=true,trailing={ImagePicker(iso,pathInput){pathInput=it}}){pathInput=it}
        Caption("保留原位置。移除引用不会删除文件。")
        TextButton({register("add",pathInput)},enabled=pathInput.startsWith("/")){Text("加入资源库")}
    }
    if(feedback.isNotBlank())Caption(feedback)
    Caption(paths.size.toString()+" 个文件    /    实际占用 "+bytes(sizes.values.sum())+if(sizes.size<paths.size)"  ·  部分未采集" else "")
    if(paths.isEmpty())Blank(R.drawable.disc_vm,"暂无介质",if(iso)"将 ISO 放入 $alsDir/iso" else "创建磁盘后可在硬件设置中引用")
    paths.forEach{path->
        Panel{
            Entry(if(iso)R.drawable.disc_vm else R.drawable.storage,File(path).name,
                (if(path in local && path !in refs)"资源库" else "外部引用")+"    ·    "+(sizes[path]?.let(::bytes) ?: "未采集")){selected=path}
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            Caption(owners[path]?.joinToString("   /   ") ?: "未引用")
        }
    }
}

@Composable
private fun DependencyTree(selected:String,paths:List<String>,owners:Map<String,List<String>>,open:(String)->Unit){
    val graph by produceState("",paths,selected){
        value=withContext(Dispatchers.IO){runCatching{tool("disk","graph",*(paths+selected).distinct().toTypedArray())}.getOrElse{it.toString()}}
    }
    Caption("资源库与已挂载路径   ·   从底盘到差分盘")
    if(graph.isEmpty()){SlowProgress();return}
    if(!graph.startsWith("{")){Text(graph);return}
    val data=JSONObject(graph)
    val all=data.getJSONObject("nodes")
    val nodes=all.keys().asSequence().map{all.getJSONObject(it)}.associateBy{it.getString("path")}
    val ordered=mutableListOf<Pair<String,Int>>()
    fun visit(path:String,depth:Int){
        ordered.add(path to depth)
        val children=nodes.getValue(path).getJSONArray("children")
        for(i in 0 until children.length())visit(children.getString(i),depth+1)
    }
    nodes.filterValues{!it.has("parent")}.keys.forEach{visit(it,0)}
    ordered.forEach{(path,depth)->
        Box(Modifier.padding(start=(depth.coerceAtMost(5)*12).dp)){
            Panel{
                Line((if(depth>0)"↳ " else "")+File(path).name, nodes.getValue(path).getString("format")+" · "+(owners[path]?.joinToString() ?: "未直接引用"),{open(path)})
                Caption((if(path==selected)"当前   " else "")+path)
            }
        }
    }
    val errors=data.getJSONObject("errors")
    errors.keys().forEach{Caption(it+" · "+errors.getString(it))}
}

@Composable
private fun Snapshots(path:String,head:JSONObject,refresh:()->Unit){
    if(head.getString("format")!="qcow2"){Caption("内部快照需要 QCOW2，可先转换或创建差分盘");return}
    var name by remember{mutableStateOf("")}
    var remove by remember{mutableStateOf("")}
    var message by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun runOp(op:String,key:String){
        busy=true
        scope.launch{
            message=withContext(Dispatchers.IO){runCatching{
                if(op=="extract")tool("tasks","submit","disk",op,path,key,"$images/recovered-${System.currentTimeMillis()}.qcow2").let{"已提交恢复任务"}
                else {tool("disk",op,path,key);"已完成"}
            }.getOrElse{it.message.orEmpty()}}
            busy=false
            refresh()
        }
    }
    Panel{
        Caption("关机磁盘快照   ·   不保存内存和 CPU 状态")
        ALSTextField("快照名称",name){name=it}
        TextButton({runOp("snapshot",name)},enabled=!busy&&name.isNotBlank()){Text("创建快照")}
        if(busy)SlowProgress()
        if(message.isNotEmpty())Caption(message)
    }
    val entries=head.optJSONArray("snapshots")?.rows().orEmpty()
    if(entries.isEmpty())Caption("尚无快照")
    entries.reversed().forEach{entry->
        val key=entry.getString("name")
        Panel{
            Text(key,fontWeight=FontWeight.Bold)
            Caption(java.util.Date(entry.optLong("date-sec")*1000).toString())
            Row{
                TextButton({runOp("extract",key)},enabled=!busy){Text("恢复到新盘")}
                TextButton({remove=key},enabled=!busy){Text("删除")}
            }
        }
    }
    if(remove.isNotEmpty())AlertDialog({remove=""},title={Text("删除快照 $remove？")},text={Text("无法撤销。当前磁盘内容保持不变。")},confirmButton={TextButton({runOp("drop-snapshot",remove);remove=""}){Text("删除")}},dismissButton={TextButton({remove=""}){Text("取消")}})
}

@Composable
internal fun RestoreDialog(close:()->Unit,restore:(String)->Unit){
    var path by rememberSaveable{mutableStateOf("")}
    val backups by produceState(emptyList<Pair<String,String>>()){
        value=withContext(Dispatchers.IO){
            rootRead("find $alsDir/backups -mindepth 2 -maxdepth 2 -name manifest.json -type f").lines().filter{it.startsWith("/")}.mapNotNull{
                runCatching{
                    val data=JSONObject(rootRead("cat "+quote(it)))
                    val config=data.getJSONObject("config")
                    File(it).parent.orEmpty() to (config.getString("name")+" · "+data.getJSONArray("media").length()+" 个介质")
                }.getOrNull()
            }
        }
    }
    AlertDialog(close,title={Text("从备份恢复副本")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            Caption("仅恢复可信备份。校验文件后新建虚拟机，磁盘副本放入 images，不覆盖原机。进度见监控 › 任务。")
            backups.forEach{(dir,title)->Line(title,File(dir).name,{path=dir})}
            ALSTextField("包含 manifest.json 的目录",path,path=true){path=it}
        }
    },confirmButton={TextButton({restore(path.trim())},enabled=path.startsWith("/")){Text("恢复副本")}},dismissButton={TextButton(close){Text("取消")}})
}

@Composable
private fun OfflineDisk(path:String,chain:JSONArray){
    val scope=rememberCoroutineScope()
    val fmt=chain.getJSONObject(0).getString("format")
    val actions=buildList{
        add("空间分布" to "map")
        if(fmt in listOf("qcow2","qcow","vdi","vmdk","vhdx","qed"))add("一致性检查" to "check")
        if(fmt in listOf("raw","qcow2","qcow","vdi","vmdk","vhdx","qed","vpc","parallels"))add("完整克隆" to "clone")
        add("合并为独立盘" to "flatten")
        add("扩容副本" to "grow")
        if(chain.length()>1)add("从父盘重置为新分支" to "branch")
    }
    var op by remember(path){mutableStateOf(actions.first().first)}
    var name by remember(path){mutableStateOf("")}
    var size by remember{mutableStateOf("")}
    var result by remember(path,op){mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val code=actions.first{it.first==op}.second
    val source=if(code=="branch")chain.getJSONObject(1).getString("filename") else path
    val target="$images/$name."+(if(code=="clone")fmt else "qcow2")
    val copy=code!="map" && code!="check"
    Panel{
        ALSChoiceField("离线操作",op,actions.map{it.first}){op=it}
        if(copy){
            ALSTextField("新文件名",name){name=it}
            if(code=="grow")ALSTextField("目标容量 MiB",size,numeric=true){size=it}
            Caption("$source → $target")
            Caption("保留源盘与其他分支。进度见监控 › 任务。")
        }
        TextButton({
            busy=true
            scope.launch{
                result=withContext(Dispatchers.IO){runCatching{
                    if(copy){
                        val more=if(code=="grow")arrayOf(Math.multiplyExact(size.toLong(),1048576L).toString()) else emptyArray()
                        tool("tasks","submit","disk",code,source,target,*more)
                        "已提交任务，可在监控中查看进度"
                    }else if(code=="map"){
                        val rows=JSONArray(tool("disk","map",source)).rows()
                        "共 ${rows.size} 个区段，数据 "+bytes(rows.filter{it.optBoolean("data")}.sumOf{it.getLong("length")})+
                            rows.take(32).joinToString(""){"\n"+bytes(it.getLong("start"))+"  + "+bytes(it.getLong("length"))+" · "+if(it.optBoolean("data"))"数据" else "空白"}
                    }else "检查通过 · "+JSONObject(tool("disk","check",source)).optInt("check-errors")+" 个错误"
                }.getOrElse{it.message.orEmpty()}}
                busy=false
            }
        },enabled=!busy && (!copy || name.isNotBlank() && '/' !in name && '\n' !in name)){Text(if(copy)"创建副本" else "开始分析")}
        if(result.isNotBlank())SelectionContainer{Caption(result)}
    }
}

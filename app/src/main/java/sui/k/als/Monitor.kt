package sui.k.als

import androidx.activity.compose.BackHandler
import androidx.lifecycle.repeatOnLifecycle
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

internal fun stamp(t:Long,pattern:String="MM/dd  HH:mm:ss")=android.text.format.DateFormat.format(pattern,t).toString()
internal fun bytes(n:Long):String = when {
    n>=1073741824 -> "%.1f GiB".format(n/1073741824.0)
    n>=1048576 -> "%.1f MiB".format(n/1048576.0)
    n>=1024 -> "%.1f KiB".format(n/1024.0)
    else -> "$n B"
}
internal fun JSONArray.rows()=List(length()){getJSONObject(it)}

@Composable
internal fun Strip(names:List<String>,index:Int,change:(Int)->Unit){
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(bottom=14.dp).background(colors.surfaceContainerLow,RoundedCornerShape(15.dp)).padding(4.dp)){
        names.forEachIndexed{i,label->
            val on=index==i
            Box(Modifier.weight(1f).background(if(on)colors.primaryContainer else Color.Transparent,RoundedCornerShape(11.dp))
                .clickable{change(i)}.heightIn(min=40.dp),contentAlignment=Alignment.Center){
                Text(label,fontWeight=FontWeight.SemiBold,fontSize=14.sp,color=if(on)colors.onPrimaryContainer else colors.onSurfaceVariant)
            }
        }
    }
}
@Composable
internal fun Head(title:String,note:String,action:@Composable ()->Unit={}){
    Row(Modifier.fillMaxWidth().padding(bottom=18.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            Text(title,style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
            if(note.isNotBlank())Text(note,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }
}
@Composable
internal fun Action(label:String,go:()->Unit){
    val c=MaterialTheme.colorScheme
    Text(label,Modifier.background(c.primaryContainer,RoundedCornerShape(12.dp)).clickable(onClick=go).padding(14.dp,11.dp),
        fontWeight=FontWeight.SemiBold,fontSize=14.sp,color=c.onPrimaryContainer)
}
@Composable
internal fun Blank(icon:Int,title:String,note:String){
    Column(Modifier.fillMaxWidth().padding(vertical=48.dp),horizontalAlignment=Alignment.CenterHorizontally){
        Glyph(icon)
        Text(title,Modifier.padding(top=14.dp),fontWeight=FontWeight.Bold)
        Caption(note)
    }
}

private data class Reading(val time:Long,val cpu:Long,val total:Long,val memory:Long,val limit:Long,val uptime:Long,val sent:Long,val received:Long)
private data class Point(val cpu:Float?,val rss:Long,val uptime:Long,val sent:Long?,val received:Long?)
private class Sampler:java.io.Closeable {
    private val process=ProcessBuilder(su,"-c","exec sh 2>/dev/null").start()
    private val input=process.inputStream.bufferedReader()
    private val output=process.outputStream.bufferedWriter()
    override fun close(){process.destroy();output.close();input.close()}
    fun sample(pid:Int,taps:List<String>):Reading {
    val script=if(pid==0) "head -1 /proc/stat; head -3 /proc/meminfo" else
        "cat /proc/$pid/stat"+taps.joinToString(""){"; cat /sys/class/net/$it/statistics/rx_bytes /sys/class/net/$it/statistics/tx_bytes"}
    output.write("$script; echo END\n")
    output.flush()
    val lines=buildList<String>{
        while(true){
            val line=input.readLine() ?: error("采样进程已退出")
            if(line=="END")break
            add(line)
        }
    }
    val now=android.os.SystemClock.elapsedRealtime()
    if(pid==0){
        val ticks=lines.first().trim().split(Regex(" +")).drop(1).take(8).map{it.toLong()}
        fun kib(i:Int)=lines[i].filter(Char::isDigit).toLong()*1024
        return Reading(now,ticks.sum()-ticks[3]-ticks[4],ticks.sum(),kib(1)-kib(3),kib(1),now,
            android.net.TrafficStats.getTotalTxBytes(),android.net.TrafficStats.getTotalRxBytes())
    }
    val f=lines.first().substringAfterLast(") ").split(' ')
    val counters=lines.drop(1).map{it.toLong()}.chunked(2)
    check(counters.size==taps.size)
    return Reading(now,f[11].toLong()+f[12].toLong(),0,f[21].toLong()*android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE),0,
        now-f[19].toLong()*1000/android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK),
        counters.sumOf{it[0]},counters.sumOf{it[1]})
    }
}

@Composable
private fun Plot(label:String,value:String,values:List<Float>,tint:Color,minimum:Float=1f){
    val c=MaterialTheme.colorScheme
    Column(Modifier.padding(vertical=10.dp)){
        Text(label,color=c.onSurfaceVariant,fontSize=13.sp)
        Text(value,fontSize=18.sp,fontWeight=FontWeight.Bold,maxLines=1)
        Canvas(Modifier.fillMaxWidth().padding(top=10.dp).height(38.dp)){
            val h=size.height-4.dp.toPx()
            for(y in 0..2) drawLine(c.outlineVariant,androidx.compose.ui.geometry.Offset(0f,h*y/2),androidx.compose.ui.geometry.Offset(size.width,h*y/2))
            if(values.isEmpty())return@Canvas
            val max=maxOf(values.maxOrNull()?:0f,minimum)
            val path=androidx.compose.ui.graphics.Path()
            val step=(size.width-8.dp.toPx())/39
            val start=4.dp.toPx()+step*(40-values.size)
            var end=androidx.compose.ui.geometry.Offset.Zero
            values.forEachIndexed{i,v->
                end=androidx.compose.ui.geometry.Offset(start+step*i,h*(1-v/max)+2.dp.toPx())
                if(i==0)path.moveTo(end.x,end.y) else path.lineTo(end.x,end.y)
            }
            drawPath(path,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            path.lineTo(end.x,h);path.lineTo(start,h);path.close()
            drawPath(path,androidx.compose.ui.graphics.Brush.verticalGradient(listOf(tint.copy(alpha=.26f),Color.Transparent)))
            drawCircle(tint,3.dp.toPx(),end)
        }
    }
}

@Composable
private fun Performance(names:Map<String,String?>,target:String,select:(String)->Unit,exec:(Array<String>)->Unit){
    val workers=VMRuntime.workers.filter{it.busy && it.currentLaunch?.profileId!=null}
    val ids=workers.map{it.currentLaunch!!.profileId!!}+""
    val index=ids.indexOf(target).coerceAtLeast(0)
    val w=workers.getOrNull(index)
    val pid=w?.pid ?: 0
    val launch=w?.currentLaunch
    val taps=remember(launch){launch?.let{parseQemuGzvmConfigJson(it.configuration)}?.takeIf{it.network}?.networks.orEmpty().map{"tap"+VMNetwork.index(w!!.slot,it)}}
    val activity=LocalContext.current as androidx.activity.ComponentActivity
    var pause by rememberSaveable{mutableStateOf(false)}
    var points by remember(launch,pid){mutableStateOf(listOf<Point>())}
    var note by remember(launch,pid){mutableStateOf("")}
    LaunchedEffect(launch,pid,pause,w?.state){
        if(pause || w!=null && (pid<=0 || w.state!=VMRunState.Running))return@LaunchedEffect
        withContext(Dispatchers.IO){
        activity.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED){
        val sampler=runCatching{Sampler()}.getOrNull() ?: run {note="无法读取性能数据";return@repeatOnLifecycle}
        sampler.use{
        var prev:Reading?=null
        var next=android.os.SystemClock.elapsedRealtime()
        while(isActive){
            val r=runCatching{sampler.sample(pid,taps)}.getOrNull()
            val old=prev
            if(r==null){note="暂时无法读取"} else {
                val ms=(r.time-(old?.time?:0)).coerceAtLeast(1)
                val cpu=old?.let{100f*(r.cpu-it.cpu)/if(pid==0)(r.total-it.total).coerceAtLeast(1).toFloat() else (ms*android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK)/1000f).coerceAtLeast(1f)}
                fun rate(n:Long)=(1000*n.coerceAtLeast(0)/ms)
                points=(points+Point(cpu,r.memory,r.uptime,
                    old?.takeIf{it.sent>=0 && r.sent>=it.sent}?.let{rate(r.sent-it.sent)},
                    old?.takeIf{it.received>=0 && r.received>=it.received}?.let{rate(r.received-it.received)})).takeLast(40)
                note=stamp(System.currentTimeMillis(),"HH:mm:ss")+"   ·   "+if(pid==0)"物理内存 "+bytes(r.limit) else "进程号 $pid"
            }
            prev=r
            next+=1000
            val now=android.os.SystemClock.elapsedRealtime()
            if(next<now)next=now+1000
            delay(next-now)
        }
        }
        }
        }
    }
    val last=points.lastOrNull()
    Column(Modifier.verticalScroll(rememberScrollState())){
        if(workers.isNotEmpty())Strip(ids.map{if(it.isEmpty())"宿主机" else names[it] ?: it.take(6)},index){select(ids[it])}
        val c=MaterialTheme.colorScheme
        Panel {
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(if(w==null)"开机时长" else "已运行",fontSize=12.sp,color=c.onSurfaceVariant)
                    Text(last?.let{android.text.format.DateUtils.formatElapsedTime(it.uptime.coerceAtLeast(0)/1000)}?:"—",
                        fontSize=24.sp,fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Bold)
                }
                Action(if(pause)"继续" else "暂停"){pause=!pause}
            }
            Text(if(pause)"已暂停  ·  $note" else note,color=c.onSurfaceVariant,fontSize=12.sp)
            HorizontalDivider(Modifier.padding(top=10.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(14.dp)){
                Column(Modifier.weight(1f)){
                    Plot(if(w==null)"CPU 总占用" else "CPU · 单核 100%",last?.cpu?.let{"%.1f %%".format(it)} ?: "—",points.mapNotNull{it.cpu},c.primary,100f)
                }
                Column(Modifier.weight(1f)){
                    Plot(if(w==null)"已用内存" else "常驻内存",last?.let{bytes(it.rss)} ?: "—",points.map{it.rss.toFloat()},Color(0xff37ada1))
                }
            }
        }
        if(w==null || taps.isNotEmpty())Panel{
            Text(if(w==null)"网络流量" else "客户机流量 · "+taps.joinToString(" + "),fontSize=13.sp,fontWeight=FontWeight.Bold)
            Row(horizontalArrangement=Arrangement.spacedBy(14.dp)){
                Column(Modifier.weight(1f)){Plot("↓  接收",last?.received?.let{bytes(it)+"/s"} ?: "—",points.mapNotNull{it.received?.toFloat()},c.primary)}
                Column(Modifier.weight(1f)){Plot("↑  发送",last?.sent?.let{bytes(it)+"/s"} ?: "—",points.mapNotNull{it.sent?.toFloat()},Color(0xffde9153))}
            }
        } else Caption("没有启用网络的接口")
        if(w!=null)Action("采集实例诊断"){exec(arrayOf("diagnose",ids[index]))}
    }
}


private val prefix=Regex("""^(\d{10}(?:\.\d+|\d{3})) ([VDIWEF])/([^ :]+)(?: \[[^]]+])?: ?""")
private data class Event(val time:String,val level:String,val source:String,val message:String,val ms:Long=0){
    val error get()=level=="E" || level=="F"
    override fun toString()="$time $level/$source $message"
}
private fun event(line:String):Event{
    val m=prefix.find(line) ?: return Event("","","",line)
    val (raw,level,source)=m.destructured
    val t=if('.' in raw)(raw.toDouble()*1000).toLong() else raw.toLong()
    return Event(stamp(t,"HH:mm:ss"),level,source,line.drop(m.value.length),t)
}
private fun records(lines:List<String>):List<Event> = buildList {
    var header:Event?=null
    val message=StringBuilder()
    fun flush(){
        header?.let{add(it.copy(message=message.toString()))}
        message.clear()
    }
    for(line in lines){
        val row=event(line)
        if(row.level.isNotEmpty() || header==null || message.length>8192){
            flush()
            header=row
        }else message.appendLine()
        message.append(row.message)
    }
    flush()
}
private fun tail(file:File,limit:Int):List<String>{
    return java.io.RandomAccessFile(file,"r").use{f->
        val offset=(f.length()-limit).coerceAtLeast(0)
        f.seek(offset)
        val data=ByteArray((f.length()-offset).toInt())
        f.readFully(data)
        data.decodeToString().lines().drop(if(offset>0)1 else 0).filter{it.isNotBlank()}
    }
}
@Composable
private fun EventLine(e:Event,wrap:Boolean){
    val c=MaterialTheme.colorScheme
    val tint=when{e.error->c.error;e.level=="W"->Color(0xffdc9048);else->c.primary}
    Column(Modifier.fillMaxWidth().padding(vertical=8.dp)){
        if(e.source.isNotEmpty())Row(verticalAlignment=Alignment.CenterVertically){
            Text(e.level+"  "+e.source,Modifier.weight(1f),fontSize=12.sp,fontWeight=FontWeight.Bold,color=tint)
            Text(e.time,fontFamily=FontFamily.Monospace,fontSize=12.sp,color=c.onSurfaceVariant)
        }
        Text(e.message,if(wrap)Modifier else Modifier.horizontalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace,fontSize=13.sp,lineHeight=19.sp,color=if(e.error)tint else c.onSurface)
    }
    HorizontalDivider(color=c.outlineVariant)
}

@Composable
internal fun Reader(id:String,title:String,close:()->Unit){
    val log by produceState<RunFiles?>(null,id){
        value=withContext(Dispatchers.IO){if(id=="system")RunFiles(ALSApplication.instance.filesDir) else RunFiles.all(ALSApplication.instance.filesDir).find{it.run==id}}
    }
    val run=log
    var file by rememberSaveable(id){mutableStateOf("")}
    if(file.isEmpty()){
        androidx.compose.ui.window.Dialog(close,properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
            val live=VMRuntime.workers.any{it.busy && it.currentLaunch?.runId==id}
            val files by produceState(emptyList<Pair<File,Long>>(),run,live){
                do{
                    value=withContext(Dispatchers.IO){run?.channels().orEmpty().map{it to (it.length()+File(it.path+".1").length())}}
                    if(live)delay(2000)
                }while(live && isActive)
            }
            val meta=remember(run,live){run?.metadata()}
            ALSScaffold(title,if(id=="system")"全局日志" else if(live)"运行中" else "启动记录",close){p->
                LazyColumn(Modifier.padding(p),contentPadding=PaddingValues(18.dp)){
                    item{Head("日志文件",meta?.optLong("started")?.takeIf{it>0}?.let{stamp(it,"yyyy/MM/dd  HH:mm:ss")}.orEmpty()+"   ·   "+id.take(8))}
                    items(files){(f,size)->
                        Panel{Entry(R.drawable.logs_vm,(if(id=="system")RunFiles.systemLabels else RunFiles.labels)[f.nameWithoutExtension] ?: "旧版日志",f.name+"    "+bytes(size)){file=f.name}}
                    }
                    if(files.size>1)item{TextButton({file="*"}){Text("合并时间线")}}
                    if(files.isEmpty())item{Caption("暂无日志")}
                    if(run!=null && !run.legacy && !run.system)item{
                        val info=meta ?: JSONObject()
                        val status=when(info.optString("state")){
                            "running"->if(live)"运行中" else "未记录退出"
                            "starting"->"启动中"
                            "failed"->"异常退出"
                            "restart"->"重启"
                            "stopped"->"已关机"
                            else->"未知"
                        }
                        Caption("启动记录 · "+status+"    "+info.optInt("width")+" × "+info.optInt("height"))
                        TextButton({file="run.json"}){Text("查看原始启动参数（诊断）")}
                    }
                }
            }
        }
        return
    }
    if(run==null)return
    val back:()->Unit={file=""}
    var wrap by rememberSaveable{mutableStateOf(true)}
    var query by rememberSaveable{mutableStateOf("")}
    var level by rememberSaveable{mutableIntStateOf(0)}
    var follow by rememberSaveable{mutableStateOf(VMRuntime.workers.any{it.busy && it.currentLaunch?.runId==id})}
    var refresh by remember{mutableIntStateOf(0)}
    val activity=LocalContext.current as androidx.activity.ComponentActivity
    val data by produceState(listOf<Event>(),id,refresh,follow){
        do{
            if(activity.lifecycle.currentState==androidx.lifecycle.Lifecycle.State.RESUMED)
                value=withContext(Dispatchers.IO){runCatching{when(file){
                    "run.json"->listOf(Event("","","",run.meta.readText()))
                    else->run.parts().filter{file=="*" || it.name.removeSuffix(".1")==file}.flatMap{part->
                        records(tail(part,524288)).map{if(file=="*")it.copy(source=part.nameWithoutExtension+" · "+it.source) else it}
                    }.sortedBy{it.ms}
                }}.getOrElse{listOf(Event("","E","ALS",it.toString()))}}
            if(follow)delay(1800)
        }while(follow && isActive)
    }
    var from by rememberSaveable{mutableStateOf("")}
    var until by rememberSaveable{mutableStateOf("")}
    var ranges by rememberSaveable{mutableStateOf(false)}
    var cleared by remember{mutableLongStateOf(0L)}
    var saved by remember{mutableStateOf("")}
    val lines=remember(data,query,level,from,until,cleared){data.filter{
        (cleared==0L || it.ms>cleared) && (from.isEmpty() || it.time>=from) &&
        (until.isEmpty() || it.time.take(until.length)<=until) && (level==0 || eLevel(it,level)) && (query.isEmpty() || it.toString().contains(query,true))}}
    val state=rememberLazyListState()
    LaunchedEffect(query,level){state.scrollToItem(0)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(lines,follow){if(follow && lines.isNotEmpty())state.scrollToItem(lines.lastIndex) }
    androidx.compose.ui.window.Dialog(back,properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        ALSScaffold(if(file=="*")"合并时间线" else file,"每段末尾 512 KiB  ·  "+lines.size+" 条",back,actions={
            TextButton({follow=!follow}){Text(if(follow)"暂停" else "跟随")}
            IconButton({refresh++}){Icon(painterResource(R.drawable.refresh_vm),"刷新")}
        }){p->
            Column(Modifier.padding(p).padding(horizontal=16.dp).fillMaxSize()){
                ALSTextField("搜索内容或来源",query){query=it;follow=false}
                Spacer(Modifier.height(10.dp))
                Strip(listOf("全部","警告","错误"),level){level=it;follow=false}
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    TextButton({ranges=!ranges}){Text(if(from+until=="")"时间范围" else "$from – $until")}
                    TextButton({cleared=if(cleared==0L) System.currentTimeMillis() else 0L}){Text(if(cleared==0L)"清屏" else "恢复显示")}
                    TextButton(enabled=lines.isNotEmpty(),onClick={
                        scope.launch{
                            saved=withContext(Dispatchers.IO){
                                runCatching{
                                    val dst="$alsDir/backups/diagnostics/$id-filter-${System.currentTimeMillis()}.log"
                                    val proc=ProcessBuilder(su,"-c","umask 077; mkdir -p $alsDir/backups/diagnostics && cat > "+quote(dst)).start()
                                    proc.outputStream.bufferedWriter().use{out->lines.forEach{out.appendLine(it.toString())}}
                                    check(proc.waitFor()==0)
                                    dst
                                }.getOrElse{it.message.orEmpty()}
                            }
                        }
                    }){Text("保存筛选原文")}
                }
                if(saved.isNotBlank())SelectionContainer{Caption(saved)}
                if(ranges)Row{
                    Box(Modifier.weight(1f)){ALSTextField("从 HH:mm:ss",from){from=it;follow=false}}
                    Box(Modifier.weight(1f)){ALSTextField("至 HH:mm:ss",until){until=it;follow=false}}
                }
                val first=lines.indexOfFirst{it.error}
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(first>=0)TextButton({follow=false;scope.launch{state.scrollToItem(first)}}){Text("首个错误")}
                    Spacer(Modifier.weight(1f))
                    TextButton({wrap=!wrap}){Text(if(wrap)"不换行" else "换行")}
                    val clipboard=LocalClipboardManager.current
                    TextButton({clipboard.setText(androidx.compose.ui.text.AnnotatedString(lines.joinToString("\n").take(200000)))}){Text(if(lines.sumOf{it.toString().length+1}>200001)"复制前 20 万字" else "复制筛选结果")}
                }
                SelectionContainer{ LazyColumn(state=state){items(lines){EventLine(it,wrap)}} }
            }
        }
    }
}
private fun eLevel(e:Event,i:Int)=when(i){1->e.level=="W";2->e.error;else->e.source in listOf("VM","ALS","GZVM-module","QEMU-GZVM")}
@Composable
private fun Feed(section:Int,names:Map<String,String?>,reload:Int,exec:(Array<String>)->Unit){
    val tasks=section==2

    var error by remember{mutableStateOf("")}
    val activity=LocalContext.current as androidx.activity.ComponentActivity
    val busy=VMRuntime.workers.filter{it.busy}.mapNotNull{it.currentLaunch?.runId}.toSet()
    val rows by produceState<List<JSONObject>?>(null,reload,busy){
        do{
            if(activity.lifecycle.currentState==androidx.lifecycle.Lifecycle.State.RESUMED){
                val result=withContext(Dispatchers.IO){runCatching{
                    val data=if(tasks) JSONArray(tool("tasks","list"))
                        else RunCli{error("无需远程调用")}.summaries(RunFiles.all(ALSApplication.instance.filesDir),busy)
                    data.rows()
                        .sortedWith(compareByDescending<JSONObject>{it.optBoolean("pinned")}.thenByDescending{it.optLong(if(tasks)"updated" else "modifiedMs")})
                }}
                error=result.exceptionOrNull()?.message.orEmpty()
                value=result.getOrNull()
            }
            if(!tasks || value?.none{it.optString("state") in listOf("running","queued")}==true)break
            delay(3000)
        }while(isActive)
    }
    if(error.isNotEmpty()){Text(error);return}
    val list=rows
    if(list==null)return
    var selected by rememberSaveable{mutableStateOf("")}
    var owner by rememberSaveable{mutableStateOf("")}
    fun title(r:JSONObject)=r.optString("name").ifBlank{names[r.optString("id")] ?: "历史虚拟机 · "+r.optString("id").take(7)}
    if(!tasks && owner.isEmpty()){
        if(selected=="system")Reader("system","应用与服务"){selected=""}
        val groups=list.groupBy{it.optString("id","legacy")}
        LazyColumn(Modifier.fillMaxSize()){
            item{LogTools(list,reload,exec){selected="system"}}
            items(groups.keys.toList()){id->
                val runs=groups.getValue(id)
                val last=runs.maxBy{it.optLong("modifiedMs")}
                Panel{
                    Entry(R.drawable.logs_vm,names[id] ?: title(last),"${runs.size} 次启动    "+stamp(last.optLong("modifiedMs"))+"    "+bytes(runs.sumOf{it.optLong("bytes")})){owner=id}
                }
            }
        }
        return
    }
    val shown=list.filter{tasks || it.optString("id","legacy")==owner}
    var batch by remember{mutableStateOf(false)}
    var picked by remember{mutableStateOf(setOf<String>())}
    if(!tasks && owner.isNotEmpty()){
        BackHandler{if(batch){batch=false;picked=emptySet()}else owner=""}
        if(owner in names) CaptureMenu(owner,reload,exec)
        if(batch){
            Row{
                TextButton({batch=false;picked=emptySet()}){Text("取消")}
                TextButton({picked=shown.filterNot{it.optBoolean("active") || it.optBoolean("pinned")}.map{it.getString("run")}.toSet()}){Text("全选可删")}
                TextButton(enabled=picked.isNotEmpty(),onClick={exec(arrayOf("logs","delete",*picked.toTypedArray()));batch=false;picked=emptySet()}){Text("删除 ${picked.size} 项")}
            }
        }else Row(verticalAlignment=Alignment.CenterVertically){
            TextButton({batch=true}){Text("批量")}

        TextButton({owner=""}){Text("‹  全部虚拟机   /   "+(names[owner] ?: shown.firstOrNull()?.let{title(it)}.orEmpty()))}
        }
        shown.find{it.optString("run")==selected}?.let{Reader(selected,title(it)){selected=""}}
    }
    if(shown.isEmpty())Blank(if(tasks)R.drawable.controls else R.drawable.logs_vm,if(tasks)"暂无任务" else "暂无记录",if(tasks)"备份、恢复和磁盘任务会显示在这里" else "启动虚拟机后，日志会按次保存在这里")
    LazyColumn(Modifier.fillMaxSize()){
        items(shown,key={it.getString(if(tasks)"id" else "run")}){r->
            if(tasks){
                val state=r.optString("state")
                val cmd=r.getJSONArray("command")
                val label=mapOf("backup" to "备份","restore" to "恢复","disk" to "磁盘操作")[cmd.optString(0)] ?: cmd.optString(0)
                val status=mapOf("running" to "进行中","failed" to "失败","queued" to "等待中","succeeded" to "完成","interrupted" to "已中断")[state] ?: state
                var open by remember{mutableStateOf(false)}
                Panel{
                    val op=cmd.optString(1)
                    val name=if(cmd.optString(0)=="disk")mapOf("check" to "检查磁盘","convert" to "转换磁盘","grow" to "扩容","clone" to "克隆","branch" to "创建差分盘","create" to "创建磁盘","flatten" to "合并差分盘","extract" to "恢复快照","map" to "空间分布","info" to "磁盘信息")[op] ?: "磁盘操作" else label
                    val target=cmd.optString(2)
                    Entry(R.drawable.storage,"$name   ·   $status",stamp(r.optLong("updated"))+"    "+File(target).name){open=!open}
                    if(state=="succeeded"){
                        val raw=r.optString("result")
                        val summary=when{
                            op=="check"->runCatching{
                                val data=JSONObject(raw)
                                "损坏 ${data.optInt("corruptions")}   ·   泄漏 ${data.optInt("leaks")}   ·   检查错误 ${data.optInt("check-errors")}"
                            }.getOrDefault("检查完成")
                            raw.startsWith("/")->raw
                            cmd.optString(0)=="restore"->"已恢复 "+(names[raw] ?: raw)
                            else->"操作已完成"
                        }
                        Caption(summary)
                    }
                    if(state=="running")if(r.isNull("percent"))Caption("正在处理") else LinearProgressIndicator({r.optInt("percent")/100f},Modifier.fillMaxWidth())
                    if(r.has("error"))Text(r.getString("error"),color=MaterialTheme.colorScheme.error)
                    if(open)SelectionContainer{Text(buildString{
                        if(target.isNotBlank())appendLine("处理对象　"+(names[target] ?: target))
                        cmd.optString(3).takeIf{it.startsWith("/")}?.let{appendLine("保存位置　$it")}
                        append("提交时间　"+stamp(r.optLong("created",r.optLong("updated"))))
                    },fontSize=13.sp)}
                }
            }else{
                val id=r.getString("run")
                val pin=r.optBoolean("pinned")
                val live=r.optBoolean("active")
                val time=r.getLong("modifiedMs")
                var note by remember(r){mutableStateOf(r.optString("note"))}
                var more by rememberSaveable{mutableStateOf(false)}
                Panel{
                    Row(verticalAlignment=Alignment.CenterVertically){
                        val result=when{
                            live->"运行中"
                            r.optString("state")=="stopped"->"已关机"
                            r.optString("state")=="failed"->"异常退出"
                            r.optString("state")=="restart"->"重启"
                            r.optString("state") in listOf("starting","running","interrupted")->"未记录退出"
                            else->"旧版"
                        }
                        Box(Modifier.weight(1f)){Entry(R.drawable.logs_vm,(if(pin)"★ " else "")+stamp(time,"MM/dd  HH:mm:ss"),result+"    "+r.getJSONArray("files").length()+" 个文件    "+bytes(r.optLong("bytes"))){selected=id}}
                        if(batch){if(!live && !pin)Checkbox(id in picked,{picked=if(it)picked+id else picked-id})}else IconButton({more=!more}){Icon(painterResource(R.drawable.more_vm),"日志操作")}
                    }
                    if(!more && note.isNotBlank())Caption(note)
                    if(more){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.weight(1f)){ALSTextField("备注",note){note=it.take(200)}}
                            TextButton({more=false;exec(arrayOf("logs","note",id,note))}){Text("保存")}
                        }
                        Caption("运行 ID   "+id.take(8))
                        Row(Modifier.horizontalScroll(rememberScrollState())){
                            fun op(k:String){
                                more=false
                                exec(when(k){
                                    "save","export"->arrayOf("logs",k,id,"$alsDir/backups/diagnostics/$id-$k-"+System.currentTimeMillis()+".log")
                                    "diagnose"->arrayOf("diagnose","history",id)
                                    else->arrayOf("logs",k,id)
                                })
                            }
                            TextButton({op(if(pin)"unpin" else "pin")}){Text(if(pin)"取消置顶" else "置顶")}
                            var exporting by remember{mutableStateOf(false)}
                            TextButton({exporting=true}){Text("导出文件")}
                            if(exporting){
                                val files=r.getJSONArray("files").let{f->List(f.length()){f.getString(it)}}
                                var chosen by remember{mutableStateOf(files.filter{it in listOf("startup.log","qemu.log")}.ifEmpty{files.take(1)})}
                                var raw by remember{mutableStateOf(false)}
                                AlertDialog({exporting=false},title={Text("导出这次启动")},text={
                                    Column(Modifier.verticalScroll(rememberScrollState())){
                                        files.forEach{f->Row(verticalAlignment=Alignment.CenterVertically){
                                            Checkbox(f in chosen,{chosen=if(it)chosen+f else chosen-f})
                                            Text(f)
                                        }}
                                        ALSSwitchRow("保存原文",checked=raw){raw=it}
                                        Caption(if(raw)"原文可能包含敏感数据" else "只保留已知状态短语，其他内容不导出")
                                    }
                                },confirmButton={TextButton(enabled=chosen.isNotEmpty(),onClick={
                                    val k=if(raw)"save" else "export"
                                    exec(arrayOf("logs",k,id,"$alsDir/backups/diagnostics/$id-$k-"+System.currentTimeMillis()+".log",*chosen.toTypedArray()))
                                    exporting=false;more=false
                                }){Text("导出")}},dismissButton={TextButton({exporting=false}){Text("取消")}})
                            }
                            if(!live)TextButton({op("diagnose")}){Text("诊断")}
                            if(!live && !pin)TextButton({op("delete")}){Text("删除",color=MaterialTheme.colorScheme.error)}
                        }
                    }
                }
            }
        }
    }
}
@Composable
internal fun Monitor(names:Map<String,String?>,target:String,select:(String)->Unit,section:Int,setSection:(Int)->Unit,reload:Int,refresh:()->Unit,exec:(Array<String>)->Unit){
    val count=VMRuntime.workers.count{it.busy}
    Column(Modifier.fillMaxSize().padding(horizontal=18.dp,vertical=16.dp)){
        Head("监控",if(count==0)"" else "$count 台运行中"){
            if(section!=0)IconButton(refresh){Icon(painterResource(R.drawable.refresh_vm),"刷新")}
        }
        Strip(listOf("性能监控","日志","任务"),section,setSection)
        key(section,count){
            if(section==0)Performance(names,target,select,exec)
            else Feed(section,names,reload,exec)
        }
    }
}

@Composable
private fun CaptureMenu(owner:String,reload:Int,exec:(Array<String>)->Unit){
    var open by remember(owner){mutableStateOf(false)}
    val mode by produceState("off",owner,reload){value=withContext(Dispatchers.IO){runCatching{tool("logs","capture",owner)}.getOrDefault("off")}}
    TextButton({open=!open}){Text("下次启动诊断   ·   "+RunFiles.modes[mode]+"   ›")}
    if(open){
        ALSChoiceField("仅下一次启动生效",RunFiles.modes[mode].orEmpty(),RunFiles.modes.values.toList()){v->
            open=false
            exec(arrayOf("logs","capture",owner,RunFiles.modes.entries.single{it.value==v}.key))
        }
        Caption("跟踪会影响性能，最多 16 MiB。EL2 内部不可见，注入不代表 EOI。串口需启用控制台，可能包含敏感内容。内核记录为同一时段全机 GZVM 消息。")
    }
}

@Composable
private fun LogTools(list:List<JSONObject>,reload:Int,exec:(Array<String>)->Unit,system:()->Unit){
    var open by rememberSaveable{mutableStateOf(false)}
    val pinned=list.filter{it.optBoolean("pinned")}.sumOf{it.optLong("bytes")}
    val ordinary=list.sumOf{it.optLong("bytes")}-pinned
    val prefs=remember{ALSApplication.instance.getSharedPreferences("journal",0)}
    var auto by remember{mutableStateOf(prefs.getBoolean("auto",false))}
    Panel{
        Entry(R.drawable.storage,"日志管理","普通 "+bytes(ordinary)+" / 256 MiB    ·    收藏 "+bytes(pinned)){open=!open}
        if(ordinary>268435456L || ALSApplication.instance.filesDir.usableSpace<268435456L)Caption("空间紧张，请清理历史记录或导出文件")
        if(open){
            var date by rememberSaveable{mutableStateOf("")}
            var confirm by remember{mutableStateOf<Array<String>?>(null)}
            ALSSwitchRow("退出后自动清理",checked=auto){auto=it;prefs.edit().putBoolean("auto",it).apply()}
            Caption("保留 7 天，每台最多 20 次，合计 256 MiB。跳过收藏与运行中记录。")
            TextButton({confirm=arrayOf("prune")}){Text("按保留规则清理")}
            ALSTextField("清理此日期之前 · YYYY-MM-DD",date){date=it}
            TextButton(onClick={confirm=arrayOf("before",date)},enabled=runCatching{java.time.LocalDate.parse(date)}.isSuccess){Text("按日期清理")}
            val saved by produceState(emptyList<JSONObject>(),reload){
                value=withContext(Dispatchers.IO){runCatching{JSONArray(tool("logs","exports")).rows()}.getOrDefault(emptyList())}
            }
            Caption("导出文件   ·   "+bytes(saved.sumOf{it.optLong("bytes")})+"   ·   backups/diagnostics/")
            saved.forEach{r->
                val file=r.getString("file")
                Line(stamp(r.getLong("time"))+"   "+bytes(r.getLong("bytes")),file){TextButton({confirm=arrayOf("remove-export",file)}){Text("删除")}}
            }
            confirm?.let{args->
                AlertDialog(onDismissRequest={confirm=null},title={Text("确认永久删除？")},text={Text(when(args[0]){
                    "before"->args[1]+" 之前全部虚拟机的普通历史记录"
                    "prune"->"所有超出保留规则的普通历史记录"
                    else->args[1]
                })},confirmButton={TextButton({confirm=null;exec(arrayOf("logs",*args))}){Text("删除")}},dismissButton={TextButton({confirm=null}){Text("取消")}})
            }
        }
        TextButton(system){Text("应用与服务日志   ›")}
    }
}

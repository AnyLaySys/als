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
            Text(note,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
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

private data class Reading(val time:Long,val cpu:Long,val total:Long,val memory:Long,val limit:Long,val rx:Long,val tx:Long)
private data class Point(val cpu:Float?,val rss:Long,val rx:Long?,val tx:Long?)
private fun sample(pid:Int,taps:List<String>):Reading {
    val script=if(pid==0) "head -1 /proc/stat; head -3 /proc/meminfo" else
        "cat /proc/$pid/stat"+taps.joinToString(""){"; cat /sys/class/net/$it/statistics/rx_bytes /sys/class/net/$it/statistics/tx_bytes"}
    val lines=rootRead(script).trim().lines()
    val now=android.os.SystemClock.elapsedRealtime()
    if(pid==0){
        val ticks=lines.first().trim().split(Regex(" +")).drop(1).take(8).map{it.toLong()}
        fun kib(i:Int)=lines[i].filter(Char::isDigit).toLong()*1024
        return Reading(now,ticks.sum()-ticks[3]-ticks[4],ticks.sum(),kib(1)-kib(3),kib(1),0,0)
    }
    val f=lines.first().substringAfterLast(") ").split(' ')
    val counters=lines.drop(1).map{it.toLong()}.chunked(2)
    check(counters.size==taps.size)
    return Reading(now,f[11].toLong()+f[12].toLong(),0,f[21].toLong()*android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE),0,
        counters.sumOf{it[0]},counters.sumOf{it[1]})
}

@Composable
private fun Plot(label:String,value:String,values:List<Float>,tint:Color,minimum:Float=1f){
    val c=MaterialTheme.colorScheme
    Column(Modifier.padding(vertical=10.dp)){
        Text(label,color=c.onSurfaceVariant,fontSize=13.sp)
        Text(value,fontSize=21.sp,fontWeight=FontWeight.Bold,maxLines=1)
        Canvas(Modifier.fillMaxWidth().padding(top=10.dp).height(62.dp)){
            val h=size.height-4.dp.toPx()
            for(y in 0..2) drawLine(c.outlineVariant,androidx.compose.ui.geometry.Offset(0f,h*y/2),androidx.compose.ui.geometry.Offset(size.width,h*y/2))
            if(values.isEmpty())return@Canvas
            val max=maxOf(values.maxOrNull()?:0f,minimum)
            val path=androidx.compose.ui.graphics.Path()
            val step=(size.width-8.dp.toPx())/maxOf(1,values.lastIndex)
            var end=androidx.compose.ui.geometry.Offset.Zero
            values.forEachIndexed{i,v->
                end=androidx.compose.ui.geometry.Offset(4.dp.toPx()+step*i,h*(1-v/max)+2.dp.toPx())
                if(i==0)path.moveTo(end.x,end.y) else path.lineTo(end.x,end.y)
            }
            drawPath(path,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            path.lineTo(end.x,h);path.lineTo(4.dp.toPx(),h);path.close()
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
    var note by remember(launch,pid){mutableStateOf("正在采样")}
    LaunchedEffect(launch,pid,pause,w?.state){
        if(pause || w!=null && (pid<=0 || w.state!=VMRunState.Running))return@LaunchedEffect
        var prev:Reading?=null
        while(isActive){
            if(activity.lifecycle.currentState!=androidx.lifecycle.Lifecycle.State.RESUMED){prev=null;delay(1000);continue}
            val r=withContext(Dispatchers.IO){runCatching{sample(pid,taps)}.getOrNull()}
            val old=prev
            if(r==null){note="未采集";points=emptyList()} else {
                val ms=(r.time-(old?.time?:0)).coerceAtLeast(1)
                val cpu=old?.let{100f*(r.cpu-it.cpu)/if(pid==0)(r.total-it.total).coerceAtLeast(1).toFloat() else (ms*android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK)/1000f).coerceAtLeast(1f)}
                fun rate(n:Long)=(1000*n.coerceAtLeast(0)/ms)
                points=(points+Point(cpu,r.memory,old?.let{rate(r.rx-it.rx)},old?.let{rate(r.tx-it.tx)})).takeLast(30)
                note=stamp(System.currentTimeMillis(),"HH:mm:ss")+"   ·   "+if(pid==0)"物理内存 "+bytes(r.limit) else "PID $pid"
            }
            prev=r
            delay(2000)
        }
    }
    val last=points.lastOrNull()
    Column(Modifier.verticalScroll(rememberScrollState())){
        if(workers.isNotEmpty())Strip(ids.map{if(it.isEmpty())"宿主机" else names[it] ?: it.take(6)},index){select(ids[it])}
        Panel {
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(if(w==null)"手机资源" else "QEMU 进程",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                TextButton({pause=!pause}){Text(if(pause)"继续采样" else "暂停")}
            }
            Text(if(pause)"已暂停   ·   $note" else note,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp)
            Plot(if(w==null)"CPU 总利用率" else "CPU 占用  ·  单核 100%",last?.cpu?.let{"%.1f %%".format(it)} ?: "—",points.mapNotNull{it.cpu},MaterialTheme.colorScheme.primary,100f)
            Plot(if(w==null)"已用内存" else "常驻内存  ·  RSS",last?.let{bytes(it.rss)} ?: "—",points.map{it.rss.toFloat()},Color(0xff37ada1))
        }
        if(taps.isNotEmpty())Panel{
            Caption("虚拟机流量   /   "+taps.joinToString(" + "))
            Row(horizontalArrangement=Arrangement.spacedBy(18.dp)){
                Column(Modifier.weight(1f)){Plot("↓  接收",last?.tx?.let{bytes(it)+"/s"} ?: "—",points.mapNotNull{it.tx?.toFloat()},MaterialTheme.colorScheme.primary)}
                Column(Modifier.weight(1f)){Plot("↑  发送",last?.rx?.let{bytes(it)+"/s"} ?: "—",points.mapNotNull{it.rx?.toFloat()},Color(0xffde9153))}
            }
        }
        Caption("每 2 秒采样  ·  最近 30 个点  ·  各图独立缩放")
        if(w!=null)Action("采集实例诊断"){exec(arrayOf("diagnose",ids[index]))}
    }
}


private val prefix=Regex("""^(\d{10}(?:\.\d+|\d{3})) ([VDIWEF])/([^ :]+)(?: \[[^]]+])?: ?""")
private data class Event(val time:String,val level:String,val source:String,val message:String){
    val error get()=level=="E" || level=="F"
    override fun toString()="$time $level/$source $message"
}
private fun event(line:String):Event{
    val m=prefix.find(line) ?: return Event("","","",line)
    val (raw,level,source)=m.destructured
    val t=if('.' in raw)(raw.toDouble()*1000).toLong() else raw.toLong()
    return Event(stamp(t,"HH:mm:ss"),level,source,line.drop(m.value.length))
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
private fun tail(id:String,limit:Int):List<String>{
    val file=ALSApplication.instance.filesDir.resolve("runs/$id.log")
    return java.io.RandomAccessFile(file,"r").use{f->
        val offset=(f.length()-limit).coerceAtLeast(0)
        f.seek(offset)
        val data=ByteArray((f.length()-offset).toInt())
        f.readFully(data)
        data.decodeToString().lines().drop(if(offset>0)1 else 0).filter{it.isNotBlank()}
    }
}
@Composable
private fun EventLine(e:Event){
    val c=MaterialTheme.colorScheme
    val tint=when{e.error->c.error;e.level=="W"->Color(0xffdc9048);else->c.primary}
    Column(Modifier.fillMaxWidth().padding(vertical=8.dp)){
        if(e.source.isNotEmpty())Row(verticalAlignment=Alignment.CenterVertically){
            Text(e.level+"  "+e.source,Modifier.weight(1f),fontSize=12.sp,fontWeight=FontWeight.Bold,color=tint)
            Text(e.time,fontFamily=FontFamily.Monospace,fontSize=12.sp,color=c.onSurfaceVariant)
        }
        Text(e.message,fontFamily=FontFamily.Monospace,fontSize=13.sp,lineHeight=19.sp,color=if(e.error)tint else c.onSurface)
    }
    HorizontalDivider(color=c.outlineVariant)
}

@Composable
internal fun Reader(id:String,title:String,close:()->Unit){
    var query by rememberSaveable{mutableStateOf("")}
    var level by rememberSaveable{mutableIntStateOf(0)}
    var follow by rememberSaveable{mutableStateOf(VMRuntime.workers.any{it.busy && it.currentLaunch?.runId==id})}
    var refresh by remember{mutableIntStateOf(0)}
    val activity=LocalContext.current as androidx.activity.ComponentActivity
    val data by produceState(listOf<Event>(),id,refresh,follow){
        do{
            if(activity.lifecycle.currentState==androidx.lifecycle.Lifecycle.State.RESUMED)
                value=withContext(Dispatchers.IO){runCatching{records(tail(id,524288))}.getOrElse{listOf(Event("","E","ALS",it.toString()))}}
            if(follow)delay(1800)
        }while(follow && isActive)
    }
    val lines=remember(data,query,level){data.filter{(level==0 || eLevel(it,level)) && (query.isEmpty() || it.toString().contains(query,true))}}
    val state=rememberLazyListState()
    LaunchedEffect(query,level){state.scrollToItem(0)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(lines,follow){if(follow && lines.isNotEmpty())state.scrollToItem(lines.lastIndex) }
    androidx.compose.ui.window.Dialog(close,properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        ALSScaffold(title,"最近 512 KiB  ·  "+lines.size+" 条",close,actions={
            TextButton({follow=!follow}){Text(if(follow)"暂停" else "跟随")}
            IconButton({refresh++}){Icon(painterResource(R.drawable.refresh_vm),"刷新")}
        }){p->
            Column(Modifier.padding(p).padding(horizontal=16.dp).fillMaxSize()){
                ALSTextField("搜索内容或来源",query){query=it;follow=false}
                Spacer(Modifier.height(10.dp))
                Strip(listOf("全部","警告","错误","启动"),level){level=it;follow=false}
                val first=lines.indexOfFirst{it.error}
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(first>=0)TextButton({follow=false;scope.launch{state.scrollToItem(first)}}){Text("首个错误")}
                    Spacer(Modifier.weight(1f))
                    val clipboard=LocalClipboardManager.current
                    TextButton({clipboard.setText(androidx.compose.ui.text.AnnotatedString(lines.joinToString("\n").take(200000)))}){Text(if(lines.sumOf{it.toString().length+1}>200001)"复制前 20 万字" else "复制筛选结果")}
                }
                SelectionContainer{ LazyColumn(state=state){items(lines){EventLine(it)}} }
            }
        }
    }
}
private fun eLevel(e:Event,i:Int)=when(i){1->e.level=="W";2->e.error;else->e.source in listOf("VM","ALS","GZVM-module","QEMU-GZVM")}
@Composable
private fun Feed(section:Int,names:Map<String,String?>,reload:Int,exec:(Array<String>)->Unit){
    val tasks=section==1
    val events=section==2
    var error by remember{mutableStateOf("")}
    val activity=LocalContext.current as androidx.activity.ComponentActivity
    val rows by produceState<List<JSONObject>?>(null,reload){
        do{
            if(activity.lifecycle.currentState==androidx.lifecycle.Lifecycle.State.RESUMED){
                val result=withContext(Dispatchers.IO){runCatching{
                    JSONArray(tool(if(tasks)"tasks" else "logs","list")).rows()
                        .sortedWith(compareByDescending<JSONObject>{!events && it.optBoolean("pinned")}.thenByDescending{it.optLong(if(tasks)"updated" else "modifiedMs")})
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
    if(list==null){LinearProgressIndicator(Modifier.fillMaxWidth());return}
    var selected by rememberSaveable{mutableStateOf("")}
    var filter by rememberSaveable{mutableStateOf("")}
    var pinned by rememberSaveable{mutableStateOf(false)}
    fun title(r:JSONObject)=names[r.optString("id")] ?: "历史运行 · "+r.optString("run").take(7)
    if(!tasks){
        Row(verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){ALSTextField("筛选实例、日期或运行 ID",filter){filter=it}}
            if(!events)TextButton({pinned=!pinned}){Text(if(pinned)"★ 已置顶" else "☆ 置顶")}
        }
        Spacer(Modifier.height(12.dp))
        list.find{it.optString("run")==selected}?.let{Reader(selected,title(it)){selected=""}}
    }
    val shown=list.filter{tasks || ((!pinned || it.optBoolean("pinned")) && (title(it)+stamp(it.optLong("modifiedMs"))+it.optString("run")).contains(filter,true))}
    if(shown.isEmpty())Blank(if(tasks)R.drawable.controls else R.drawable.logs_vm,if(tasks)"暂无任务" else "暂无记录",if(tasks)"备份、恢复和磁盘任务会显示在这里" else "可更改筛选条件或启动虚拟机")
    LazyColumn(Modifier.fillMaxSize()){
        items(shown,key={it.getString(if(tasks)"id" else "run")}){r->
            if(tasks){
                val state=r.optString("state")
                val cmd=r.getJSONArray("command")
                val label=mapOf("backup" to "备份","restore" to "恢复","disk" to "磁盘操作")[cmd.optString(0)] ?: cmd.optString(0)
                val status=mapOf("running" to "进行中","failed" to "失败","queued" to "等待中","succeeded" to "完成","interrupted" to "已中断")[state] ?: state
                var open by remember{mutableStateOf(false)}
                Panel{
                    Entry(R.drawable.storage,"$label   ·   $status",stamp(r.optLong("updated"))+"    "+r.optString("phase")){open=!open}
                    if(state=="running")if(r.isNull("percent"))LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({r.optInt("percent")/100f},Modifier.fillMaxWidth())
                    if(r.has("error"))Text(r.getString("error"),color=MaterialTheme.colorScheme.error)
                    if(open)SelectionContainer{Text(cmd.join("  ")+"\n"+r.optString("result"),fontSize=13.sp)}
                }
            }else{
                val id=r.getString("run")
                val pin=r.optBoolean("pinned")
                val live=r.optBoolean("active")
                val time=r.getLong("modifiedMs")
                var more by rememberSaveable{mutableStateOf(false)}
                val recent by produceState(listOf<Event>(),time){
                    value=withContext(Dispatchers.IO){runCatching{records(tail(id,65536)).filter{it.error || it.level=="W" || it.source=="VM"}.takeLast(4).reversed()}.getOrDefault(emptyList())}
                }
                Panel{
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f)){Entry(if(events)R.drawable.pulse else R.drawable.logs_vm,(if(pin)"★ " else "")+title(r),stamp(time)+"    "+if(live)"运行中" else bytes(r.optLong("bytes"))){selected=id}}
                        if(!events)IconButton({more=!more}){Icon(painterResource(R.drawable.more_vm),"日志操作")}
                    }
                    if(events){
                        if(recent.isEmpty())Caption("末尾 64 KiB 暂无阶段或异常记录")
                        recent.forEach{e->Box(Modifier.clickable{selected=id}){EventLine(e.copy(message=e.message.take(200)))}}
                    }else if(!live && recent.isNotEmpty()){
                        val err=recent.firstOrNull{it.error}
                        val label=when{
                            err!=null -> err.message.lines().take(2).joinToString(" · ")
                            recent.any{"QEMU returned 0" in it.message} -> "正常退出"
                            else -> recent.first().message.substringBefore("run=").ifEmpty{"已记录"}
                        }
                        Text(label,Modifier.padding(bottom=10.dp).clickable{selected=id},fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
                            color=if(err==null)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                    }
                    if(more){
                        Caption("运行 ID   "+id.take(8))
                        Row(Modifier.horizontalScroll(rememberScrollState())){
                            fun op(k:String){
                                more=false
                                exec(when(k){
                                    "save","export"->arrayOf("logs",k,id,"$alsDir/backups/$id-$k-"+System.currentTimeMillis()+".log")
                                    "diagnose"->arrayOf("diagnose","history",id)
                                    else->arrayOf("logs",k,id)
                                })
                            }
                            TextButton({op(if(pin)"unpin" else "pin")}){Text(if(pin)"取消置顶" else "置顶")}
                            TextButton({op("save")}){Text("保存原文")}
                            TextButton({op("export")}){Text("脱敏导出")}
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
        Head("监控","$count 台运行中   /   2 个实例槽"){
            if(section!=0)IconButton(refresh){Icon(painterResource(R.drawable.refresh_vm),"刷新")}
        }
        Strip(listOf("性能","任务","事件","日志"),section,setSection)
        key(section,count){
            if(section==0)Performance(names,target,select,exec)
            else Feed(section,names,reload,exec)
        }
    }
}

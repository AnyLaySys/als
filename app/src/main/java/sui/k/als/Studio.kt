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
    val os=(name+files.joinToString()).lowercase()
    val ubuntu="ubuntu" in os
    val alpine="alpine" in os
    Panel {
        Row(Modifier.fillMaxWidth().clickable(onClick=open).padding(top=9.dp),verticalAlignment=Alignment.CenterVertically){
            val accent=when { ubuntu->Color(0xFFF66A35);alpine->Color(0xFF389DD9);else->scheme.primary }
            if(ubuntu || alpine) Box(Modifier.size(44.dp).background(accent,RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center){
                Canvas(Modifier.size(32.dp)){
                    val u=size.width/32
                    if(ubuntu) for(i in 0..2) rotate(120f*i){
                        drawCircle(Color.White,3*u,androidx.compose.ui.geometry.Offset(28*u,16*u))
                        drawArc(Color.White,22f,76f,false,androidx.compose.ui.geometry.Offset(7*u,7*u),androidx.compose.ui.geometry.Size(18*u,18*u),style=androidx.compose.ui.graphics.drawscope.Stroke(3*u))
                    } else drawPath(androidx.compose.ui.graphics.Path().apply{
                        moveTo(u,23*u);lineTo(12*u,8*u);lineTo(17*u,15*u);lineTo(21*u,10*u);lineTo(31*u,23*u);lineTo(21*u,16*u);lineTo(17*u,21*u);lineTo(12*u,14*u);close()
                    },Color.White)
                }
            } else Glyph(R.drawable.machines)
            Column(Modifier.weight(1f).padding(start=12.dp)){
                Text(name,fontSize=19.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text("●  "+status,style=MaterialTheme.typography.bodySmall,color=when {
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
            }
            Spacer(Modifier.weight(1f))
            launch()
        }
    }
}

internal fun networkName(k:String)=when(k){"nat"->"NAT 上网";"host"->"仅宿主";else->"隔离网络"}

@Composable
internal fun Connections(reload:Int, profiles:List<Pair<GzvmProfile,QemuGzvmConfig?>>,edit:(String)->Unit){
    val ports by produceState<JSONArray?>(null,reload){
        value=withContext(Dispatchers.IO){runCatching{JSONArray(tool("networks"))}.getOrNull()}
    }
    var mode by rememberSaveable {mutableStateOf("nat")}
    val modes=listOf("nat","host","isolated")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        modes.forEach{ k->FilterChip(k==mode,{mode=k},{Text(networkName(k))}) }
    }
    Caption(when(mode){"nat"->"通过手机联网，首张网卡支持 TCP 转发";"host"->"仅与宿主机通信";else->"不经过宿主机转发上网"})
    val rows=ports?.let{a->(0 until a.length()).map{a.getJSONObject(it)}.find{it.optString("mode")==mode}?.optJSONArray("ports")}
    Panel {
        if(rows==null) Text("暂未获取端口信息")
        else for(i in 0 until rows.length()){
            val r=rows.getJSONObject(i)
            val id=r.optString("profile")
            Line(r.getString("device"),if(r.isNull("subnet")) "无子网" else r.getString("subnet")){
                Text(if(r.isNull("profile")) "空闲" else profiles.find{it.first.id==id}?.second?.name ?: "已连接",Modifier.widthIn(max=150.dp),maxLines=1,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.primary)
            }
        }
    }
    Caption("虚拟机网卡")
    Panel {
        profiles.forEach{(p,c)->if(c!=null){
            val index=c.networks.indexOf(mode)
            val detail=if(!c.network || index<0) "未接入 · 配置网卡" else "网卡 ${index+1}"+if(index==0 && mode=="nat") c.tcpForwards.entries.joinToString(""){"   ${it.key} → ${it.value}"} else ""
            Entry(if(mode=="nat") R.drawable.globe_vm else if(mode=="host") R.drawable.topology else R.drawable.lock_vm,c.name,detail){edit(p.id)}
        }}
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
        Entry(R.drawable.chip_vm,"gzvm.ko",choices[fields["source"]] ?: if(status.contains("source=")) "未知来源" else "查看检测结果",details)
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
                ALSTextField("模块路径",path,path=true,trailing={ImagePicker(path=path){path=it}},supporting="仅接受与当前版本校验值匹配的 .ko"){path=it}
                Button({importFile(path)},enabled=path.startsWith("/") && path.endsWith(".ko")){Text("校验并导入")}
            }
        } else Text("关闭全部虚拟机后可切换模块",Modifier.padding(bottom=12.dp))
    }
}

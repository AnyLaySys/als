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

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset

@Composable
internal fun BoxScope.Session(launch:VMLaunch,hidden:Boolean,toggle:()->Unit,console:()->Unit){
    val profile=launch.profileId ?: return
    val name=remember(launch){JSONObject(launch.configuration).optString("name")}
    val activity=LocalContext.current as android.app.Activity
    val c=MaterialTheme.colorScheme
    val scope=rememberCoroutineScope()
    var expanded by rememberSaveable{mutableStateOf(false)}
    var log by rememberSaveable{mutableStateOf(false)}
    var request by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var side by rememberSaveable{mutableStateOf(false)}
    val height=with(LocalDensity.current){LocalConfiguration.current.screenHeightDp.dp.toPx()}
    var fraction by rememberSaveable{mutableFloatStateOf(-.18f)}
    BackHandler(expanded){expanded=false;request=""}
    if(log)Reader(VMRuntime.selected.currentLaunch?.runId ?: launch.runId,name){log=false}
    if(!expanded){
        Box(Modifier.align(if(side)Alignment.CenterStart else Alignment.CenterEnd)
            .offset{IntOffset(0,(height*fraction).toInt())}
            .pointerInput(height){detectVerticalDragGestures{change,dy->change.consume();fraction=(fraction+dy/height).coerceIn(-.39f,.39f)}}
            .clickable{expanded=true}.size(34.dp,64.dp),contentAlignment=if(side)Alignment.CenterStart else Alignment.CenterEnd){
            Box(Modifier.size(22.dp,54.dp).background(c.primaryContainer.copy(alpha=.90f),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center){
                Icon(painterResource(R.drawable.more_vm),"运行控制",tint=c.onPrimaryContainer)
            }
        }
        return
    }
    val portrait=LocalConfiguration.current.screenHeightDp>LocalConfiguration.current.screenWidthDp
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.38f)).clickable{expanded=false;request=""})
    CompositionLocalProvider(LocalContentColor provides c.onSurface){
    Column(Modifier.align(if(portrait)Alignment.BottomCenter else Alignment.CenterEnd).padding(12.dp)
        .widthIn(max=420.dp).fillMaxWidth().background(c.surface,RoundedCornerShape(24.dp)).clickable(enabled=false){}
        .verticalScroll(rememberScrollState()).padding(16.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(name,fontWeight=FontWeight.Bold,fontSize=20.sp)
                Caption("实例 "+(VMRuntime.selected.slot+1)+"   /   "+launch.width+" × "+launch.height)
            }
            Action("收起"){expanded=false;request=""}
        }
        Panel{
            Entry(R.drawable.keyboard_alt_24,if(hidden)"显示键盘" else "隐藏键盘","仅影响当前画面"){toggle();expanded=false}
            Row(horizontalArrangement=Arrangement.SpaceBetween,modifier=Modifier.fillMaxWidth()){
                if(JSONObject(launch.configuration).optBoolean("serial"))TextButton({expanded=false;console()}){Text("串口")}
                TextButton({log=true}){Text("日志")}
                TextButton({side=!side;expanded=false}){Text("手柄换边")}
                TextButton({activity.finish()}){Text("后台运行")}
            }
        }
        VMRuntime.workers.filter{it.busy && it!=VMRuntime.selected}.forEach{w->
            val other=w.currentLaunch ?: return@forEach
            Entry(R.drawable.machines,JSONObject(other.configuration).optString("name"),"切换至实例 "+(w.slot+1)){VMRuntime.select(w)}
        }
        if(error.isNotEmpty())Text(error,color=c.error)
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        else if(request=="")Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
            TextButton({request="restart"}){Text("重启虚拟机")}
            TextButton({request="shutdown"}){Text("请求关机",color=c.error)}
        }else Row(verticalAlignment=Alignment.CenterVertically){
            Text(if(request=="shutdown")"向客户机请求关机？" else "重启当前虚拟机？",Modifier.weight(1f))
            TextButton({request=""}){Text("取消")}
            Action("确认"){
                val op=request
                busy=true
                scope.launch{
                    val result=withContext(Dispatchers.IO){runCatching{tool(op,profile)}}
                    busy=false;request=""
                    error=result.exceptionOrNull()?.message.orEmpty()
                    if(result.isSuccess)expanded=false
                }
            }
        }
    }
}
}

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

import androidx.compose.foundation.gestures.*
import android.provider.MediaStore
import android.view.PixelCopy
import android.graphics.Bitmap
import android.widget.Toast
import android.content.pm.ActivityInfo
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset

internal class DisplayControls {
    var full by mutableStateOf(true)
    var capture by mutableStateOf(true)
    var fit by mutableStateOf(true)
    var relative by mutableStateOf(false)
}

private fun VMView.saveFrame(scope:CoroutineScope){
    val image=Bitmap.createBitmap(holder.surfaceFrame.width(),holder.surfaceFrame.height(),Bitmap.Config.ARGB_8888)
    PixelCopy.request(this,image,{result->
        scope.launch {
            val message=withContext(Dispatchers.IO){
                runCatching{
                    check(result==PixelCopy.SUCCESS)
                    val values=android.content.ContentValues().apply{
                        put(MediaStore.Images.Media.DISPLAY_NAME,"ALS-"+System.currentTimeMillis()+".png")
                        put(MediaStore.Images.Media.MIME_TYPE,"image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/ALS")
                        put(MediaStore.Images.Media.IS_PENDING,1)
                    }
                    val resolver=context.contentResolver
                    val uri=checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values))
                    try {
                        checkNotNull(resolver.openOutputStream(uri)).use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING,0)
                        check(resolver.update(uri,values,null,null)==1)
                    } catch(e:Exception){resolver.delete(uri,null,null);throw e}
                    "已保存至 Pictures/ALS"
                }.getOrElse{"截图失败"}
            }
            image.recycle()
            Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
        }
    },handler)
}

@Composable
internal fun BoxScope.Session(launch:VMLaunch,hidden:Boolean,toggle:()->Unit,console:()->Unit,mode:DisplayControls,view:VMDisplay){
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
    var page by remember{mutableIntStateOf(0)}
    var tucked by rememberSaveable{mutableStateOf(false)}
    BackHandler(expanded){expanded=false;request=""}
    var paste by remember{mutableStateOf<String?>(null)}
    val channel=VMRuntime.selected.clipboard
    val serial=JSONObject(launch.configuration).optBoolean("serial",true)
    val terminal=VMRuntime.selected.console?.session?.emulator
    paste?.let{preview->
        AlertDialog({paste=null},title={Text("发送到当前虚拟机")},text={
            OutlinedTextField(preview,{paste=it},maxLines=7,label={Text("文本 · 换行会按回车")})
        },confirmButton={
        if(serial && terminal!=null)TextButton({
            terminal.paste(preview)
            paste=null
            expanded=false
            console()
        },enabled=preview.isNotEmpty()){Text("发到串口")}
        TextButton({
            paste=null
            expanded=false
            view.screen.postDelayed({view.screen.requestFocus();view.screen.sendText(preview, channel?.ready == true)},180)
        },enabled=preview.isNotEmpty()){Text(if(channel?.ready==true)"粘贴到桌面" else "模拟键入")}},dismissButton={TextButton({paste=null}){Text("取消")}})
    }
    if(log)Reader(VMRuntime.selected.currentLaunch?.runId ?: launch.runId,name){log=false}
    if(!expanded){
        if(tucked){
            Box(Modifier.align(if(side)Alignment.CenterStart else Alignment.CenterEnd)
                .offset{IntOffset(0,(height*fraction).toInt())}.size(16.dp,112.dp)
                .pointerInput(side){detectHorizontalDragGestures{change,dx->
                    if(if(side)dx>0 else dx<0){change.consume();tucked=false;expanded=true}
                }})
            BackHandler{tucked=false;expanded=true}
            return
        }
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
        Spacer(Modifier.height(14.dp))
        Strip(listOf("常用","显示","输入"),page){page=it;request=""}
        when(page){
            0->{
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Action(if(hidden)"功能键" else "收起键盘"){toggle();expanded=false}
                    Action("后台运行"){activity.finish()}
                }
                Row{
                    TextButton({expanded=false;activity.startActivity(android.content.Intent(activity,MainActivity::class.java).putExtra("destination",Destination.Sessions.name))}){Text("本机终端")}
                    if(serial)TextButton({expanded=false;console()}){Text("串口终端")}
                }
                Row{
                    TextButton({
                        paste=activity.getSystemService(android.content.ClipboardManager::class.java)
                            .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    }){Text("粘贴文本")}
                    TextButton({log=true}){Text("日志")}
                    TextButton({expanded=false;if(view.screen.holder.surface.isValid)view.screen.saveFrame(scope)}){Text("截图")}
                }
                if(channel != null) Row(verticalAlignment=Alignment.CenterVertically) {
                    TextButton(enabled=channel.ready && channel.available,onClick={
                        channel.copy { value ->
                            if(activity.hasWindowFocus() && VMRuntime.selected.clipboard === channel) {
                                if(!value.isNullOrEmpty()) activity.getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("虚拟机桌面",value))
                                else Toast.makeText(activity,"未读到桌面文本",Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) { Text("复制到手机") }
                    Caption(when {
                        !channel.ready -> "等待桌面代理连接"
                        !channel.available -> "请先在桌面复制文本"
                        else -> "桌面文本可用"
                    })
                }
                if(serial && terminal!=null)TextButton({
                    val output=terminal.screen.transcriptText.takeLast(32768)
                    if(output.isNotBlank())activity.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("串口输出",output))
                    else Toast.makeText(activity,"暂无串口输出",Toast.LENGTH_SHORT).show()
                }){Text("复制最近串口输出")}
                VMRuntime.workers.filter{it.busy && it!=VMRuntime.selected}.forEach{w->
                    val other=w.currentLaunch ?: return@forEach
                    Entry(R.drawable.machines,JSONObject(other.configuration).optString("name"),"切换至实例 "+(w.slot+1)){
                        view.releaseInput();expanded=false;VMRuntime.select(w)
                    }
                }
            }
            1->{
                Caption("缩放  ·  保持画面比例")
                Strip(listOf("适应屏幕","原始大小"),if(mode.fit)0 else 1){mode.fit=it==0}
                Row{
                    TextButton({mode.full=!mode.full}){Text(if(mode.full)"退出全屏" else "进入全屏")}
                    TextButton({activity.requestedOrientation=if(portrait)ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}){Text("旋转")}
                }
                Row{
                    TextButton({side=!side;expanded=false}){Text("手柄换边")}
                    TextButton({tucked=true;expanded=false;Toast.makeText(activity,"从原位置向内滑或按返回唤出",Toast.LENGTH_LONG).show()}){Text("隐藏手柄")}
                }
            }
            else->{
                Caption("指针  ·  触控板轻点左键，长按右键")
                Strip(listOf("直接触控","相对触控板"),if(mode.relative)1 else 0){view.releaseInput();mode.relative=it==1}
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("捕获实体键盘",Modifier.weight(1f))
                    Switch(mode.capture,{view.releaseInput();mode.capture=it})
                }
                Row{
                    TextButton({view.releaseInput();expanded=false}){Text("释放按键与指针")}
                    TextButton({expanded=false;view.screen.requestFocus();activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(view.screen,0)}){Text("软键盘")}
                }
            }
        }
        if(page!=0)return@Column
        HorizontalDivider(Modifier.padding(vertical=8.dp))
        if(error.isNotEmpty())Text(error,color=c.error)
        if(busy)SlowProgress()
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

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
internal fun BoxScope.Session(launch:VMLaunch,hidden:Boolean,toggle:()->Unit,console:()->Unit,mode:DisplayControls,view:VMDisplay,displayWidth:Int,displayHeight:Int){
    val profile=launch.profileId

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
    fun openTools(){view.hideIme();page=0;expanded=true}
    fun ime(){expanded=false;view.showIme()}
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
                    if(if(side)dx>0 else dx<0){change.consume();tucked=false;openTools()}
                }})
            BackHandler{tucked=false;openTools()}
            return
        }
        Box(Modifier.align(if(side)Alignment.CenterStart else Alignment.CenterEnd)
            .offset{IntOffset(0,(height*fraction).toInt())}
            .pointerInput(height){detectVerticalDragGestures{change,dy->change.consume();fraction=(fraction+dy/height).coerceIn(-.39f,.39f)}}
            .combinedClickable(onClickLabel="运行工具",onLongClickLabel="软键盘",
                onLongClick={ime()},onClick={openTools()})
            .size(28.dp,72.dp),contentAlignment=if(side)Alignment.CenterStart else Alignment.CenterEnd){
            Box(Modifier.padding(horizontal=5.dp).size(5.dp,44.dp)
                .background(Color.Black.copy(alpha=.42f),RoundedCornerShape(4.dp))
                .padding(1.dp).fillMaxSize().background(Color.White.copy(alpha=.68f),RoundedCornerShape(3.dp)))
        }
        return
    }
    val portrait=LocalConfiguration.current.screenHeightDp>LocalConfiguration.current.screenWidthDp
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.18f)).clickable{expanded=false;request=""})
    MaterialTheme(colorScheme=darkColorScheme(primary=Color.White,onPrimary=Color.Black,
        surface=Color(0xff191a1c),onSurface=Color.White,onSurfaceVariant=Color(0xffb3b5ba),
        primaryContainer=Color(0xff393b40),onPrimaryContainer=Color.White)){
    CompositionLocalProvider(LocalContentColor provides Color.White){
    Column(Modifier.align(if(portrait)Alignment.BottomCenter else if(side)Alignment.CenterStart else Alignment.CenterEnd)
        .safeDrawingPadding().padding(10.dp).widthIn(max=if(portrait)420.dp else 302.dp).fillMaxWidth()
        .background(Color(0xfa191a1c),RoundedCornerShape(18.dp)).clickable(enabled=false){}
        .verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=10.dp)){
        val cfgJson = remember(launch) { runCatching { JSONObject(launch.configuration) }.getOrNull() }
        val gpuBadge = when (cfgJson?.optString("displayDevice")) {
            "virtio-gpu-kbase-pci" -> "Mali 原生"
            "virtio-gpu-gl-pci" -> "VirGL"
            "ramfb" -> "ramfb"
            else -> ""
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)) {
                Text(name,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium,fontSize=16.sp)
                Text(
                    buildString {
                        append("${displayWidth} × ${displayHeight}")
                        if (gpuBadge.isNotEmpty()) append("  ·  $gpuBadge")
                    },
                    fontSize = 12.sp,
                    color = Color.LightGray
                )
            }
            IconButton({expanded=false;request=""}){Icon(painterResource(R.drawable.expand_more),"收起")}
        }
        Row(Modifier.fillMaxWidth()){
            listOf("快捷","显示","输入","电源").forEachIndexed { index,title ->
                Column(Modifier.weight(1f).clickable{page=index;request=""},horizontalAlignment=Alignment.CenterHorizontally){
                    Text(title,Modifier.padding(vertical=10.dp),fontSize=14.sp,color=if(page==index)Color.White else Color.LightGray)
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if(page==index)Color.White else Color(0xff343538)))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        when(page){
            0->{
                Row(Modifier.fillMaxWidth()){
                    Shortcut(R.drawable.keyboard_alt_24,"软键盘"){
                        ime()
                    }
                    Shortcut(R.drawable.paste_vm,"粘贴"){
                        paste=activity.getSystemService(android.content.ClipboardManager::class.java)
                            .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    }
                    Shortcut(R.drawable.preview,"截图"){expanded=false;if(view.screen.holder.surface.isValid)view.screen.saveFrame(scope)}
                    Shortcut(R.drawable.logs_vm,"日志"){log=true}
                }
                Row(Modifier.fillMaxWidth()){
                    Shortcut(R.drawable.keyboard_alt_24,if(hidden)"显示按键" else "隐藏按键"){toggle();expanded=false}
                    Shortcut(R.drawable.chip_vm,"本机终端"){expanded=false;activity.startActivity(android.content.Intent(activity,MainActivity::class.java).putExtra("destination",Destination.Sessions.name))}
                    if(serial)Shortcut(R.drawable.terminal,"串口终端"){expanded=false;console()}
                    Shortcut(R.drawable.machines,"转后台"){activity.finish()}
                }
                if (cfgJson?.optBoolean("network", false) == true) {
                    val slot = VMRuntime.selected.slot
                    val fwds = cfgJson.optJSONObject("tcpForwards")
                    var sshFwdPort: String? = null
                    fwds?.keys()?.forEach { k -> if (fwds.optInt(k) == 22) sshFwdPort = k }
                    val sshCmd = sshFwdPort?.let { "ssh -p $it ubuntu@127.0.0.1" }
                        ?: "ssh ubuntu@100.99.${99 + slot}.10"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(sshCmd, Modifier.weight(1f), fontSize = 12.sp, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton({
                            activity.getSystemService(android.content.ClipboardManager::class.java)
                                ?.setPrimaryClip(android.content.ClipData.newPlainText("SSH", sshCmd))
                            Toast.makeText(activity, "已复制：$sshCmd", Toast.LENGTH_SHORT).show()
                        }) { Text("复制 SSH") }
                    }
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
            2->{
                Row(verticalAlignment=Alignment.CenterVertically){ Text("屏幕功能键",Modifier.weight(1f)); Switch(!hidden,{toggle()}) }
                Caption("指针  ·  触控板轻点左键，长按右键")
                Strip(listOf("直接触控","相对触控板"),if(mode.relative)1 else 0){view.releaseInput();mode.relative=it==1}
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("捕获实体键盘",Modifier.weight(1f))
                    Switch(mode.capture,{view.releaseInput();mode.capture=it})
                }
                Row{
                    TextButton({view.releaseInput();expanded=false}){Text("释放按键与指针")}
                }
                if(serial && terminal!=null)TextButton({
                    val output=terminal.screen.transcriptText.takeLast(32768)
                    if(output.isNotBlank())activity.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("串口输出",output))
                    else Toast.makeText(activity,"暂无串口输出",Toast.LENGTH_SHORT).show()
                }){Text("复制最近串口输出")}
            }
        }
        if(page!=3)return@Column
        if(profile==null){Text("请在虚拟机内关机");return@Column}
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
}

@Composable
private fun RowScope.Shortcut(icon:Int,title:String,action:()->Unit){
    Column(Modifier.weight(1f).clickable(onClick=action).padding(vertical=11.dp),
        horizontalAlignment=Alignment.CenterHorizontally){
        Icon(painterResource(icon),null,Modifier.size(22.dp))
        Spacer(Modifier.height(6.dp))
        Text(title,fontSize=12.sp,maxLines=1)
    }
}

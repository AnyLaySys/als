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

@Composable
internal fun OnceDialog(id:String,c:QemuGzvmConfig,close:()->Unit,start:(QemuGzvmConfig,String)->Unit){
    val scope=rememberCoroutineScope()
    var first by remember{mutableStateOf("")}
    var serial by remember{mutableStateOf(c.serial)}
    var background by remember{mutableStateOf(false)}
    var overlay by remember{mutableStateOf(false)}
    var extra by remember{mutableStateOf(JSONArray(c.extraArgs).toString())}
    var busy by remember{mutableStateOf(false)}
    var message by remember(first,serial,overlay,extra){mutableStateOf("")}
    val paths=remember{c.diskPaths.map{if(it.isBlank())it else "$alsDir/tmp/once-${java.util.UUID.randomUUID()}.qcow2"}}
    fun config():QemuGzvmConfig{
        val args=JSONObject().put("extraArgs",JSONArray(extra)).extraArguments()
        return c.copy(serial=serial,extraArgs=args,diskPaths=if(overlay)paths else c.diskPaths,
            bootOrder=if(first.isEmpty())c.bootOrder else listOf(first)+(c.priority()-first))
    }
    AlertDialog({if(!busy)close()},title={Text("仅本次启动")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            Caption(c.name+" · 不保存到配置")
            Line(if(first=="")"✓ 使用原启动顺序" else "使用原启动顺序",click={first=""})
            c.devices().forEach{(key,path)->Line((if(first==key)"✓ " else "")+File(path).name,key,{first=key})}
            Line("后台启动"){Switch(background,{background=it})}
            Line("串口"){Switch(serial,{serial=it})}
            if(c.disk && c.diskPaths.any{it.isNotBlank()}){
                Line("临时差分盘","关机后到磁盘页保留或丢弃"){Switch(overlay,{overlay=it})}
            }
            ALSTextField("本次附加参数 · JSON 数组",extra,singleLine=false){extra=it}
            TextButton({message=runCatching{config().toQemuGzvmArgs(VMRuntime.find(id)?.slot ?: 0,id).joinToString(" "){quote(it)}}.getOrElse{it.toString()}}){Text("预览命令")}
            SelectionContainer{Caption(message)}
        }
    },dismissButton={TextButton(close,enabled=!busy){Text("取消")}},confirmButton={
        TextButton({
            busy=true
            scope.launch{
                runCatching{
                    val cfg=config()
                    val bg=background
                    withContext(Dispatchers.IO){
                        if(cfg.diskPaths!=c.diskPaths)c.diskPaths.zip(paths).filter{it.first.isNotBlank()}.forEach{(src,dst)->tool("disk","branch",src,dst)}
                        if(bg){
                            val patch=JSONObject(cfg.toQemuGzvmJson())
                            patch.remove("name");patch.remove("schemaVersion")
                            val file=File.createTempFile("once-", ".json",ALSApplication.instance.cacheDir)
                            try{file.writeText(patch.toString());tool("start",id,"--once",file.path)}finally{file.delete()}
                        }
                    }
                    if(!bg)start(cfg,id)
                    close()
                }.onFailure{message=it.message.orEmpty();busy=false}
            }
        },enabled=!busy){Text(if(busy)"准备中" else "启动")}
    })
}

@Composable
internal fun PendingDisks(owners:Map<String,List<String>>,refresh:()->Unit){
    var rev by remember{mutableIntStateOf(0)}
    val pending by produceState(emptyList<String>(),rev){
        value=withContext(Dispatchers.IO){
            rootRead("find $alsDir/tmp -maxdepth 1 -type f -name 'once-*.qcow2'").lines()
                .filter{it.matches(Regex("$alsDir/tmp/once-[a-f0-9-]{36}[.]qcow2"))}
        }
    }
    val scope=rememberCoroutineScope()
    var confirm by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    fun finish(path:String,keep:Boolean){
        scope.launch{
            runCatching{
                withContext(Dispatchers.IO){tool("disk",if(keep)"keep-once" else "discard-once",path)}
                rev++;refresh()
            }.onFailure{error=it.message.orEmpty()}
        }
    }
    pending.forEach{p->Panel{
        Caption("临时差分盘 · "+File(p).name)
        if(p in owners)Caption("已有配置引用，请先解除引用") else Row{
            TextButton({finish(p,true)}){Text("保留到磁盘库")}
            TextButton({confirm=p}){Text("丢弃")}
        }
    }}
    if(error.isNotEmpty())Caption(error)
    if(confirm.isNotBlank())AlertDialog({confirm=""},title={Text("丢弃临时写入？")},text={Text(confirm)},confirmButton={TextButton({finish(confirm,false);confirm=""}){Text("丢弃")}},dismissButton={TextButton({confirm=""}){Text("取消")}})
}

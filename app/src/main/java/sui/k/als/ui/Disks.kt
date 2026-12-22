package sui.k.als.ui

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import sui.k.als.R
import sui.k.als.Strip
import sui.k.als.Panel
import sui.k.als.SlowProgress
import sui.k.als.rows

private fun diskOperation(mode:Int,source:String,name:String,size:String,format:String,option:String):String{
    val output="$images/$name.$format"
    rootRead("mkdir -p "+quote(images))
    return when(mode){
        0->sui.k.als.tool("disk","create",output,format,size+"G",*listOf(option).filter{it!="默认"}.toTypedArray())
        1->org.json.JSONArray(sui.k.als.tool("disk","info",source)).rows().mapIndexed{i,node->
            (if(i==0)"当前磁盘" else "上级磁盘 $i")+" · "+node.getString("filename").substringAfterLast('/')+"\n"+diskSummary(node)
        }.joinToString("\n\n")
        2->sui.k.als.tool("disk","convert",source,output,format)
        else->sui.k.als.tool("disk","branch",source,output)
    }
}

@Composable
internal fun DiskTools(initial:String="",back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val modes = listOf(R.string.disk_new, R.string.disk_info, R.string.disk_copy, R.string.disk_overlay)
    var mode by remember { mutableIntStateOf(if(initial.isEmpty())0 else 2) }
    var name by remember { mutableStateOf("") }
    var source by remember { mutableStateOf(initial) }
    var size by remember { mutableStateOf("32") }
    var format by remember { mutableStateOf("qcow2") }
    var result by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val fmt = if (mode == 3) "qcow2" else format
    var option by remember(fmt,mode){mutableStateOf("默认")}
    androidx.activity.compose.BackHandler { if (!running) back() }
    ALSScaffold(stringResource(R.string.tools), onBack = { if (!running) back() }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!running) {
                Strip(listOf("创建","信息","转换","差分"),mode){mode=it;result=""}
                Panel {
                if (mode != 0) {
                    ALSPathField(stringResource(R.string.disk_source), source) { source = it }
                    ImagePicker(iso=false,path = source) { source = it }
                }
                if (mode != 1) {
                    ALSTextField(stringResource(R.string.disk_target), name) { name = it }
                    if (mode == 0) ALSTextField(stringResource(R.string.disk_size), size, numeric = true) { size = it }
                    if (mode != 3) ALSChoiceField("磁盘格式",fmt,listOf("qcow2","raw","vdi","vhdx","vmdk","vpc","qcow","qed","parallels")) { format=it }
                    if(mode==0){
                        val choices=when(fmt){
                            "qcow2"->listOf("cluster_size=16384","cluster_size=65536","cluster_size=262144")
                            "raw"->listOf("preallocation=falloc")
                            "vmdk"->listOf("subformat=monolithicSparse")
                            else->emptyList()
                        }
                        if(choices.isNotEmpty()){
                            val options=listOf("默认")+choices
                            val labels=options.map{when{
                                it.startsWith("cluster_size")->"簇大小 "+it.substringAfter("=").toInt()/1024+" KiB"
                                it.startsWith("preallocation")->"预先分配空间"
                                it.startsWith("subformat")->"单文件动态扩容"
                                else->"默认"
                            }}
                            ALSChoiceField("格式选项",labels[options.indexOf(option)],labels){option=options[labels.indexOf(it)]}
                        }
                    }
                    Text("$images/$name.$fmt", style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.disk_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                }
                val done = stringResource(R.string.disk_done)
                Button(onClick = {
                    running = true
                    result = ""
                    scope.launch {
                        result = withContext(Dispatchers.IO) {
                            runCatching { diskOperation(mode, source, name, size, fmt,option).let{if(mode==1)it else "$images/$name.$fmt"} }
                                .fold({ "$done\n$it" }, { it.message ?: it.toString() })
                        }
                        running = false
                    }
                }, enabled = (mode == 1 || (name.isNotBlank() && '/' !in name && '\n' !in name)) &&
                    (mode == 0 || source.startsWith("/")) && (mode != 0 || (size.toIntOrNull() ?: 0) > 0),
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(modes[mode])) }
            } else {
                SlowProgress()
                Text(stringResource(R.string.disk_wait))
            }
            if (result.isNotEmpty()) Text(result)
        }
    }
}

internal fun diskSummary(node:org.json.JSONObject)=buildString{
    appendLine("文件格式　"+choiceTitle(node.getString("format")))
    appendLine("虚拟容量　"+sui.k.als.bytes(node.getLong("virtual-size")))
    if(node.has("actual-size"))appendLine("实际占用　"+sui.k.als.bytes(node.getLong("actual-size")))
    if(node.has("cluster-size"))appendLine("分配单元　"+sui.k.als.bytes(node.getLong("cluster-size")))
    append("内部快照　"+(node.optJSONArray("snapshots")?.length() ?: 0)+" 个")
}

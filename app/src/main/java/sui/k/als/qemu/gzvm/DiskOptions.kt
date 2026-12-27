package sui.k.als.qemu.gzvm

import androidx.compose.material3.*
import androidx.compose.runtime.*
import org.json.JSONObject
import sui.k.als.ui.*
import sui.k.als.Caption

private val caches=listOf("writeback","writethrough","none","directsync")
private val asyncModes=listOf("auto","threads","io_uring")
private val discards=listOf("auto","ignore","unmap")

data class DiskOptions(
    val scsi:Boolean=false,val readOnly:Boolean=false,val cache:String="writeback",
    val aio:String="auto",val discard:String="auto",val queues:Int=0,val limitMiB:Int=0,
    val ioThreads:Int=1
){
    init {
        require(cache in caches && aio in asyncModes && discard in discards)
        require(queues in 0..64 && limitMiB>=0)
        require(ioThreads == 1 || ioThreads == 2 || ioThreads == 4)
    }
    fun json()=JSONObject().put("scsi",scsi).put("readOnly",readOnly).put("cache",cache)
        .put("aio",aio).put("discard",discard).put("queues",queues).put("limitMiB",limitMiB).put("ioThreads",ioThreads)
    constructor(j:JSONObject):this(j.optBoolean("scsi"),j.optBoolean("readOnly"),j.optString("cache","writeback"),
        j.optString("aio","auto"),j.optString("discard","auto"),j.optInt("queues"),j.optInt("limitMiB"),
        j.optInt("ioThreads",1))
}

internal fun QemuGzvmConfig.options(i:Int)=diskOptions.getOrNull(i) ?: DiskOptions()

@Composable
internal fun DiskSettings(path:String,opt:DiskOptions,iothread:Boolean,change:(DiskOptions)->Unit){
    var expanded by remember(path){mutableStateOf(false)}
    TextButton({expanded=!expanded}){Text(if(expanded)"收起高级设置" else "高级设置 · "+if(opt.scsi)"虚拟 SCSI 控制器" else "虚拟块设备")}
    if(!expanded)return
    ALSSwitchRow("VirtIO SCSI 控制器",checked=opt.scsi){change(opt.copy(scsi=it))}
    if(opt.scsi)Caption("客户机需要 virtio_scsi 驱动")
    if(path.gzvmReadOnlyDisk())Caption("格式仅支持只读") else ALSSwitchRow("只读",checked=opt.readOnly){change(opt.copy(readOnly=it))}
    ALSChoiceField("缓存",opt.cache,caches){change(opt.copy(cache=it))}
    ALSChoiceField("异步 I/O",opt.aio,asyncModes){change(opt.copy(aio=it))}
    ALSChoiceField("释放闲置空间",opt.discard,discards){change(opt.copy(discard=it))}
    ALSChoiceField("队列数 · 0 自动",opt.queues.toString(),listOf("0","1","2","4","8","16","32","64")){change(opt.copy(queues=it.toInt()))}
    if(iothread && !opt.scsi){
        ALSChoiceField("I/O 线程上限",opt.ioThreads.toString(),listOf("1","2","4")){change(opt.copy(ioThreads=it.toInt()))}
        Caption("默认 1 个。并发写入可试用 2 或 4 个，实际数量受队列数和 CPU 数限制。")
    }
    ALSTextField("读写合计 MiB/s · 空白不限",if(opt.limitMiB==0)"" else opt.limitMiB.toString(),numeric=true){
        if(it.isBlank())change(opt.copy(limitMiB=0)) else it.toIntOrNull()?.takeIf{v->v>0}?.let{v->change(opt.copy(limitMiB=v))}
    }
    TextButton({change(DiskOptions())}){Text("恢复磁盘默认值")}
}

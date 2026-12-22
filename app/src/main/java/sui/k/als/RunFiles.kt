package sui.k.als

import java.io.File
import org.json.JSONObject

import sui.k.als.qemu.vm.VMLaunch

internal class RunFiles(val base: File) {
    val system = base.name=="files"
    val legacy = base.extension == "log"
    val run = base.nameWithoutExtension
    val meta = base.resolve("run.json")
    val pin = if (legacy) base.resolveSibling("$run.pin") else base.resolve("pin")
    val note = if (legacy) base.resolveSibling("$run.note") else base.resolve("note")
    val owner = if (legacy) base.resolveSibling("$run.owner").takeIf { it.exists() }?.readText() else base.parentFile!!.name
    val started by lazy { metadata().optLong("started",base.lastModified()) }
    fun metadata() = if (legacy || !meta.exists()) JSONObject() else JSONObject(meta.readText())
    fun channels() = if (legacy) listOf(base) else (if(system) systemLabels else labels).keys.map { base.resolve("$it.log") }
        .filter { it.length()>0 || File(it.path+".1").length()>0 }
    fun parts() = channels().flatMap { listOf(File(it.path+".1"),it) }.filter { it.isFile }
    fun bytes() = parts().sumOf { it.length() }
    fun start(vm: VMLaunch) {
        base.mkdirs()
        val config = JSONObject(vm.configuration)
        val request=base.parentFile!!.resolve("next")
        val mode=if(request.isFile && request.renameTo(base.resolve("capture")))base.resolve("capture").readText() else ""
        val ctx = ALSApplication.instance
        write(JSONObject().put("run",run).put("id",owner).put("name",config.optString("name"))
            .put("version",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("capture",mode).put("started",System.currentTimeMillis()).put("backend",vm.backend.name)
            .put("width",vm.width).put("height",vm.height).put("state","starting"))
        labels.keys.forEach { base.resolve("$it.log").createNewFile() }
    }
    fun update(change: JSONObject.()->Unit) = write(metadata().apply(change))
    private fun write(data: JSONObject) {
        val tmp = File.createTempFile("run",".tmp",base)
        tmp.writeText(data.toString(2))
        android.system.Os.rename(tmp.path,meta.path)
    }
    fun finish(result:String) {
        base.resolve("startup.log").appendText("${System.currentTimeMillis()} I/Manager: $result\n")
        update {
            put("ended",System.currentTimeMillis()).put("result",result)
            put("state",when(result){"Stopped"->"stopped";"Restarting"->"restart";else->"failed"})
        }
    }
    companion object {
        val systemLabels=mapOf("app" to "应用","service" to "常驻服务","native" to "原生库","crash" to "应用崩溃")
        val modes=linkedMapOf("off" to "关闭","boot" to "启动","network" to "网络","io" to "磁盘 I/O","display" to "显示","cpu" to "多核","serial" to "串口输出","kernel" to "内核 GZVM")
        val labels=linkedMapOf("startup" to "启动与退出","qemu" to "虚拟机运行","network" to "网络",
            "storage" to "磁盘与介质","display" to "显示","audio" to "音频","crash" to "崩溃","serial" to "串口","trace" to "跟踪","kernel" to "内核 GZVM")
        fun forVM(vm:VMLaunch)=RunFiles(ALSApplication.instance.filesDir.resolve("logs/${vm.profileId ?: "local"}/${vm.runId}"))
        fun all(files:File):List<RunFiles> {
            val current=files.resolve("logs").listFiles().orEmpty().flatMap { vm ->
                vm.listFiles().orEmpty().filter { it.resolve("run.json").isFile }
            }
            return (current+files.resolve("runs").listFiles().orEmpty().filter { it.extension=="log" }).map(::RunFiles)
        }
    }
}

package sui.k.als

import sui.k.als.ui.su
import android.os.ParcelFileDescriptor
import java.io.File
import kotlin.concurrent.thread

internal class RunCapture(private val run:RunFiles):AutoCloseable {
    private var writer:ParcelFileDescriptor?=null
    private var kernelStart:List<String>?=null

    private fun kernel()=ProcessBuilder(su,"-c","dmesg | grep -i gzvm | tail -n 500").start()
        .inputStream.bufferedReader().use{it.readLines()}

    fun configure(original:Array<String>):Array<String>{
        val mode=run.metadata().optString("capture")
        if(mode=="kernel"){
            kernelStart=kernel()
            return original
        }
        val events=when(mode){
            "boot"->listOf("virtio_blk_handle_read","virtio_gpu_cmd_get_display_info","virtio_pci_mac_read")
            "network"->listOf("virtio_pci_mac_read","virtio_net_mac_set","gzvm_msi_inject")
            "io"->listOf("virtio_blk_req_complete")
            "display"->listOf("virtio_gpu_cmd_get_display_info","virtio_gpu_cmd_set_scanout")
            "cpu"->listOf("gzvm_vcpu_exit","gzvm_interrupted_read")
            "serial"->emptyList()
            else->return original
        }
        val args=original.toMutableList()
        val serial=args.indexOf("mon:stdio")
        if(mode=="serial" && serial<1){
            Log.info("VM","Serial capture skipped: serial disabled")
            return original
        }
        val (input,output)=ParcelFileDescriptor.createPipe()
        writer=output
        val path="/proc/self/fd/"+output.fd
        val channel=if(mode=="serial")"serial" else "trace"
        val file=run.base.resolve("$channel.log")
        thread(name="ALS-$channel",isDaemon=true){
            ParcelFileDescriptor.AutoCloseInputStream(input).bufferedReader().useLines{lines->
                file.bufferedWriter().use{out->
                    var total=0L
                    for(line in lines){
                        if(total>=16*1024*1024)continue
                        val record="${System.currentTimeMillis()} I/$channel: "+line.take(8192)
                        total+=record.toByteArray().size+1
                        if(total>=16*1024*1024)out.appendLine("Capture limit reached") else out.appendLine(record)
                        out.flush()
                    }
                }
            }
        }
        if(mode=="serial"){
            args[serial]="chardev:alsconsole"
            args.addAll(serial-1,listOf("-chardev","stdio,id=alsconsole,mux=on,signal=off,logfile=$path","-mon","chardev=alsconsole,mode=readline"))
        }else{
            val index=args.indexOf("-D")
            if(index>=0)args[index+1]=path else args+=listOf("-D",path)
            events.forEach{args+=listOf("-trace","enable=$it")}
        }
        return args.toTypedArray()
    }
    override fun close(){
        writer?.close()
        kernelStart?.let{prior->
            val added=kernel().filterNot{it in prior}
            val file=run.base.resolve("kernel.log")
            (added.ifEmpty{listOf("No new GZVM kernel messages captured")}).forEach{
                file.appendText("${System.currentTimeMillis()} I/kernel: $it\n")
            }
        }
    }
}

package sui.k.als.qemu.gzvm

import org.json.JSONObject
import sui.k.als.ALSApplication

data class NetLink(val id:String,val name:String,val mode:String,val mtu:Int=1500) {
    init {
        require(mode in listOf("nat","host","isolated") && mtu in 1280..1500 && name.isNotBlank())
    }
    fun json()=JSONObject().put("id",id).put("name",name).put("mode",mode).put("mtu",mtu)
    companion object {
        fun read(o:JSONObject)=NetLink(o.getString("id"),o.getString("name"),o.getString("mode"),o.getInt("mtu"))
    }
}
private val library get()=ALSApplication.instance.getSharedPreferences("connections",0)
internal fun savedLinks()=library.all.values.map{NetLink.read(JSONObject(it as String))}.sortedBy{it.name}
internal fun saveLink(link:NetLink,remove:Boolean=false){
    val editor=library.edit()
    if(remove)editor.remove(link.id) else editor.putString(link.id,link.json().toString())
    editor.apply()
}

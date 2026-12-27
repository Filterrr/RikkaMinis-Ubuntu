package android.content
import java.io.File
open class Context(val filesDir:File){
 val applicationContext get()=this
 val packageName="local.audit"; val cacheDir=File(filesDir,"cache")
 val noBackupFilesDir by lazy {
     File(filesDir, "no_backup").apply { check(mkdirs() || isDirectory) }
 }
 val prefs=SharedPreferences()
 fun getSharedPreferences(name:String,mode:Int)=prefs
 companion object{ const val MODE_PRIVATE=0 }
}
class SharedPreferences {
 private val kv=mutableMapOf<String,String>()
 fun getString(k:String,d:String?)=kv[k]?:d
 fun edit()=this
 fun putString(k:String,v:String):SharedPreferences{kv[k]=v;return this}
 fun remove(k:String):SharedPreferences{kv.remove(k);return this}
 fun apply(){}
}
class Intent(a:String){
 var type=""; var uri:android.net.Uri?=null
 fun putExtra(k:String,v:android.net.Uri){uri=v}
 fun addFlags(i:Int){}
 companion object { const val ACTION_SEND="send";const val EXTRA_STREAM="stream";const val FLAG_GRANT_READ_URI_PERMISSION=1;fun createChooser(intent:Intent,name:String)=intent }
}

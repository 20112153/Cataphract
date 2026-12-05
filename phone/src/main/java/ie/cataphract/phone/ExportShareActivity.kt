package ie.cataphract.phone
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.*

class ExportShareActivity:Activity(){
    private var running=false
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            val pad=(20*resources.displayMetrics.density).toInt()
            setPadding(pad,pad,pad,pad)
        }
        root.addView(TextView(this).apply{text="CATAPHRACT / SOURCE IMPORT";textSize=22f;setTextColor(0xffc977ff.toInt())})
        val status=TextView(this).apply{textSize=16f;setTextColor(0xffedf2f8.toInt())}
        root.addView(status)
        @Suppress("DEPRECATION")
        val uri=if(intent.action==Intent.ACTION_SEND) intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: intent.clipData?.takeIf{it.itemCount==1}?.getItemAt(0)?.uri else null
        val name=uri?.takeIf{it.scheme=="content"}?.let{u->
            runCatching{contentResolver.query(u,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{q->if(q.moveToFirst())q.getString(0) else null}}.getOrNull()
        }
        val safeName=name?.substringAfterLast('/')?.substringAfterLast('\\')?.take(200)
        val valid=uri!=null && uri.scheme=="content" && safeName!=null && (safeName.endsWith(".csv",true)||safeName.endsWith(".zip",true))
        status.text=if(valid)"Import this fitness export?\n"+safeName+"\nThe contents must match a supported source schema. Original files are not changed." else "Share one official MyFitnessPal ZIP or Renpho CSV with Cataphract."
        val import=Button(this).apply{text="Validate and import";isAllCaps=false;isEnabled=valid}
        val close=Button(this).apply{text="Close";isAllCaps=false}
        root.addView(import);root.addView(close)
        close.setOnClickListener{if(!running)finish()}
        import.setOnClickListener{
            if(running||!valid||uri==null||safeName==null)return@setOnClickListener
            running=true;import.isEnabled=false;close.isEnabled=false;status.text="Validating source schema..."
            Thread{
                val result=runCatching{
                    val added=UnifiedExport.discover(applicationContext,uri,safeName,setOf("myfitnesspal","renpho"))
                    val m=HistoricalImports.collect(applicationContext,"myfitnesspal").summary()
                    val r=HistoricalImports.collect(applicationContext,"renpho").summary()
                    (if(added>0)"Import complete." else "This exact export is already saved.")+"\nMyFitnessPal: "+m+"\nRenpho: "+r
                }
                runOnUiThread{
                    running=false
                    if(isDestroyed||isFinishing)return@runOnUiThread
                    status.text=result.getOrElse{"Import rejected: "+(it.message?:it.javaClass.simpleName)}
                    close.isEnabled=true
                    import.isEnabled=result.isFailure
                }
            }.start()
        }
        setContentView(root)
    }
}

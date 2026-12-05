package ie.cataphract.phone
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.*
import java.time.LocalDate

class FreshExportsActivity:Activity(){
    private lateinit var root:LinearLayout
    private lateinit var result:TextView
    private var busy=false
    private val prefs get()=getSharedPreferences("fresh_export_requests",MODE_PRIVATE)
    private fun text(s:String,size:Float=15f):TextView=TextView(this).apply{text=s;textSize=size;setTextColor(0xffedf2f8.toInt());setPadding(0,8,0,8)}
    private fun button(s:String,action:()->Unit){root.addView(Button(this).apply{text=s;isAllCaps=false;minHeight=52;setOnClickListener{if(!busy)action()}})}
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;val pad=(20*resources.displayMetrics.density).toInt();setPadding(pad,pad,pad,pad)}
        root.addView(text("CATAPHRACT / FRESH EXPORTS",23f))
        root.addView(text("Request both source exports for a date range including today. The source apps require their own Export confirmation. Opening an app does not by itself generate a file."))
        root.addView(text("1. MyFitnessPal: More > Nutrition or Progress > export icon > date range > Export. Use your existing account and email. Download the ZIP from the email and share it to Cataphract.",16f))
        button("Request MyFitnessPal export"){launch("myfitnesspal")}
        button("Open official web reports instead"){prefs.edit().putLong("myfitnesspal_launch",System.currentTimeMillis()).apply();runCatching{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.myfitnesspal.com/reports")))}}
        button("Open Gmail for the export link"){
            val i=packageManager.getLaunchIntentForPackage("com.google.android.gm")
            if(i!=null)startActivity(i)else Toast.makeText(this,"Open your email app",Toast.LENGTH_LONG).show()
        }
        root.addView(text("2. Renpho: Body Fat Scale > History (or Trends > History) > Export data > include today > Confirm. Share the CSV to Cataphract, or save it and select it below.",16f))
        button("Request Renpho export"){launch("renpho")}
        button("Select downloaded MyFitnessPal ZIP"){pick(910)}
        button("Select Renpho CSV"){pick(911)}
        button("Scan authorised folders and verify today's records"){check(true)}
        result=text("Checking saved records...",15f);root.addView(result)
        root.addView(text("A record dated today verifies coverage, not that a new export was generated during this session. Original exports are retained. Automatic collection scans folders already authorised to Cataphract.",13f))
        button("Close"){finish()}
        setContentView(ScrollView(this).apply{isFillViewport=true;addView(root)})
    }
    private fun launch(source:String){
        if(SourceDiscovery.open(this,source))prefs.edit().putLong(source+"_launch",System.currentTimeMillis()).apply()
        else Toast.makeText(this,"Source app unavailable",Toast.LENGTH_LONG).show()
    }
    override fun onResume(){super.onResume();if(::result.isInitialized&&!busy)check(false)}
    private fun check(scan:Boolean){
        if(busy)return
        busy=true;result.text=if(scan)"Scanning authorised export files..." else "Checking saved records..."
        Thread{
            val r=runCatching{
                if(scan)SourceDiscovery.scan(applicationContext)
                val today=LocalDate.now().toString()
                listOf("myfitnesspal","renpho").joinToString("\n\n"){key->
                    val h=HistoricalImports.collect(applicationContext,key)
                    val todayCount=h.rows.count{row->row.entries.any{it.key.trim().equals("date",true)&&it.value==today}}
                    val opened=prefs.getLong(key+"_launch",0L)
                    val label=if(key=="myfitnesspal")"MyFitnessPal" else "Renpho"
                    "$label: "+h.summary()+"\nRecords dated "+today+": "+todayCount+
                    (if(todayCount==0)" — waiting for today's export" else " — date coverage available")+
                    (if(opened>0)"\nLast source launch: "+java.time.Instant.ofEpochMilli(opened) else "")
                }
            }
            runOnUiThread{busy=false;if(!isDestroyed&&!isFinishing)result.text=r.getOrElse{"Check failed: "+it.message}}
        }.start()
    }
    private fun pick(code:Int){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),code)}
    @Deprecated("Document picker callback")
    override fun onActivityResult(code:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(code,resultCode,data)
        if(resultCode!=RESULT_OK||code !in listOf(910,911))return
        val u=data?.data?:return
        val key=if(code==910)"myfitnesspal" else "renpho"
        busy=true;result.text="Validating selected file..."
        Thread{
            val r=runCatching{
                val name=contentResolver.query(u,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{q->if(q.moveToFirst())q.getString(0) else null}?:error("Filename unavailable")
                UnifiedExport.discover(applicationContext,u,name,setOf(key))
            }
            runOnUiThread{
                busy=false
                if(isDestroyed||isFinishing)return@runOnUiThread
                if(r.isSuccess)check(false)else result.text="Import rejected: "+r.exceptionOrNull()?.message
            }
        }.start()
    }
}

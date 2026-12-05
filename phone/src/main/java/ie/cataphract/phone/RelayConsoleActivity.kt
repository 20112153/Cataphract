package ie.cataphract.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.AtomicFile
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.time.Instant

object RelayRequests {
    private val allowed=linkedMapOf(
        "sync_fitness" to "Refresh available fitness sources",
        "open_myfitnesspal" to "Open MyFitnessPal",
        "open_renpho" to "Open Renpho Health",
        "open_opengym" to "Open OpenGym",
        "health_settings" to "Open Health Connect settings",
        "workspace" to "Open authorised file workspace",
        "diagnostics" to "Show Cataphract source diagnostics")
    data class Request(val id:String,val action:String,val created:Long)
    fun parse(raw:String,now:Long):Request{
        require(raw.toByteArray(Charsets.UTF_8).size<=4096){"Request too large"}
        val j=JSONObject(raw)
        require(j.keys().asSequence().toSet()==setOf("id","action","created_ms")){"Unexpected request fields"}
        val id=j.getString("id");require(id.matches(Regex("[A-Za-z0-9_-]{8,64}"))){"Invalid request ID"}
        val action=j.getString("action");require(action in allowed){"Unsupported action"}
        val time=j.getLong("created_ms");require(time in (now-600000L)..(now+30000L)){"Request expired"}
        return Request(id,action,time)
    }
    fun label(action:String)=allowed[action]?:error("Unsupported action")
    fun actions()=allowed.keys.toList()
}

class RelayConsoleActivity:Activity(){
    private lateinit var root:LinearLayout
    private lateinit var status:TextView
    private lateinit var requestText:TextView
    private lateinit var approve:Button
    private lateinit var deny:Button
    private var current:RelayRequests.Request?=null
    private var busy=false
    private val green=0xff5effa2.toInt()
    private val purple=0xffc977ff.toInt()
    private val muted=0xffaeb9c4.toInt()
    private fun dp(v:Int)=(v*resources.displayMetrics.density+.5f).toInt()
    private fun dir()=File(filesDir,"relay-workspace").apply{mkdirs()}
    private fun prefs()=getSharedPreferences("relay_console",MODE_PRIVATE)
    private fun text(s:String,n:Float,color:Int=Color.WHITE)=TextView(this).apply{text=s;textSize=n;setTextColor(color);setPadding(0,dp(6),0,dp(6))}
    private fun btn(s:String,run:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;setTextColor(Color.WHITE);minHeight=dp(50)
        background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xff20212a.toInt(),0xff080c13.toInt())).apply{cornerRadius=dp(12).toFloat();setStroke(dp(1),purple)}
        setOnClickListener{run()};root.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
    }
    private fun writeResult(id:String,action:String,state:String,message:String){
        val obj=JSONObject().put("id",id).put("action",action).put("status",state).put("message",message.take(3000)).put("utc",Instant.now().toString())
        val a=AtomicFile(File(dir(),"relay-result.json"));val o=a.startWrite()
        try{o.write(obj.toString(2).toByteArray(Charsets.UTF_8));a.finishWrite(o)}catch(e:Exception){a.failWrite(o);throw e}
        val old=prefs().getString("audit","").orEmpty().lineSequence().filter{it.isNotBlank()}.takeLastSafe(19)
        prefs().edit().putString("audit",(old+obj.toString()).joinToString("\n")).apply()
    }
    private fun Sequence<String>.takeLastSafe(n:Int)=toList().takeLast(n)
    private fun consume(r:RelayRequests.Request){
        val ids=prefs().getStringSet("seen",emptySet()).orEmpty().toMutableSet()
        require(r.id !in ids){"Request already handled"}
        require(ids.size<4096){"Request history full; use local controls"}
        ids.add(r.id)
        check(prefs().edit().putStringSet("seen",ids).commit()){"Cannot persist approval history"}
    }
    private fun inspect(){
        if(busy)return
        current=null
        try{
            val f=File(dir(),"relay-request.json")
            if(!f.isFile){requestText.text="No pending request."}
            else {
                require(f.length() in 1..4096){"Invalid request size"}
                val r=RelayRequests.parse(f.readText(),System.currentTimeMillis())
                require(r.id !in prefs().getStringSet("seen",emptySet()).orEmpty()){"Request already handled"}
                current=r;requestText.text=RelayRequests.label(r.action)+"\nRequest: "+r.id+"\nCreated: "+Instant.ofEpochMilli(r.created)
            }
        }catch(e:Exception){requestText.text="No actionable request: "+e.message}
        approve.isEnabled=current!=null;deny.isEnabled=current!=null
        status.text=SourceSync.status(this)+"\n"+HealthBridge.status(this)
    }
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(16),dp(18),dp(24));background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xff13091e.toInt(),0xff050b0a.toInt(),0xff030408.toInt()))}
        root.addView(text("RELAY // CONTROL",24f,purple))
        root.addView(text("Review requests from your paired RDC laptop. Only the listed app operations are supported. Nothing runs automatically from an incoming file.",14f,muted))
        status=text("",14f,green);root.addView(status)
        requestText=text("",16f);root.addView(requestText)
        btn("Check for paired laptop request"){inspect()}
        approve=btn("Approve displayed request"){val r=current?:return@btn
            AlertDialog.Builder(this).setTitle("Approve Relay action?").setMessage(RelayRequests.label(r.action)).setNegativeButton("Cancel",null).setPositiveButton("Approve"){_,_->handle(r,true)}.show()
        }
        deny=btn("Decline request"){current?.let{handle(it,false)}}
        root.addView(text("LOCAL CONTROLS",13f,purple))
        for(a in RelayRequests.actions())btn(RelayRequests.label(a)){perform(a){result->status.text=result}}
        btn("View last 20 request results"){AlertDialog.Builder(this).setTitle("Relay activity log").setMessage(prefs().getString("audit","No requests handled.")).setPositiveButton("Close",null).show()}
        btn("Back to Relay"){finish()}
        setContentView(ScrollView(this).apply{isFillViewport=true;addView(root)})
        inspect()
    }
    override fun onResume(){super.onResume();if(::requestText.isInitialized&&!busy)inspect()}
    private fun handle(r:RelayRequests.Request,approved:Boolean){
        try{
            val f=File(dir(),"relay-request.json")
            require(f.length() in 1..4096){"Request changed"}
            require(RelayRequests.parse(f.readText(),System.currentTimeMillis())==r){"Request changed; refresh and review again"}
            consume(r);current=null;approve.isEnabled=false;deny.isEnabled=false
            if(!approved){writeResult(r.id,r.action,"declined","Declined on phone");inspect();return}
            writeResult(r.id,r.action,"approved","Approved on phone")
            perform(r.action){msg->runCatching{writeResult(r.id,r.action,"completed",msg)}.onFailure{status.text="Result logging failed: "+it.message};inspect()}
        }catch(e:Exception){status.text="Request not executed: "+e.message}
    }
    private fun perform(action:String,done:(String)->Unit){
        if(busy)return
        try{when(action){
            "sync_fitness"->{
                busy=true;status.text="Refreshing fitness sources..."
                Thread{
                    val result=runCatching{SourceSync.refresh(this,false)}.getOrElse{"Sync failed: "+it.message}
                    runOnUiThread{busy=false;if(!isDestroyed)done(result)}
                }.start()
            }
            "open_myfitnesspal","open_renpho","open_opengym"->{
                val opened=SourceDiscovery.open(this,action.removePrefix("open_"));done(if(opened)"App opened" else "App unavailable")
            }
            "health_settings"->{startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"));done("Health Connect settings opened; permissions require normal Android approval")}
            "workspace"->{startActivity(Intent(this,RelayWorkspaceActivity::class.java));done("Workspace opened")}
            "diagnostics"->done(HealthBridge.status(this)+"\n"+SourceSync.status(this)+"\n"+SourceDiscovery.status(this))
            else->error("Unsupported action")
        }}catch(e:Exception){done("Action failed: "+e.message)}
    }
}

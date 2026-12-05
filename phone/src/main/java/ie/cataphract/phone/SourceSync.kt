package ie.cataphract.phone

import android.app.job.*
import android.content.*
import android.util.AtomicFile
import java.io.File
import java.time.Instant
import org.json.JSONObject
import java.util.concurrent.Executors

object SourceSync {
    private const val JOB=4254
    private const val INTERVAL=60*60*1000L
    private val worker=Executors.newSingleThreadExecutor()
    private val gate=RefreshGate()
    private val keys=linkedMapOf(
        "myfitnesspal_nutrition" to "READ_NUTRITION",
        "renpho_weight" to "READ_WEIGHT",
        "renpho_body_fat" to "READ_BODY_FAT",
        "renpho_lean_mass" to "READ_LEAN_BODY_MASS",
        "google_health_nutrition" to "READ_NUTRITION",
        "google_health_weight" to "READ_WEIGHT",
        "google_health_body_fat" to "READ_BODY_FAT")
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_source_sync",Context.MODE_PRIVATE)
    private fun cache(c:Context)=AtomicFile(File(c.filesDir,"health-connect-snapshot-v1.json"))
    private fun read(c:Context)=runCatching{JSONObject(cache(c).readFully().toString(Charsets.UTF_8))}.getOrDefault(JSONObject())
    private fun save(c:Context,data:JSONObject){
        val bytes=data.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=32*1024*1024){"Health snapshot exceeds 32 MB; export may still be read directly"}
        val f=cache(c);val o=f.startWrite()
        try{o.write(bytes);f.finishWrite(o)}catch(e:Exception){f.failWrite(o);throw e}
    }
    fun schedule(c:Context){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(JOB)==null){
            val result=scheduler.schedule(JobInfo.Builder(JOB,ComponentName(c,SourceSyncJob::class.java)).setPeriodic(INTERVAL).setPersisted(true).setRequiresBatteryNotLow(true).build())
            prefs(c).edit().putBoolean("scheduled",result==JobScheduler.RESULT_SUCCESS).apply()
        }else prefs(c).edit().putBoolean("scheduled",true).apply()
    }
    fun isRefreshing()=gate.active()
    fun status(c:Context):String{
        val p=prefs(c);val last=p.getLong("checked",0)
        return (if(p.getBoolean("scheduled",false))"Auto-sync scheduled hourly (Android may defer)." else "Automatic schedule not registered.")+
            "\n"+(if(last>0)p.getString("status","") +"\nLast attempt: "+Instant.ofEpochMilli(last) else "Waiting for first source check.")
    }
    fun foreground(c:Context,force:Boolean=false,done:()->Unit={}){
        val app=c.applicationContext
        if(!force && !gate.active() && System.currentTimeMillis()-prefs(app).getLong("foreground_checked",0) in 0 until 60_000L){done();return}
        if(!gate.submit(force,done))return
        worker.execute{
            while(true){
                try{refresh(app,false);prefs(app).edit().putLong("foreground_checked",System.currentTimeMillis()).apply()}
                catch(e:Exception){record(app,"Sync failed: "+(e.message?:e.javaClass.simpleName))}
                val completed=gate.complete()?:continue
                completed.forEach{runCatching{it()}}
                break
            }
        }
    }
    private fun record(c:Context,s:String){prefs(c).edit().putLong("checked",System.currentTimeMillis()).putString("status",s).apply()}
    // One writer, atomic snapshots. Never replace a successful source with an access error.
    @Synchronized fun health(c:Context,background:Boolean):JSONObject{
        val old=read(c)
        val current=if(background && !HealthBridge.granted(c,HealthBridge.BACKGROUND))
            JSONObject().put("status","background_permission_missing").put("datasets",JSONObject())
        else HealthBridge.collect(c)
        val now=Instant.now().toString()
        val fresh=current.optJSONObject("datasets")?:JSONObject()
        val previous=old.optJSONObject("datasets")?:JSONObject()
        val effective=JSONObject()
        val durable=JSONObject()
        val history=HealthBridge.granted(c,HealthBridge.HISTORY)
        for((name,permission) in keys){
            if(name.startsWith("google_health_")&&!HealthBridge.googleEnabled(c))continue
            val permitted=HealthBridge.granted(c,HealthBridge.PREFIX+permission)
            val actual=fresh.optJSONObject(name)
            val prior=previous.optJSONObject(name)
            if(!permitted){
                // Do not export cached health records after permission revocation.
                effective.put(name,JSONObject().put("status","permission_missing"))
                continue
            }
            if(actual!=null && actual.optString("status") in setOf("ok","no_records")){
                val a=JSONObject(actual.toString()).put("synced_utc",now).put("history_permission_at_read",history)
                durable.put(name,a);effective.put(name,JSONObject(a.toString()).put("retrieval","fresh"))
            }else{
                val reason=actual?.optString("error")?.takeIf{it.isNotBlank()}?:actual?.optString("status")?:current.optString("status")
                if(prior!=null && prior.optBoolean("history_permission_at_read")==history){
                    durable.put(name,prior)
                    effective.put(name,JSONObject(prior.toString()).put("status","cached_fallback").put("retrieval","cached").put("refresh_error",reason))
                }else effective.put(name,actual?:JSONObject().put("status",current.optString("status")))
            }
        }
        try{save(c,JSONObject().put("datasets",durable).put("updated_utc",now))}
        catch(e:Exception){current.put("cache_error",e.message?:e.javaClass.simpleName)}
        return current.put("datasets",effective).put("sync_attempt_utc",now)
    }
    private fun describe(c:Context,health:JSONObject,gym:Result<JSONObject>):String{
        val ds=health.optJSONObject("datasets")?:JSONObject()
        val m=ds.optJSONObject("myfitnesspal_nutrition")
        val scale=keys.keys.filter{it.startsWith("renpho_")}.mapNotNull{ds.optJSONObject(it)}
        val g=gym.getOrNull()
        fun result(o:JSONObject?):String{
            if(o==null)return health.optString("status")
            val state=o.optString("status")
            return when{
                state=="no_records"&&o.optString("publisher_result")=="no_matching_source_records"->"not published by source (both queries empty)"
                state=="no_records"&&o.optString("publisher_result")=="independent_query_failed"->"no direct records; independent check failed"
                else->state
            }
        }
        return "MFP live: "+(m?.optInt("count")?:0)+" meals ("+result(m)+")"+
            "\nRenpho live: "+scale.sumOf{it.optInt("count")}+" readings ("+scale.joinToString("/") {result(it)}+")"+
            (if(HealthBridge.googleEnabled(c))"\nGoogle Health bridge: "+listOf("nutrition","weight","body_fat").joinToString(" | "){name->val o=ds.optJSONObject("google_health_"+name);name+": "+(o?.optInt("count")?:0)+" ("+result(o)+")"} else "\nGoogle Health bridge: disabled")+
            "\nOpenGym: "+(g?.optJSONArray("workouts")?.length()?:0)+" workouts ("+(g?.optString("phone_export_mode")?:gym.exceptionOrNull()?.message?:"unavailable")+")"+
            "\nMFP export history: "+runCatching{HistoricalImports.collect(c,"myfitnesspal").summary()}.getOrElse{"history check failed"}+
            "\nRenpho export history: "+runCatching{HistoricalImports.collect(c,"renpho").summary()}.getOrElse{"history check failed"}
    }
    fun refresh(c:Context,background:Boolean):String{
        runCatching{SourceDiscovery.scan(c)}
        val h=health(c,background)
        val g=runCatching{OpenGymSync.exportLocal(c)}
        val s=describe(c,h,g)
        record(c,s);return s
    }
    fun forExport(c:Context):Pair<JSONObject,Result<JSONObject>>{
        runCatching{SourceDiscovery.scan(c)}
        val h=health(c,false)
        val g=runCatching{OpenGymSync.exportLocal(c)}
        record(c,describe(c,h,g));return h to g
    }
    @Synchronized fun clearCache(c:Context){cache(c).delete();prefs(c).edit().remove("checked").remove("foreground_checked").remove("status").apply()}
}
class SourceSyncJob:JobService(){
    @Volatile private var generation=0
    override fun onStartJob(params:JobParameters):Boolean{
        val ticket=++generation
        Thread{try{SourceSync.refresh(this,true)}catch(e:Exception){android.util.Log.w("CataphractNexus","Source sync",e)}
        finally{if(ticket==generation)jobFinished(params,false)}}.start()
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{generation++;return true}
}
class SourceSyncBootReceiver:BroadcastReceiver(){
    override fun onReceive(c:Context,i:Intent){
        if(i.action==Intent.ACTION_BOOT_COMPLETED||i.action==Intent.ACTION_MY_PACKAGE_REPLACED){
            SourceSync.schedule(c)
            if(OpenGymSync.prefs(c).contains("folder"))OpenGymSync.schedule(c)
        }
    }
}

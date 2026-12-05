package ie.cataphract.tracker

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.job.JobParameters
import android.content.*
import android.os.*
import android.provider.Settings
import android.content.pm.PackageManager
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.*
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import org.json.JSONObject

object Core {
    const val JOB = 4217
    val profiles = listOf("Daily", "Gym", "Sleep", "Endurance", "Performance")
    fun prefs(c: Context) = c.getSharedPreferences("cataphract", Context.MODE_PRIVATE)
    data class Key(val table: String, val name: String) { override fun toString() = "$table/$name" }
    private val timeout = Key("system", "screen_off_timeout")
    private val bright = Key("system", "screen_brightness_mode")
    private val haptic = Key("system", "haptic_feedback_enabled")
    private val ambient = Key("secure", "ambient_enabled")
    private val tilt = Key("secure", "wake_gesture_enabled")
    private val scales = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale").map { Key("global", it) }
    private val keys = listOf(timeout, bright, haptic, ambient, tilt) + scales
    private fun read(c: Context,k: Key): String? = when(k.table) {
        "system" -> Settings.System.getString(c.contentResolver,k.name)
        "secure" -> Settings.Secure.getString(c.contentResolver,k.name)
        else -> Settings.Global.getString(c.contentResolver,k.name)
    }
    private fun write(c: Context,k: Key,v: String?): Boolean = try {
        val ok = when(k.table) {
            "system" -> Settings.System.putString(c.contentResolver,k.name,v)
            "secure" -> Settings.Secure.putString(c.contentResolver,k.name,v)
            else -> Settings.Global.putString(c.contentResolver,k.name,v)
        }; ok && read(c,k)==v
    } catch(e: Exception) { false }
    @Synchronized fun apply(c: Context, profile: String, manual: Boolean = true): String {
        require(profile in profiles)
        val p = prefs(c)
        if (!p.contains("baseline")) {
            val original = JSONObject()
            keys.forEach { k ->
                try { original.put(k.toString(),read(c,k) ?: JSONObject.NULL) }
                catch(e: Exception) { return "Cannot read ${k.name}; no changes made." }
            }
            if (!p.edit().putString("baseline", original.toString()).commit()) return "Backup failed; no changes made."
        }
        val orig = JSONObject(p.getString("baseline", "{}")!!)
        runCatching { sample(c, true, "before_profile") }
        val values = mutableMapOf<Key,String>()
        values[timeout] = when(profile){ "Endurance","Sleep" -> "5000"; "Gym" -> "20000"; "Performance" -> "15000"; else -> "10000" }
        values[bright] = "1"
        if(profile != "Performance") values[ambient] = "0"
        if(profile in listOf("Endurance","Sleep")) { values[haptic] = "0"; values[tilt] = "0" }
        if(profile != "Sleep") scales.forEach { values[it] = if(profile=="Performance" || profile=="Endurance") "0" else "0.5" }
        else scales.forEach { values[it] = "0" }
        val log = mutableListOf<String>()
        keys.forEach { k ->
            if (!orig.has(k.toString()) || orig.isNull(k.toString())) { log.add("${k.name}: absent, skipped"); return@forEach }
            val target = values[k] ?: orig.getString(k.toString())
            log.add("${k.name}: ${if(write(c,k,target)) "$target (read back)" else "not writable"}")
        }
        p.edit().putString("profile", profile).putString("settingsResult",log.joinToString("\n")).apply()
        if(manual) p.edit().putString("preferred",profile).apply()
        runCatching { sample(c, true, "after_profile") }
        return log.joinToString("\n")
    }
    @Synchronized fun restore(c: Context): String {
        val p = prefs(c); val raw = p.getString("baseline",null) ?: return "No saved baseline."
        runCatching { sample(c, true, "before_restore") }
        p.edit().putBoolean("auto",false).apply()
        val orig = JSONObject(raw); val failures = keys.filter { orig.has(it.toString()) && !orig.isNull(it.toString()) && !write(c,it,orig.getString(it.toString())) }
        if(failures.isEmpty()) p.edit().remove("baseline").putString("profile","Original").putString("preferred","Daily").apply()
        val result = if(failures.isEmpty()) "Original settings restored." else "Retry restore: ${failures.joinToString { it.name }}"
        p.edit().putString("settingsResult",result).apply()
        runCatching { sample(c, true, "after_restore") }
        return result
    }
    data class Battery(val pct: Int,val charging:Boolean,val temp: Double,val current: Int?,val charge: Int?,val plugged:Int,val voltage:Int?)
    fun battery(c: Context): Battery {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE,100) ?: 100
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS,0) ?: 0
        val bm = c.getSystemService(BatteryManager::class.java)
        fun prop(id:Int) = bm.getIntProperty(id).takeUnless { it == Int.MIN_VALUE }
        return Battery(if(level>=0 && scale>0) 100*level/scale else -1,status==BatteryManager.BATTERY_STATUS_CHARGING || status==BatteryManager.BATTERY_STATUS_FULL,(i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1000) ?: -1000)/10.0,prop(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),prop(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER), i?.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1) ?: -1, i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE,-1)?.takeIf { it>0 })
    }
    @Synchronized fun row(c:Context, time:Instant, metric:String, value:String, unit:String, start:Instant?=null) {
        val f = File(c.filesDir,"metrics-v2.csv")
        val clean=value.replace(',', '_').replace('\n',' ').replace('\r',' ')
        val source=if(metric.startsWith("battery_")) "android_battery" else "wear_health_services"
        try {
            if(!f.exists() || f.length()==0L) f.writeText(Archive.DETAIL_HEADER+"\n")
            f.appendText("$time,$metric,$clean,$unit,${start ?: ""},${java.time.ZoneId.systemDefault().id},$source\n")
        } catch(e:java.io.IOException) {
            prefs(c).edit().putString("monitorError","Cannot save metrics: ${e.javaClass.simpleName}").apply(); return
        }
        val p = prefs(c); val old = p.getLong("time_$metric",0)
        if(time.toEpochMilli()>=old) p.edit().putString("latest_$metric",value).putLong("time_$metric",time.toEpochMilli()).apply()
    }
    data class HealthRow(val time:Instant,val metric:String,val value:String,val unit:String,val start:Instant?=null)
    private val recentHealth=object:LinkedHashMap<String,Boolean>(512,0.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<String,Boolean>?)=size>2048}
    @Synchronized fun healthRows(c:Context,rows:List<HealthRow>){
        if(rows.isEmpty())return
        val f=File(c.filesDir,"metrics-v2.csv");val zone=java.time.ZoneId.systemDefault().id
        val unique=rows.distinct().filter{r->!recentHealth.containsKey(r.toString())}
        if(unique.isEmpty())return
        val p=prefs(c)
        try{
            if(!f.exists()||f.length()==0L)f.writeText(Archive.DETAIL_HEADER+"\n")
            f.appendText(unique.joinToString(""){r->"${r.time},${r.metric},${r.value.replace(',','_').replace('\n',' ').replace('\r',' ')},${r.unit},${r.start?:""},$zone,wear_health_services\n"})
            unique.forEach{recentHealth[it.toString()]=true}
            val edit=p.edit()
            unique.groupBy{it.metric}.forEach{(m,group)->val last=group.maxByOrNull{it.time}!!;if(last.time.toEpochMilli()>=p.getLong("time_$m",0))edit.putString("latest_$m",last.value).putLong("time_$m",last.time.toEpochMilli())}
            edit.putLong("lastHealthBatch",System.currentTimeMillis()).remove("monitorError").apply()
            if(unique.any{it.metric=="heart_rate"}&&System.currentTimeMillis()-p.getLong("lastHrFaceUpdate",0)>=60000L){
                p.edit().putLong("lastHrFaceUpdate",System.currentTimeMillis()).apply()
                runCatching{androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester.create(c,ComponentName(c,HeartSource::class.java)).requestUpdateAll()}
            }
        }catch(e:Exception){p.edit().putString("monitorError","Health batch write failed: "+e.javaClass.simpleName).apply();android.util.Log.e("CataphractSentinel","Health batch",e)}
    }

    data class SensorRow(val time:Instant,val metric:String,val value:String,val unit:String)
    @Synchronized fun sensorRows(c:Context,rows:List<SensorRow>){
        val f=File(c.filesDir,"metrics-v2.csv")
        if(!f.exists() || f.length()==0L) f.writeText(Archive.DETAIL_HEADER+"\n")
        val zone=java.time.ZoneId.systemDefault().id
        f.appendText(rows.joinToString("") { r ->
            val clean=r.value.replace(',', '_').replace('\n',' ').replace('\r',' ')
            "${r.time},${r.metric},$clean,${r.unit},,$zone,android_sensor_lab\n"
        })
    }
    @Synchronized fun attributionRows(c:Context, time:Instant, rows:List<Triple<String,String,String>>) {
        val f=File(c.filesDir,"metrics-v2.csv")
        if(!f.exists() || f.length()==0L) f.writeText(Archive.DETAIL_HEADER+"\n")
        val zone=java.time.ZoneId.systemDefault().id
        f.appendText(rows.joinToString("") { (metric,value,unit) ->
            val clean=value.replace(',', '_').replace('\n',' ').replace('\r',' ')
            "$time,$metric,$clean,$unit,,$zone,android_battery_stats\n"
        })
    }
    @Synchronized fun snapshot(c:Context, dir:File) {
        listOf("metrics.csv","metrics-v2.csv","opengym-workouts.json").forEach { name ->
            val f=File(c.filesDir,name); if(f.isFile) f.copyTo(File(dir,name),overwrite=true)
        }
    }
    fun latest(c:Context,metric:String): String {
        val p=prefs(c); val v=p.getString("latest_$metric",null) ?: return "No data"
        val age = (System.currentTimeMillis()-p.getLong("time_$metric",0))/60000
        return "$v (${age.coerceAtLeast(0)}m ago)"
    }
    @Synchronized fun sample(c:Context, force:Boolean=false, reason:String="periodic") {
        val b=battery(c); val p=prefs(c); val now=System.currentTimeMillis()
        val elapsed=SystemClock.elapsedRealtime(); val last=p.getLong("batteryTime",0)
        val lastElapsed=p.getLong("drainElapsed",-1)
        if(b.pct<0) return
        val profile=p.getString("profile","Original") ?: "Original"
        val pm=c.getSystemService(PowerManager::class.java)
        val boot=runCatching { Settings.Global.getInt(c.contentResolver,Settings.Global.BOOT_COUNT,-1) }.getOrDefault(-1)
        val settings=keys.associateWith { k -> runCatching { read(c,k) }.getOrNull() ?: "unknown" }
        val context=listOf(profile,p.getBoolean("health",false),p.getBoolean("auto",false),pm.isPowerSaveMode).joinToString("|")+"|"+settings.values.joinToString("|")
        val oldContext=p.getString("drainContext",null)
        if(!force && context==oldContext && b.plugged==p.getInt("drainPlugged",-1) &&
            boot==p.getInt("drainBoot",-2) && lastElapsed>=0 && elapsed-lastElapsed in 0 until 600000L) return
        val old=p.getInt("batteryPct",-1); val hours=(elapsed-lastElapsed)/3600000.0
        val charge=b.charge?.takeIf { it>0 }
        val oldCharge=p.getInt("drainCharge",-1)
        val valid=boot>=0 && boot==p.getInt("drainBoot",-2) && lastElapsed>=0 &&
            hours in 0.5..12.0 && kotlin.math.abs((now-last)-(elapsed-lastElapsed))<120000 &&
            old in b.pct..100 && b.plugged==0 && !b.charging &&
            p.getInt("drainPlugged",-1)==0 && !p.getBoolean("charging",true) &&
            oldContext==context && (charge==null || oldCharge<=0 || charge<=oldCharge)
        val at=Instant.ofEpochMilli(now)
        fun metric(name:String,value:Any,unit:String="state",start:Instant?=null) =
            row(c,at,"battery_"+name,value.toString(),unit,start)
        metric("percent",b.pct,"percent")
        if(b.temp>-90) metric("temperature",b.temp,"C")
        b.current?.let { metric("current",it,"uA") }
        charge?.let { metric("charge_counter",it,"uAh") }
        b.voltage?.let { metric("voltage",it,"mV") }
        metric("profile",profile); metric("sample_reason",reason)
        metric("plugged",b.plugged); metric("charging",b.charging)
        metric("interactive",pm.isInteractive); metric("power_save",pm.isPowerSaveMode)
        metric("health_logging",p.getBoolean("health",false)); metric("auto_profile",p.getBoolean("auto",false))
        metric("boot_count",boot,"count")
        settings.forEach { (k,v) -> metric("setting_"+k.name,v) }
        val edit=p.edit().putLong("batteryTime",now).putInt("batteryPct",b.pct).putBoolean("charging",b.charging)
            .putLong("drainElapsed",elapsed).putInt("drainBoot",boot).putInt("drainPlugged",b.plugged)
            .putString("drainContext",context).putInt("drainCharge",charge ?: -1)
        if(valid) {
            val start=Instant.ofEpochMilli(last); val rate=(old-b.pct)/hours
            metric("drain_percent_per_hour",rate,"percent/h",start)
            if(charge!=null && oldCharge>0) metric("drain_charge_per_hour",(oldCharge-charge)/hours,"uAh/h",start)
            edit.putFloat("rate",rate.toFloat()).putLong("rateTime",now)
        } else {
            edit.remove("rate").remove("rateTime")
        }
        edit.apply()
    }
    fun schedule(c:Context) {
        val scheduler = c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(JOB)?.intervalMillis!=15*60*1000L) scheduler.schedule(JobInfo.Builder(JOB,ComponentName(c,MonitorJob::class.java)).setPeriodic(15*60*1000L).setPersisted(true).build())
    }
    fun allowed(c:Context,perm:String)=c.checkSelfPermission(perm)==PackageManager.PERMISSION_GRANTED
    private val healthLock = Any()
    fun registerHealth(c:Context,reset:Boolean=false): String = synchronized(healthLock) {
        val p=prefs(c)
        if(!p.getBoolean("health",false)) return@synchronized "Passive logging off"
        try {
            val client=HealthServices.getClient(c).passiveMonitoringClient
            val caps=client.getCapabilitiesAsync().get(20,TimeUnit.SECONDS)
            val supported=caps.supportedDataTypesPassiveMonitoring
            val desired=mutableSetOf<DataType<*,*>>()
            if(allowed(c,"android.permission.ACTIVITY_RECOGNITION")) { desired.add(DataType.STEPS_DAILY); desired.add(DataType.DISTANCE_DAILY); desired.add(DataType.CALORIES_DAILY); desired.addAll(listOf(DataType.STEPS,DataType.DISTANCE,DataType.SPEED,DataType.FLOORS_DAILY,DataType.ELEVATION_GAIN,DataType.ELEVATION_LOSS)) }
            if(allowed(c,"android.permission.BODY_SENSORS") && (Build.VERSION.SDK_INT<33 || allowed(c,"android.permission.BODY_SENSORS_BACKGROUND"))) desired.add(DataType.HEART_RATE_BPM)
            val selected=desired.intersect(supported)
            val activity=allowed(c,"android.permission.ACTIVITY_RECOGNITION") && caps.supportedUserActivityStates.isNotEmpty()
            if(selected.isEmpty() && !activity) {
                client.clearPassiveListenerServiceAsync().get(20,TimeUnit.SECONDS)
                p.edit().remove("registeredBoot").apply()
                "No permitted supported types"
            } else {
                if(reset)runCatching{client.clearPassiveListenerServiceAsync().get(10,TimeUnit.SECONDS)}.onFailure{android.util.Log.w("CataphractSentinel","Clear registration before retry",it)}
                client.setPassiveListenerServiceAsync(PassiveDataService::class.java,PassiveListenerConfig.builder().setDataTypes(selected).setShouldUserActivityInfoBeRequested(activity).build()).get(20,TimeUnit.SECONDS)
                val result = (if(DataType.HEART_RATE_BPM !in selected) "HR not registered; check permissions/capability. " else "")+"Passive: ${selected.joinToString { it.name }}${if(activity) "; activity state" else ""}"
                if(p.getBoolean("health",false)) {
                    p.edit().putLong("registeredBoot",(System.currentTimeMillis()-SystemClock.elapsedRealtime())/60000).apply()
                    result
                } else {
                    client.clearPassiveListenerServiceAsync().get(20,TimeUnit.SECONDS)
                    "Passive logging off"
                }
            }
        } catch(e:Exception) { p.edit().remove("registeredBoot").apply(); "Health registration failed: ${e.javaClass.simpleName}" }
    }
    fun stopHealth(c:Context): String = synchronized(healthLock) {
        if(prefs(c).getBoolean("health",false)) return@synchronized "Logging restarted"
        try {
            HealthServices.getClient(c).passiveMonitoringClient.clearPassiveListenerServiceAsync().get(20,TimeUnit.SECONDS)
            "Logging stopped"
        } catch(e:Exception) { "Local logging stopped; unregister failed: ${e.javaClass.simpleName}. Retry Stop." }
    }
    @Synchronized fun automatic(c:Context) {
        val p=prefs(c); if(!p.getBoolean("auto",false)) return
        val b=battery(c); val pref=p.getString("preferred","Daily") ?: "Daily"; val hour=LocalTime.now().hour
        val target=when { pref=="Gym" || pref=="Performance" -> pref; b.pct in 0..20 && !b.charging -> "Endurance"; hour>=23 || hour<7 -> "Sleep"; else -> pref }
        if(p.getString("profile", "")!=target) apply(c,target,false)
    }
}
class PassiveDataService: PassiveListenerService() {
    override fun onPermissionLost() {
        Core.prefs(this).edit().remove("registeredBoot").putString("healthStatus","Fitness permission lost; grant again.").apply()
    }
    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        val boot=Instant.ofEpochMilli(System.currentTimeMillis()-SystemClock.elapsedRealtime())
        val rows=mutableListOf<Core.HealthRow>()
        fun add(t:Instant,m:String,v:Any,u:String,s:Instant?=null){rows.add(Core.HealthRow(t,m,v.toString(),u,s))}
        dataPoints.getData(DataType.HEART_RATE_BPM).filter{it.value.isFinite()&&it.value>0}.forEach{add(it.getTimeInstant(boot),"heart_rate",it.value,"bpm")}
        dataPoints.getData(DataType.STEPS_DAILY).forEach{add(it.getEndInstant(boot),"steps_daily",it.value,"steps",it.getStartInstant(boot))}
        dataPoints.getData(DataType.DISTANCE_DAILY).forEach{add(it.getEndInstant(boot),"distance_daily",it.value,"m",it.getStartInstant(boot))}
        dataPoints.getData(DataType.CALORIES_DAILY).forEach{add(it.getEndInstant(boot),"calories_daily",it.value,"kcal",it.getStartInstant(boot))}
        dataPoints.getData(DataType.STEPS).forEach{add(it.getEndInstant(boot),"steps_delta",it.value,"steps",it.getStartInstant(boot))}
        dataPoints.getData(DataType.DISTANCE).forEach{add(it.getEndInstant(boot),"distance_delta",it.value,"m",it.getStartInstant(boot))}
        dataPoints.getData(DataType.SPEED).forEach{add(it.getTimeInstant(boot),"speed",it.value,"m/s")}
        dataPoints.getData(DataType.FLOORS_DAILY).forEach{add(it.getEndInstant(boot),"floors_daily",it.value,"floors",it.getStartInstant(boot))}
        dataPoints.getData(DataType.ELEVATION_GAIN).forEach{add(it.getEndInstant(boot),"elevation_gain_delta",it.value,"m",it.getStartInstant(boot))}
        dataPoints.getData(DataType.ELEVATION_LOSS).forEach{add(it.getEndInstant(boot),"elevation_loss_delta",it.value,"m",it.getStartInstant(boot))}
        Core.healthRows(this,rows)
    }

    override fun onUserActivityInfoReceived(info: UserActivityInfo) {
        Core.row(this,info.stateChangeTime,"activity_state",info.userActivityState.toString().replace(',', '_'),"state")
    }
}
class MonitorJob: JobService() {
    @Volatile private var generation=0
    override fun onStartJob(params: JobParameters):Boolean {
        val ticket=++generation
        Thread {
            try {
                Sentinel.check(this)
                val p=Core.prefs(this); val now=System.currentTimeMillis()
                runCatching{Core.sample(this);Core.automatic(this)}.onFailure{android.util.Log.w("CataphractSentinel","Power profile",it)}
                if(now-p.getLong("optionalJobAt",0)>=3600000L){
                    p.edit().putLong("optionalJobAt",now).apply()
                    runCatching{PowerAttribution.collect(this)}.onFailure{android.util.Log.w("CataphractSentinel","Battery attribution",it)}
                    runCatching{OpenGymImport.sync(this)}.onFailure{android.util.Log.w("CataphractSentinel","OpenGym sync",it)}

                }
                runCatching{IntelligenceCache.refresh(this)}.onFailure{android.util.Log.w("CataphractSentinel","Intel cache",it)}
                val lastFeed=p.getString("anomalyFeedStatus","").orEmpty()
                val interval=if(lastFeed.startsWith("Anomaly snapshot queued")||lastFeed=="No new records")3600000L else 900000L
                if(now-p.getLong("anomalyFeedAt",0)>=interval){
                    p.edit().putLong("anomalyFeedAt",now).apply()
                    val feed=runCatching{AnomalyFeed.send(this)}.getOrElse{it.javaClass.simpleName+": "+it.message}
                    p.edit().putString("anomalyFeedStatus",feed).apply()
                    android.util.Log.i("CataphractSentinel",feed)
                }
            } catch(e:Exception) {
                Core.prefs(this).edit().putString("monitorError",e.javaClass.simpleName).apply()
            } finally { if(ticket==generation) jobFinished(params,false) }
        }.start(); return true
    }
    override fun onStopJob(params:JobParameters):Boolean { generation++; return true }
}

package ie.cataphract.tracker

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import java.io.File
import java.util.Locale
import kotlin.math.min

class MainActivity: Activity() {
    private val green=Color.rgb(116,224,174)
    private val dim=Color.rgb(174,190,181)
    private var page: LinearLayout?=null
    private var boot: BootView?=null
    private var destroyed=false
    private var info: TextView?=null
    private var status: TextView?=null
    private val handler=Handler(Looper.getMainLooper())
    private val update=object: Runnable { override fun run() { if(!destroyed && page!=null){ refresh(); handler.postDelayed(this,10000) } } }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        Core.prefs(this).edit().putBoolean("health",true).apply(); runCatching { Core.schedule(this) }; Thread { Sentinel.check(this); Core.sample(this); IntelligenceCache.request(this) }.start()
        Thread { runCatching { PowerAttribution.collect(this) } }.start()
        showBoot()
    }
    override fun onResume(){ super.onResume(); Thread { Sentinel.check(this) }.start(); handler.removeCallbacks(update); if(page!=null) handler.post(update) }
    override fun onPause(){ handler.removeCallbacks(update); super.onPause() }
    override fun onDestroy(){ destroyed=true; handler.removeCallbacksAndMessages(null); super.onDestroy() }
    private fun dp(x:Int)=(x*resources.displayMetrics.density).toInt()
    private fun showBoot(){
        page=null; handler.removeCallbacks(update)
        val b=BootView(); b.keepScreenOn=true; boot=b; setContentView(b)
        handler.postDelayed({ if(!destroyed && boot===b) dashboard() },4250)
    }
    inner class BootView: View(this@MainActivity) {
        private val purple=Color.rgb(184,124,255)
        private val emblem=BitmapFactory.decodeResource(resources,R.drawable.startup_emblem)
        private val start=SystemClock.uptimeMillis()
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        private val battery=Core.battery(this@MainActivity).pct>=0
        private val sensors=getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_ACCELEROMETER)!=null
        init { contentDescription="System Cataphract Online. Battery ${if(battery) "operational" else "unknown"}. Processing operational. Sensors ${if(sensors) "operational (hardware detected)" else "unknown"}."; setOnClickListener { dashboard() } }
        private fun blendBootColor(f:Float):Int = Color.rgb((116+(184-116)*f).toInt(),(224+(124-224)*f).toInt(),(174+(255-174)*f).toInt())
        override fun onDraw(c:Canvas){
            c.drawColor(Color.BLACK); val sz=min(width,height).toFloat(); if(sz<=0) return
            c.save(); c.translate((width-sz)/2,(height-sz)/2); c.scale(sz/450,sz/450)
            val elapsed=(SystemClock.uptimeMillis()-start)/1000f
            if(elapsed<1f){
                val reveal=min(elapsed/.78f,1f)
                c.save(); c.clipRect(85f,85f,365f,85f+280f*reveal)
                paint.style=Paint.Style.FILL; paint.isFilterBitmap=true; paint.color=Color.WHITE
                c.drawBitmap(emblem,null,RectF(85f,85f,365f,365f),paint)
                c.restore(); c.restore(); postInvalidateOnAnimation(); return
            }
            val t=elapsed-1f
            paint.style=Paint.Style.STROKE; paint.strokeWidth=2f; paint.color=0xff204b3e.toInt(); c.drawCircle(225f,225f,207f,paint)
            paint.strokeWidth=5f; paint.color=blendBootColor(min(t/1.7f,1f)); c.drawArc(18f,18f,432f,432f,-90f,360*min(t/1.7f,1f),false,paint)
            paint.strokeWidth=1f; paint.color=0xff286b50.toInt(); c.drawLine(75f,210f,375f,210f,paint)
            fun txt(s:String,y:Float,size:Float,color:Int,bold:Boolean=false){ paint.style=Paint.Style.FILL; paint.color=color; paint.textSize=size; paint.typeface=Typeface.create("monospace",if(bold)Typeface.BOLD else Typeface.NORMAL); paint.textAlign=Paint.Align.CENTER; c.drawText(s,225f,y,paint) }
            txt("System",124f,25f,purple,true); txt("Cataphract",162f,42f,green,true); txt(if(t>=1.7f)"Online" else "INITIALISING",193f,25f,if(t>=1.7f)purple else green,true)
            val checks=listOf("BATTERY" to battery,"PROCESSING" to true,"SENSORS" to sensors)
            checks.forEachIndexed { i,(name,ok) ->
                val ready=t>=0.45f+i*.42f
                val y=253f+i*35f
                val state=if(!ready) "CHECKING" else if(ok) "OPERATIONAL" else "UNKNOWN"
                paint.style=Paint.Style.FILL; paint.textSize=17f; paint.typeface=Typeface.MONOSPACE; paint.textAlign=Paint.Align.LEFT
                val prefix="$name  "; val left=225f-paint.measureText(prefix+state)/2f
                paint.color=green; c.drawText(prefix,left,y,paint)
                paint.color=if(ready && ok)purple else dim; c.drawText(state,left+paint.measureText(prefix),y,paint)
            }
            txt(if(t<1.7f) "INITIALISING" else if(battery && sensors) "SYSTEM READY" else "CHECK STATUS",374f,13f,if(t>=1.7f && battery && sensors)purple else dim); c.restore()
            if(t<3.3f) postInvalidateOnAnimation()
        }
    }
    private fun text(parent:LinearLayout, value:String, size:Float=12f, color:Int=dim):TextView {
        return TextView(this).apply { text=value; textSize=size; setTextColor(color); gravity=Gravity.CENTER; setPadding(0,dp(3),0,dp(3)); parent.addView(this) }
    }
    private fun button(parent:LinearLayout, label:String, action:()->Unit) {
        val b=Button(this).apply { text=label; isAllCaps=false; textSize=12f; setTextColor(green); backgroundTintList=ColorStateList.valueOf(0xff18352b.toInt()); setOnClickListener { action() } }
        parent.addView(b,LinearLayout.LayoutParams(-1,-2))
    }
    private fun dashboard(){
        boot?.keepScreenOn=false; boot=null
        val scroll=ScrollView(this).apply { isFillViewport=true; setBackgroundColor(Color.BLACK) }
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(23),dp(28),dp(23),dp(30)) }
        scroll.addView(root); setContentView(scroll); page=root
        text(root,"CATAPHRACT",19f,green)
        info=text(root,"",12f,Color.WHITE)
        status=text(root,"",11f,dim)
        text(root,"POWER PROFILES",13f,green)
        Core.profiles.forEach { profile -> button(root,profile){
            val log=Core.apply(this,profile); refresh(); showReport(profile,log)
        } }
        button(root,"Restore original settings"){ showReport("Restore",Core.restore(this)); refresh() }
        button(root,"Automatic profiles"){ val p=Core.prefs(this); val on=!p.getBoolean("auto",false); p.edit().putBoolean("auto",on).apply(); if(on) Core.automatic(this); refresh(); Toast.makeText(this,if(on)"Auto on (hourly checks)" else "Auto off",Toast.LENGTH_SHORT).show() }
        text(root,"FITNESS & DIAGNOSTICS",13f,green)
        button(root,"Fitness sensor lab"){ startActivity(Intent(this,FitnessLab::class.java)) }
        button(root,"Grant fitness permissions"){ requestFitness() }
        button(root,"Repair monitoring"){ Thread { val result=Sentinel.check(this,true); runOnUiThread { if(!destroyed) showReport("SENTINEL",result) } }.start() }
        button(root,"Battery drain monitor"){ batteryReport() }
        button(root,"Top battery consumers"){ powerReport() }
        button(root,"Toggle power attribution"){
            val p=Core.prefs(this); val on=!p.getBoolean("attributionEnabled",true)
            p.edit().putBoolean("attributionEnabled",on).apply()
            Toast.makeText(this,if(on)"Attribution enabled" else "Attribution paused",Toast.LENGTH_SHORT).show()
        }
        button(root,"Hardware diagnostics"){ hardware() }
        button(root,"Last settings report"){ showReport("Settings",Core.prefs(this).getString("settingsResult","No profile applied")!!) }
        button(root,"Sync anomaly snapshot"){ Thread { val result=runCatching{AnomalyFeed.send(this)}.getOrElse{it.message?:it.javaClass.simpleName};Core.prefs(this).edit().putString("anomalyFeedStatus",result).apply();runOnUiThread{if(!destroyed)showReport("ANOMALY",result)} }.start() }
        button(root,"Send fitness to phone"){ sendToPhone() }
        button(root,"Clear queued phone export"){ clearQueuedExport() }
        button(root,"Display / radios / notifications"){ openSettings(Settings.ACTION_SETTINGS) }
        button(root,"Replay startup"){ showBoot() }
        text(root,"Logging is local until you send an export.\nGym profile does not modify GPS or sensors.",10f)
        refresh(); handler.removeCallbacks(update); handler.postDelayed(update,10000)
    }
    private fun refresh(){
        val p=Core.prefs(this); val b=Core.battery(this)
        val rate=p.getFloat("rate",-1f); val recent=System.currentTimeMillis()-p.getLong("rateTime",0)<4*3600000L
        val estimate=if(rate>0 && recent && !b.charging && b.pct>=0) String.format(Locale.US,"%.1f%%/h | ~%.0fh left",rate,b.pct/rate) else "Drain: collecting samples"
        info?.text="${if(b.pct>=0)"${b.pct}%" else "--"}${if(b.charging)" charging" else ""}\n$estimate\nProfile: ${p.getString("profile","Original")}\nAuto: ${if(p.getBoolean("auto",false))"ON" else "OFF"}\n\nHR: ${Core.latest(this,"heart_rate")}\nSteps: ${Core.latest(this,"steps_daily")}\nDistance m: ${Core.latest(this,"distance_daily")}\nCalories: ${Core.latest(this,"calories_daily")}\nActivity: ${Core.latest(this,"activity_state")}"
        status?.text=Sentinel.status(this) + (p.getString("monitorError",null)?.let { "\nMonitor error: $it" } ?: "")
    }
    private fun showReport(title:String, body:String){
        val scroll=ScrollView(this); val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(23),dp(25),dp(23),dp(25)); setBackgroundColor(Color.BLACK) }
        scroll.addView(root); page=null; handler.removeCallbacks(update); setContentView(scroll)
        text(root,title,16f,green); text(root,body,11f,Color.WHITE); button(root,"Back"){ dashboard() }
    }
    private fun powerReport(){
        showReport("Power attribution","Reading Android battery estimates…")
        Thread {
            val report=runCatching { PowerAttribution.collect(this,true) }.getOrElse { "Unavailable: "+it.javaClass.simpleName }
            runOnUiThread { if(!destroyed && page==null) showReport("Top consumers",report) }
        }.start()
    }
    private fun batteryReport(){
        runCatching { Core.sample(this) }
        val p=Core.prefs(this); val b=Core.battery(this)
        val rate=p.getFloat("rate",-1f)
        val recent=System.currentTimeMillis()-p.getLong("rateTime",0) in 0..14400000L
        val estimate=if(rate>=0 && recent && b.plugged==0) String.format(Locale.US,"%.2f %%/h",rate) else "Collecting comparable unplugged samples"
        val body=listOf("Profile: "+p.getString("profile","Original"),
            "Battery: "+b.pct+"%", "Drain: "+estimate,
            "Current: "+(b.current?.let { "$it uA" } ?: "unsupported"),
            "Charge: "+(b.charge?.takeIf { it>0 }?.let { "$it uAh" } ?: "unsupported"),
            "Last sample: "+Core.latest(this,"battery_percent"),
            "Hourly best-effort logging; profile changes also recorded.",
            "Compare Original and Endurance over similar 24-48h periods.",
            "Send fitness to phone includes battery data. Rates are whole-watch estimates, not per-setting power measurements.")
        showReport("Battery drain",body.joinToString("\n"))
    }
    private fun hardware(){
        val b=Core.battery(this); val mem=ActivityManager.MemoryInfo(); getSystemService(ActivityManager::class.java).getMemoryInfo(mem)
        val sm=getSystemService(SensorManager::class.java)
        val lines=listOf("${Build.MANUFACTURER} ${Build.MODEL}","Android API ${Build.VERSION.SDK_INT}","CPU cores: ${Runtime.getRuntime().availableProcessors()}","RAM available: ${mem.availMem/1048576} / ${mem.totalMem/1048576} MB","Battery temp: ${if(b.temp>-90)"${b.temp} C" else "unknown"}","Instant current: ${b.current?.let { "$it uA" } ?: "unsupported"}","Charge counter: ${b.charge?.let { "$it uAh" } ?: "unsupported"}","Sensors exposed:") + sm.getSensorList(Sensor.TYPE_ALL).map { it.name }
        showReport("Hardware",lines.joinToString("\n"))
    }
    private fun requestFitness(){
        val needed=listOf(Manifest.permission.BODY_SENSORS,Manifest.permission.ACTIVITY_RECOGNITION).filterNot { Core.allowed(this,it) }
        if(needed.isNotEmpty()){ requestPermissions(needed.toTypedArray(),10); return }
        if(Build.VERSION.SDK_INT>=33 && !Core.allowed(this,Manifest.permission.BODY_SENSORS_BACKGROUND)){
            requestPermissions(arrayOf(Manifest.permission.BODY_SENSORS_BACKGROUND),11); return
        }
        Toast.makeText(this,"Permissions granted; logging automatic",Toast.LENGTH_SHORT).show()
    }
    private fun startLogging(){
        val p=Core.prefs(this); p.edit().remove("registeredBoot").putBoolean("health",true).putString("healthStatus","Registering...").apply(); refresh()
        Thread {
            val result=Core.registerHealth(this)
            if(p.getBoolean("health",false)) p.edit().putString("healthStatus",result).apply(); runOnUiThread { if(!destroyed) refresh() }
        }.start()
    }
    private fun sendToPhone(){
        android.app.AlertDialog.Builder(this).setTitle("Send fitness and battery data?")
            .setMessage("Transfers private health data to the matching Cataphract Android app via Google Play services. Bluetooth preferred; encrypted cloud routing may occur. Existing Xiaomi private history is not included.")
            .setNegativeButton("Cancel",null).setPositiveButton("Send") { _,_ ->
                showReport("Export","Preparing snapshot… Keep phone connected.")
                Thread { val msg=runCatching { PhoneExport.queue(this) }.getOrElse { "Export failed: ${it.message ?: it.javaClass.simpleName}" }; runOnUiThread { if(!destroyed) showReport("Phone export",msg) } }.start()
            }.show()
    }
    private fun clearQueuedExport(){
        Thread { val msg=runCatching { PhoneExport.clear(this); "Queued export removed. Files already saved on your phone remain." }.getOrElse { "Could not clear export: ${it.message}" }; runOnUiThread { if(!destroyed)showReport("Phone export",msg) } }.start()
    }
    private fun openSettings(action:String){ runCatching { startActivity(Intent(action)) }.onFailure { Toast.makeText(this,"Settings unavailable",Toast.LENGTH_SHORT).show() } }
}

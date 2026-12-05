package ie.cataphract.tracker
import android.content.*
import android.os.*
import android.app.job.*
import android.util.Log
import java.time.Instant
import java.util.concurrent.TimeUnit
import androidx.health.services.client.HealthServices

object Sentinel {
 private const val PERIOD=15*60*1000L
 @Synchronized fun check(c:Context,force:Boolean=false):String {
  val p=Core.prefs(c); val now=System.currentTimeMillis()
  p.edit().putBoolean("health",true).putLong("sentinelCheck",now).apply()
  val permitted=Core.allowed(c,"android.permission.BODY_SENSORS") && (Build.VERSION.SDK_INT<33 || Core.allowed(c,"android.permission.BODY_SENSORS_BACKGROUND"))
  val boot=(now-SystemClock.elapsedRealtime())/60000
  val registered=kotlin.math.abs(p.getLong("registeredBoot",-100)-boot)<=2
  val t=p.getLong("time_heart_rate",0); val stale=t==0L || now-t>30*60000L
  val attempt=p.getLong("sentinelAttempt",0)
  if(!force && registered && permitted && !stale) return status(c)
  if(!force && registered && stale && Core.battery(c).charging)return status(c)
  if(!force && now-attempt in 0 until PERIOD)return status(c)
  p.edit().putLong("sentinelAttempt",now).apply()
  if(registered && stale && permitted){
   runCatching{HealthServices.getClient(c).passiveMonitoringClient.flushAsync().get(8,TimeUnit.SECONDS)}
   if(!force && now-p.getLong("time_heart_rate",0)<30*60000L)return status(c)
  }
  val result=Core.registerHealth(c,force || (registered && stale && permitted && !Core.battery(c).charging))
  p.edit().putString("healthStatus",result).putInt("sentinelAttempts",p.getInt("sentinelAttempts",0)+1).apply()
  Log.i("CataphractSentinel",result)
  return status(c)
 }
 fun status(c:Context):String{
  val p=Core.prefs(c);val t=p.getLong("time_heart_rate",0);val now=System.currentTimeMillis()
  val age=if(t==0L)"No HR received" else "HR age: "+((now-t).coerceAtLeast(0)/60000)+" min"
  val state=when{!Core.allowed(c,"android.permission.BODY_SENSORS") || (Build.VERSION.SDK_INT>=33&&!Core.allowed(c,"android.permission.BODY_SENSORS_BACKGROUND"))->"HR permission required";t==0L||now-t>30*60000L->"HR stale / awaiting data (may be off wrist or batched)";else->"HR received recently"}
  return "$state\n$age\nRegistration attempts: "+p.getInt("sentinelAttempts",0)+"\nLast check: "+p.getLong("sentinelCheck",0).takeIf{it>0}?.let{Instant.ofEpochMilli(it)}+"\n"+p.getString("healthStatus","Awaiting registration")+"\nPhone snapshot: "+p.getString("anomalyFeedStatus","Not yet queued")
 }
}
class SentinelBoot:BroadcastReceiver(){
 override fun onReceive(c:Context,i:Intent){
  Core.schedule(c)
  val scheduler=c.getSystemService(JobScheduler::class.java);scheduler.schedule(JobInfo.Builder(4218,ComponentName(c,MonitorJob::class.java)).setMinimumLatency(1000).setOverrideDeadline(60000).build())
 }
}

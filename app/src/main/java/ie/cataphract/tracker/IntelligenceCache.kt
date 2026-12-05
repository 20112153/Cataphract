package ie.cataphract.tracker
import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.time.Instant
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object IntelligenceCache {
 private val running=AtomicBoolean(false)
 private val executor=Executors.newSingleThreadExecutor()
 private fun file(c:Context)=File(c.filesDir,"intel-cache-v1.json")
 fun request(c:Context){val app=c.applicationContext;if(running.compareAndSet(false,true))executor.execute{try{compute(app)}finally{running.set(false)}}}
 fun refresh(c:Context){request(c)}
 private fun compute(c:Context){
  try{
   val f=File(c.filesDir,"metrics-v2.csv")
   val j=Intelligence.summary(f)
   val atomic=AtomicFile(file(c));val stream=atomic.startWrite()
   try{stream.write(j.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}catch(e:Exception){atomic.failWrite(stream);throw e}
   Core.prefs(c).edit().remove("intelError").apply()
   listOf(RecoverySource::class.java,FatigueSource::class.java,CardioSource::class.java,HeartSource::class.java).forEach{
    runCatching{androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester.create(c,android.content.ComponentName(c,it)).requestUpdateAll()}
   }
  }catch(e:Exception){Core.prefs(c).edit().putString("intelError",e.javaClass.simpleName+": "+e.message).apply();Log.e("CataphractSentinel","Intel calculation",e)}
 }
 // Export must never trigger a second expensive full-history calculation.
 fun exportSnapshot(c:Context):JSONObject{
  val j=runCatching{JSONObject(AtomicFile(file(c)).readFully().toString(Charsets.UTF_8))}.getOrNull()
  return if(j==null)JSONObject().put("cache_status","unavailable").put("note","Raw metrics are included; compute intelligence on the phone or during normal background refresh.")
  else j.put("cache_status","cached_for_export").put("note","Summary is from generated_at, not necessarily the latest raw records. Raw metrics remain authoritative.")
 }
 fun read(c:Context):JSONObject{
  val j=runCatching{JSONObject(AtomicFile(file(c)).readFully().toString(Charsets.UTF_8))}.getOrNull()
  if(j==null || runCatching{java.time.Duration.between(Instant.parse(j.optString("generated_at")),Instant.now()).toMinutes()>15}.getOrDefault(true))request(c)
  return (j?:JSONObject()).put("diagnostics",Sentinel.status(c)).put("cache_status",if(j==null)"Calculating local summary; retry shortly" else "Cached "+j.optString("generated_at")).put("intel_error",Core.prefs(c).getString("intelError",""))
 }
}
class HeartSource:androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService(){
 private fun make(v:String,validUntil:Instant?=null):androidx.wear.watchface.complications.data.ComplicationData{
  val text=androidx.wear.watchface.complications.data.PlainComplicationText.Builder(v).build()
  val b=androidx.wear.watchface.complications.data.LongTextComplicationData.Builder(text,text)
  if(validUntil!=null)b.setValidTimeRange(androidx.wear.watchface.complications.data.TimeRange.between(Instant.now(),validUntil))
  b.setTapAction(android.app.PendingIntent.getActivity(this,511,android.content.Intent(this,MainActivity::class.java),android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT));return b.build()
 }
 override fun getPreviewData(type:androidx.wear.watchface.complications.data.ComplicationType)=make("--")
 override suspend fun onComplicationRequest(request:androidx.wear.watchface.complications.datasource.ComplicationRequest):androidx.wear.watchface.complications.data.ComplicationData?{
  val p=Core.prefs(this);val age=System.currentTimeMillis()-p.getLong("time_heart_rate",0)
  return if(age in 0 until 300000L)make(p.getString("latest_heart_rate","--")?.toDoubleOrNull()?.toInt()?.toString()?:"--",Instant.ofEpochMilli(p.getLong("time_heart_rate",0)+300000L)) else make("--")
 }
}
class OpenGymShortcut:android.app.Activity(){
 override fun onCreate(b:android.os.Bundle?){super.onCreate(b)
  val i=packageManager.getLaunchIntentForPackage("ch.duartesantos.opengym")?:android.content.Intent().setClassName("ch.duartesantos.opengym","ch.duartesantos.opengym.wear.MainActivity")
  runCatching{startActivity(i)}.onFailure{android.widget.Toast.makeText(this,"OpenGym unavailable: "+it.javaClass.simpleName,android.widget.Toast.LENGTH_LONG).show()};finish()
 }
}

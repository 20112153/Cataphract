package ie.cataphract.phone
import android.content.*
import android.app.job.*
import android.util.AtomicFile
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.security.MessageDigest
import org.json.*
import kotlin.math.*
import java.util.Locale

object AnomalyStore{
 private fun file(c:Context)=AtomicFile(File(c.filesDir,"anomaly-review-v1.json"))
 private fun read(c:Context):JSONObject=try{JSONObject(file(c).readFully().toString(Charsets.UTF_8))}catch(e:java.io.FileNotFoundException){JSONObject().put("events",JSONObject())}
 private fun save(c:Context,o:JSONObject){val a=file(c);val out=a.startWrite();try{out.write(o.toString().toByteArray(Charsets.UTF_8));a.finishWrite(out)}catch(e:Exception){a.failWrite(out);throw e}}
 @Synchronized fun snapshot(c:Context):JSONObject=read(c)
 @Synchronized fun review(c:Context,id:String,decision:String,reason:String,note:String){
  require(decision in setOf("pending","recorded","dismissed"));val s=read(c);val e=s.getJSONObject("events").getJSONObject(id)
  val history=e.optJSONArray("review_history")?:JSONArray()
  history.put(JSONObject().put("at",System.currentTimeMillis()).put("decision",decision).put("reason",reason).put("note",note.take(2000)))
  e.put("review_history",history).put("decision",decision).put("reason",reason).put("note",note.take(2000))
  save(c,s)
 }
 @Synchronized fun ingest(c:Context,events:List<JSONObject>,created:Long){
  val s=read(c);val all=s.getJSONObject("events")
  for(e in events){
   val id=e.getString("id");val old=all.optJSONObject(id)
   if(old==null){e.put("decision","pending");all.put(id,e)}
   else if(old.optString("decision","pending")=="pending"){
    for(k in listOf("decision","reason","note","review_history"))if(old.has(k))e.put(k,old.get(k))
    all.put(id,e)
   }
  }
  s.put("schema",1).put("last_analysis",System.currentTimeMillis()).put("last_feed",max(created,s.optLong("last_feed")))
  save(c,s)
 }
 fun events(s:JSONObject):List<JSONObject>{val o=s.optJSONObject("events")?:return emptyList();return o.keys().asSequence().mapNotNull{o.optJSONObject(it)}.toList()}
 private fun group(e:JSONObject)=e.optString("kind")+"|"+e.optString("direction")+"|"+e.optString("key")
 fun relevance(e:JSONObject,all:List<JSONObject>):Double{
  var accepted=0;var dismissed=0
  for(r in all){if(group(r)!=group(e))continue
   if(r.optString("decision")=="recorded" && r.optString("reason")!="Measurement error")accepted++
   if(r.optString("decision")=="dismissed"&&r.optString("reason") in setOf("Expected in context","Not relevant"))dismissed++
  }
  return ((accepted-dismissed)/(accepted+dismissed+4.0)).coerceIn(-0.75,0.75)
 }
 fun display(c:Context,tab:String,includeDeferred:Boolean=false):List<JSONObject>{
  val all=events(snapshot(c))
  return all.filter{e->e.optString("decision","pending")==tab && (tab!="pending"||includeDeferred||e.optString("kind") in setOf("Heart rate deviation","Cardio HR deviation","Quiet HR deviation")||e.optDouble("robust_score")>=4.5||relevance(e,all)>-0.35)}
   .sortedWith(compareByDescending<JSONObject>{if(tab=="pending")it.optDouble("robust_score",0.0)+relevance(it,all)*2 else 0.0}.thenByDescending{it.optLong("start")})
 }
}
object AnomalySync {
 const val PATH="/cataphract/anomaly/v1"
 private const val JOB=4252
 private const val QUICK=4253
 fun prefs(c:Context)=c.getSharedPreferences("anomaly_sync",Context.MODE_PRIVATE)
 fun schedule(c:Context,quick:Boolean=false){
  val scheduler=c.getSystemService(JobScheduler::class.java)
  if(scheduler.getPendingJob(JOB)==null)scheduler.schedule(JobInfo.Builder(JOB,ComponentName(c,AnomalyJob::class.java)).setPeriodic(60*60*1000L).setPersisted(true).build())
  if(quick && scheduler.getPendingJob(QUICK)==null)scheduler.schedule(JobInfo.Builder(QUICK,ComponentName(c,AnomalyJob::class.java)).setMinimumLatency(1000).setOverrideDeadline(60000).build())
 }
 fun music(c:Context):List<ResonanceExport.Span>{
  val log=File.createTempFile("anomaly-music-", ".jsonl",c.cacheDir)
  return try{SpotifyLog.snapshot(c,log);val cutoff=System.currentTimeMillis()-32*86400000L
   ResonanceExport.spans(log.useLines{lines->lines.mapNotNull{runCatching{JSONObject(it)}.getOrNull()}.filter{it.optLong("utc_ms")>=cutoff}.toList()})
  }finally{log.delete()}
 }
 @Synchronized fun analyze(c:Context,zip:File,created:Long):String{
  val events=AnomalyEngine.detect(zip,music(c))
  AnomalyStore.ingest(c,events,created)
  return "${events.size} qualifying events found; review history preserved."
 }
 @Synchronized fun fetch(c:Context):String{
  val p=prefs(c);val client=Wearable.getDataClient(c)
  val items=Tasks.await(client.dataItems,15,TimeUnit.SECONDS)
  val map=try{var best:DataMap?=null;for(item in items)if(item.uri.path==PATH){val m=DataMapItem.fromDataItem(item).dataMap;if(best==null||m.getLong("created")>best.getLong("created"))best=m};best}finally{items.release()}
  if(map==null)return "No automatic snapshot yet. Keep watch and phone connected."
  val hash=map.getString("sha256")?:error("Missing snapshot checksum")
  if(hash==p.getString("hash",null))return "No new watch snapshot; previous review retained."
  val size=map.getInt("bytes");require(size in 1..8*1024*1024)
  val asset=map.getAsset("snapshot")?:error("Missing snapshot")
  val temp=File.createTempFile("anomaly-feed-", ".zip",c.cacheDir)
  try{
   val r=Tasks.await(client.getFdForAsset(asset),30,TimeUnit.SECONDS)
   val digest=MessageDigest.getInstance("SHA-256");var bytes=0
   (r.inputStream?:error("Snapshot not synced yet")).use{input->temp.outputStream().use{output->val b=ByteArray(32768);while(true){val n=input.read(b);if(n<0)break;bytes+=n;require(bytes<=size);digest.update(b,0,n);output.write(b,0,n)}}}
   require(bytes==size&&digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==hash){"Snapshot verification failed"}
   val result=analyze(c,temp,map.getLong("created"))
   p.edit().putString("hash",hash).apply();return result
  }finally{temp.delete()}
 }
 fun run(c:Context):String{
  val s=runCatching{fetch(c)}.getOrElse{"Sync failed: "+it.javaClass.simpleName+": "+it.message}
  prefs(c).edit().putString("status",s).putLong("checked",System.currentTimeMillis()).apply();return s
 }
}
class AnomalyJob:JobService(){
 @Volatile private var generation=0
 override fun onStartJob(params:JobParameters):Boolean{
  val ticket=++generation
  Thread{try{AnomalySync.run(this)}finally{if(ticket==generation)jobFinished(params,false)}}.start();return true
 }
 override fun onStopJob(params:JobParameters):Boolean{generation++;return true}
}
class AnomalyListener:WearableListenerService(){
 override fun onDataChanged(events:DataEventBuffer){if(events.any{it.type==DataEvent.TYPE_CHANGED&&it.dataItem.uri.path==AnomalySync.PATH})AnomalySync.schedule(this,true)}
}
class AnomalyBootReceiver:BroadcastReceiver(){override fun onReceive(c:Context,i:Intent){AnomalySync.schedule(c,true)}}

package ie.cataphract.phone

import android.app.job.*
import android.content.*
import android.net.Uri
import android.provider.DocumentsContract
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import ie.cataphract.shared.OpenGymFormat
import java.util.concurrent.TimeUnit
import java.time.Instant

object OpenGymSync {
 private const val JOB=4251
 fun prefs(c:Context)=c.getSharedPreferences("opengym_sync",Context.MODE_PRIVATE)
 fun schedule(c:Context){
  c.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(JOB,ComponentName(c,OpenGymJob::class.java)).setPeriodic(60*60*1000L).setPersisted(true).build())
 }
 fun latest(c:Context,tree:Uri):Uri{
  val id=DocumentsContract.getTreeDocumentId(tree)
  val child=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
  val projection=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_LAST_MODIFIED)
  var best:String?=null;var time=Long.MIN_VALUE;var name=""
  c.contentResolver.query(child,projection,null,null,null)?.use{q->
   while(q.moveToNext()){
    val n=q.getString(1)?:continue;val t=q.getLong(2)
    if(n.startsWith("opengym-backup",true)&&n.endsWith(".json",true)&&(t>time || t==time && n>name)){best=q.getString(0);time=t;name=n}
   }
  }
  return DocumentsContract.buildDocumentUriUsingTree(tree,best?:error("No OpenGym backup JSON in selected folder"))
 }
 private fun cache(c:Context)=android.util.AtomicFile(java.io.File(c.filesDir,"opengym-phone-v1.json"))
 private fun saveLocal(c:Context,data:org.json.JSONObject){
  val a=cache(c);val b=data.toString().toByteArray(Charsets.UTF_8)
  val old=runCatching{OpenGymFormat.validate(a.readFully())}.getOrNull()
  if(old!=null && OpenGymFormat.latestEnd(old)>OpenGymFormat.latestEnd(data))return
  val out=a.startWrite();try{out.write(b);a.finishWrite(out)}catch(e:Exception){a.failWrite(out);throw e}
 }
 @Synchronized fun storeDiscovered(c:Context,data:org.json.JSONObject){
  val old=runCatching{OpenGymFormat.validate(cache(c).readFully())}.getOrNull()
  if(old==null||OpenGymFormat.latestEnd(data)>=OpenGymFormat.latestEnd(old)){
   saveLocal(c,data)
   prefs(c).edit().putString("cache_origin","automatic_discovery").apply()
  }
 }
 @Synchronized fun exportLocal(c:Context):org.json.JSONObject{
  val tree=prefs(c).getString("folder",null)
  var mode=if(prefs(c).getString("cache_origin","")=="automatic_discovery")"auto_discovered" else "cached_import";var note="Using latest validated local workout backup; no dedicated folder selected."
  if(tree!=null){
   val result=runCatching{
    val uri=latest(c,Uri.parse(tree));val data=OpenGymFormat.project(OpenGymFormat.bytes(c.contentResolver.openInputStream(uri)?:error("Cannot open OpenGym backup")))
    val previous=runCatching{OpenGymFormat.validate(cache(c).readFully())}.getOrNull()
    if(previous!=null && OpenGymFormat.latestEnd(previous)>OpenGymFormat.latestEnd(data))error("Folder backup older than cached history")
    saveLocal(c,data)
    prefs(c).edit().putString("cache_origin","selected_folder").apply()
   }
   if(result.isSuccess){mode="fresh_folder";note="Read selected backup folder for this export."}
   else{mode="cached_fallback";note="Could not use current folder backup: "+result.exceptionOrNull()?.message}
  }
  val data=OpenGymFormat.validate(cache(c).readFully())
  return data.put("phone_export_mode",mode).put("phone_export_note",note)
 }
 @Synchronized fun send(c:Context,explicit:Uri?=null):String{
  val p=prefs(c)
  val tree=p.getString("folder",null)
  val uri=explicit ?: tree?.let{latest(c,Uri.parse(it))} ?: error("Choose OpenGym backup folder first")
  val raw=OpenGymFormat.bytes(c.contentResolver.openInputStream(uri)?:error("Cannot open backup"))
  val data=OpenGymFormat.project(raw)
  saveLocal(c,data)
  p.edit().putString("cache_origin",if(explicit==null)"selected_folder" else "manual").apply()
  val b=data.toString().toByteArray(Charsets.UTF_8)
  require(b.size<=OpenGymFormat.LIMIT)
  val hash=OpenGymFormat.sha(b);val end=OpenGymFormat.latestEnd(data)
  if(explicit==null && end<p.getLong("latest_end",0))error("Selected folder contains older history; not replacing newer data")
  val count=data.getJSONArray("workouts").length()
  if(explicit==null && hash==p.getString("hash",null))return "OpenGym unchanged: $count workouts already queued"
  val req=PutDataMapRequest.create(OpenGymFormat.PATH)
  req.dataMap.putLong("created",System.currentTimeMillis())
  req.dataMap.putString("sha256",hash);req.dataMap.putInt("bytes",b.size)
  req.dataMap.putAsset("workouts",Asset.createFromBytes(b))
  Tasks.await(Wearable.getDataClient(c).putDataItem(req.asPutDataRequest().setUrgent()),60,TimeUnit.SECONDS)
  val status="$count OpenGym workouts queued for watch; "+Instant.now()
  p.edit().putLong("latest_end",end).putString("hash",hash).putString("status",status).apply()
  return status
 }
}
class OpenGymJob:JobService(){
 override fun onStartJob(params:JobParameters):Boolean{
  Thread{
   try{if(OpenGymSync.prefs(this).contains("folder"))OpenGymSync.send(this)}
   catch(e:Exception){OpenGymSync.prefs(this).edit().putString("status","OpenGym auto-sync: "+(e.message?:e.javaClass.simpleName)).apply()}
   finally{jobFinished(params,false)}
  }.start();return true
 }
 override fun onStopJob(params:JobParameters)=true
}

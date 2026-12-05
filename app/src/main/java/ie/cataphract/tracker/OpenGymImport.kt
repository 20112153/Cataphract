package ie.cataphract.tracker

import android.content.Context
import android.util.AtomicFile
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import ie.cataphract.shared.OpenGymFormat
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.json.JSONObject

object OpenGymImport {
 fun file(c:Context)=File(c.filesDir,"opengym-workouts.json")
 @Synchronized fun sync(c:Context):String{
  val p=Core.prefs(c)
  val client=Wearable.getDataClient(c)
  val items=Tasks.await(client.dataItems,15,TimeUnit.SECONDS)
  val map=try{
   var best:DataMap?=null
   for(item in items)if(item.uri.path==OpenGymFormat.PATH){
    val m=DataMapItem.fromDataItem(item).dataMap
    if(best==null||m.getLong("created")>best.getLong("created"))best=m
   };best
  }finally{items.release()}
  if(map==null)return "No OpenGym sync yet. Set up the phone companion."
  val created=map.getLong("created")
  val hash=map.getString("sha256")?:error("Missing OpenGym checksum")
  if(file(c).isFile && p.getString("opengymHash",null)==hash)return p.getString("opengymStatus","OpenGym synced")!!
  if(file(c).isFile && created<p.getLong("opengymCreated",0))return "Older OpenGym snapshot ignored"
  val size=map.getInt("bytes");require(size in 1..OpenGymFormat.LIMIT)
  val asset=map.getAsset("workouts")?:error("Missing OpenGym asset")
  val response=Tasks.await(client.getFdForAsset(asset),25,TimeUnit.SECONDS)
  val b=OpenGymFormat.bytes(response.inputStream?:error("OpenGym asset not available yet"))
  require(b.size==size && OpenGymFormat.sha(b)==hash){"OpenGym transfer incomplete"}
  val o=OpenGymFormat.validate(b)
  val atomic=AtomicFile(file(c));val out=atomic.startWrite()
  try{out.write(b);atomic.finishWrite(out)}catch(e:Exception){atomic.failWrite(out);throw e}
  val status="${o.getJSONArray("workouts").length()} workouts synced from OpenGym"
  p.edit().putString("opengymHash",hash).putLong("opengymCreated",created).putString("opengymStatus",status).apply()
  return status
 }
}

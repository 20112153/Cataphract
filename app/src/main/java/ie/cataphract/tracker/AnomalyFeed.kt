package ie.cataphract.tracker
import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import java.io.*
import java.time.Instant
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.security.MessageDigest
import org.json.JSONObject

object AnomalyFeed{
 const val PATH="/cataphract/anomaly/v1"
 private const val LIMIT=8*1024*1024
 @Synchronized fun send(c:Context):String{
  val p=Core.prefs(c);val f=File(c.filesDir,"metrics-v2.csv");val gym=OpenGymImport.file(c)
  if(!f.isFile)return "No measurement log"
  val marker="${f.length()}:${f.lastModified()}:${gym.lastModified()}"
  if(marker==p.getString("anomalyFeedMarker",""))return "No new records"
  val nodes=Tasks.await(Wearable.getNodeClient(c).connectedNodes,8,TimeUnit.SECONDS)
  if(nodes.none{it.isNearby})return "Phone not nearby; local data retained"
  val now=Instant.now();val since=now.minus(Duration.ofDays(32))
  val buf=ByteArrayOutputStream()
  ZipOutputStream(buf).use{zip->
   zip.putNextEntry(ZipEntry("metrics.csv"))
   zip.write((Archive.DETAIL_HEADER+"\n").toByteArray())
   val chosen=setOf("heart_rate","activity_state","fitness_lab_rest_quiet_hr_median","fitness_intel_cardio_result")
   f.bufferedReader().useLines{lines->lines.forEach{line->
    val a=line.split(',');if(a.size==7 && a[1] in chosen){val t=runCatching{Instant.parse(a[0])}.getOrNull()
     if(t!=null && t>=since && t<=now.plusSeconds(60))zip.write((line+"\n").toByteArray())
    }
   }}
   zip.closeEntry()
   if(gym.isFile && gym.length()<=16*1024*1024){zip.putNextEntry(ZipEntry("opengym-workouts.json"));gym.inputStream().use{it.copyTo(zip)};zip.closeEntry()}
   zip.putNextEntry(ZipEntry("feed.json"));zip.write(JSONObject().put("created",now.toEpochMilli()).put("scope","32-day selected metrics; full raw data remains on watch").put("diagnostics",Sentinel.status(c)).toString().toByteArray());zip.closeEntry()
  }
  val bytes=buf.toByteArray();require(bytes.size<=LIMIT){"Anomaly snapshot exceeds size limit; manual export remains available"}
  val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
  val req=PutDataMapRequest.create(PATH)
  req.dataMap.putLong("created",now.toEpochMilli());req.dataMap.putInt("bytes",bytes.size);req.dataMap.putString("sha256",hash);req.dataMap.putAsset("snapshot",Asset.createFromBytes(bytes))
  Tasks.await(Wearable.getDataClient(c).putDataItem(req.asPutDataRequest()),20,TimeUnit.SECONDS)
  p.edit().putString("anomalyFeedMarker",marker).apply()
  return "Anomaly snapshot queued (${bytes.size} bytes)"
 }
}

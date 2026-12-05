package ie.cataphract.shared

import org.json.JSONObject
import org.json.JSONArray
import java.io.InputStream
import java.security.MessageDigest

object OpenGymFormat {
 const val PATH="/cataphract/opengym/v1"
 const val LIMIT=16*1024*1024
 fun bytes(input:InputStream):ByteArray=input.use{stream->
  val out=java.io.ByteArrayOutputStream();val buf=ByteArray(32768)
  while(true){val n=stream.read(buf);if(n<0)break;require(out.size()+n<=LIMIT){"OpenGym file too large"};out.write(buf,0,n)}
  out.toByteArray()
 }
 fun sha(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){"%02x".format(it.toInt() and 255)}
 fun project(raw:ByteArray):JSONObject{
  val root=JSONObject(String(raw,Charsets.UTF_8).removePrefix("\uFEFF"))
  val ws=root.optJSONArray("workouts") ?: error("Select an OpenGym JSON backup, not a routine or CSV")
  val unit=root.optString("unit","unknown")
  val ids=hashSetOf<String>()
  for(i in 0 until ws.length()){
   val w=ws.getJSONObject(i);val id=w.optString("id")
   require(id.isNotBlank() && ids.add(id) && w.optJSONArray("entries")!=null){"Invalid or duplicate OpenGym workout"}
   val entries=w.getJSONArray("entries")
   for(j in 0 until entries.length()){
    val e=entries.getJSONObject(j);require(e.optString("id").isNotBlank() && e.optJSONArray("sets")!=null){"Invalid exercise record"}
    val sets=e.getJSONArray("sets");for(k in 0 until sets.length())sets.getJSONObject(k)
   }
  }
  val result=JSONObject().put("schema",1).put("source","OpenGym JSON backup").put("unit",unit).put("workouts",ws)
  for(k in listOf("customExercises","customEx","custom","exercises","exerciseUnits","exUnits","exNames","exOverrides"))if(root.has(k))result.put(k,root.get(k))
  return result
 }
 fun validate(b:ByteArray):JSONObject {
  require(b.size in 1..LIMIT);val obj=JSONObject(String(b,Charsets.UTF_8))
  require(obj.optInt("schema")==1 && obj.optString("source")=="OpenGym JSON backup")
  project(b);return obj
 }
 fun latestEnd(o:JSONObject):Long{
  val a=o.getJSONArray("workouts");var result=0L
  for(i in 0 until a.length())result=maxOf(result,a.getJSONObject(i).optLong("end",0))
  return result
 }
}

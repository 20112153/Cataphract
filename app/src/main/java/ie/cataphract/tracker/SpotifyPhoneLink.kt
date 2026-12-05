package ie.cataphract.tracker

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Paired, same-package/same-signature Wear Data Layer. No Spotify credentials. */
object SpotifyPhoneLink {
 const val STATE="/cataphract/spotify/state/v1"
 const val COMMAND="/cataphract/spotify/command/v1"
 const val ACK="/cataphract/spotify/ack/v1"
 private fun prefs(c:Context)=c.getSharedPreferences("spotify_phone_link",Context.MODE_PRIVATE)
 fun receive(c:Context,node:String,json:JSONObject){
  if(json.optInt("version")!=1)return
  val t=json.optLong("time")
  if(kotlin.math.abs(System.currentTimeMillis()-t)>120000L)return
  prefs(c).edit().putString("state",json.toString()).putString("node",node).apply()
  SpotifyMedia.refresh(c)
 }
 fun state(c:Context):JSONObject?{
  val o=runCatching{JSONObject(prefs(c).getString("state","")!!)}.getOrNull()?:return null
  val age=System.currentTimeMillis()-o.optLong("time")
  return o.takeIf{age in -5000L..90000L && it.optBoolean("session") && it.optBoolean("access")}
 }
 fun send(c:Context,op:String):String{
  require(op in setOf("previous","toggle","next","refresh"))
  val nodes=Tasks.await(Wearable.getNodeClient(c).connectedNodes,5,TimeUnit.SECONDS).filter{it.isNearby}
  val known=prefs(c).getString("node",null)
  val node=nodes.firstOrNull{it.id==known}?:nodes.singleOrNull()?:return "Paired phone unavailable"
  val id=UUID.randomUUID().toString()
  val request=JSONObject().put("version",1).put("id",id).put("op",op).put("time",System.currentTimeMillis())
  prefs(c).edit().putString("pending",id).putString("result","Phone command sent; awaiting response").putLong("resultAt",System.currentTimeMillis()).apply()
  Tasks.await(Wearable.getMessageClient(c).sendMessage(node.id,COMMAND,request.toString().toByteArray(Charsets.UTF_8)),5,TimeUnit.SECONDS)
  return "Phone command sent; awaiting response"
 }
 fun acknowledge(c:Context,o:JSONObject){
  if(o.optInt("version")!=1 || o.optString("id")!=prefs(c).getString("pending",""))return
  val status=o.optString("status","No response").take(150)
  prefs(c).edit().putString("result",status).putLong("resultAt",System.currentTimeMillis()).apply()
  Log.i("CataphractMedia",status)
  SpotifyMedia.refresh(c)
 }
 fun result(c:Context):String?=prefs(c).getString("result",null)?.takeIf{System.currentTimeMillis()-prefs(c).getLong("resultAt",0)<60000L}
}
class SpotifyPhoneListener:WearableListenerService(){
 override fun onDataChanged(events:DataEventBuffer){
  for(e in events)if(e.type==DataEvent.TYPE_CHANGED && e.dataItem.uri.path==SpotifyPhoneLink.STATE){
   runCatching{val m=DataMapItem.fromDataItem(e.dataItem).dataMap;SpotifyPhoneLink.receive(this,e.dataItem.uri.host.orEmpty(),JSONObject(m.getString("json")?:"{}"))}
  }
 }
 override fun onMessageReceived(e:MessageEvent){
  if(e.path==SpotifyPhoneLink.ACK)runCatching{SpotifyPhoneLink.acknowledge(this,JSONObject(String(e.data,Charsets.UTF_8)))}
 }
}

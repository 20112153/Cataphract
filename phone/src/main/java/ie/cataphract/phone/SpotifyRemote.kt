package ie.cataphract.phone

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.util.Log
import com.google.android.gms.wearable.*
import org.json.JSONObject

object SpotifyRemote {
 const val STATE="/cataphract/spotify/state/v1"
 const val COMMAND="/cataphract/spotify/command/v1"
 const val ACK="/cataphract/spotify/ack/v1"
 fun controller(c:Context):MediaController?=if(!SpotifyLog.allowed(c))null else runCatching{
  val all=c.getSystemService(MediaSessionManager::class.java).getActiveSessions(SpotifyLog.component(c)).filter{it.packageName==SpotifyLog.PACKAGE}
  all.firstOrNull{it.playbackState?.state==PlaybackState.STATE_PLAYING}?:all.firstOrNull()
 }.getOrNull()
 @Synchronized fun publish(c:Context,force:Boolean=false){
  val p=c.getSharedPreferences("spotify_remote",Context.MODE_PRIVATE)
  val ctrl=controller(c);val state=ctrl?.playbackState;val meta=ctrl?.metadata
  val title=meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().take(200)
  val artist=meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty().take(200)
  val j=JSONObject().put("version",1).put("access",SpotifyLog.allowed(c)).put("session",ctrl!=null)
   .put("title",title).put("artist",artist).put("playing",state?.state==PlaybackState.STATE_PLAYING)
   .put("state",state?.state?:-1).put("actions",state?.actions?:0L)
  val fingerprint=j.toString();val now=System.currentTimeMillis()
  if(!force && fingerprint==p.getString("fingerprint",null)&&now-p.getLong("published",0)<25000L)return
  j.put("time",now)
  val req=PutDataMapRequest.create(STATE);req.dataMap.putString("json",j.toString())
  Wearable.getDataClient(c).putDataItem(req.asPutDataRequest().setUrgent()).addOnSuccessListener{p.edit().putString("fingerprint",fingerprint).putLong("published",now).apply()}.addOnFailureListener{Log.w("CataphractSpotify","State publish failed",it)}
 }
 private val seen=object:LinkedHashMap<String,Long>(64,0.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<String,Long>?)=size>128}
 @Synchronized fun command(c:Context,node:String,req:JSONObject){
  if(req.optInt("version")!=1)return
  val id=req.optString("id");val op=req.optString("op")
  if(id.isBlank()||id.length>64||kotlin.math.abs(System.currentTimeMillis()-req.optLong("time"))>30000L||op !in setOf("previous","toggle","next","refresh")||seen.containsKey(id))return
  seen[id]=System.currentTimeMillis()
  val result=runCatching{
   if(op=="refresh")"Phone Spotify status refreshed"
   else {
    val ctrl=controller(c)?:error(if(SpotifyLog.allowed(c))"Start Spotify on your phone" else "Grant phone notification access")
    val s=ctrl.playbackState?:error("Spotify has no playback state")
    val actions=s.actions;val playing=s.state in listOf(PlaybackState.STATE_PLAYING,PlaybackState.STATE_BUFFERING,PlaybackState.STATE_CONNECTING)
    val mask=when(op){"previous"->PlaybackState.ACTION_SKIP_TO_PREVIOUS;"next"->PlaybackState.ACTION_SKIP_TO_NEXT;else->if(playing)PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE else PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE}
    require(actions and mask!=0L){"Spotify does not offer that command"}
    when(op){"previous"->ctrl.transportControls.skipToPrevious();"next"->ctrl.transportControls.skipToNext();else->if(playing)ctrl.transportControls.pause()else ctrl.transportControls.play()}
    "Phone Spotify command dispatched: $op"
   }
  }.getOrElse{"Phone: "+(it.message?:it.javaClass.simpleName)}
  val ack=JSONObject().put("version",1).put("id",id).put("status",result)
  Wearable.getMessageClient(c).sendMessage(node,ACK,ack.toString().toByteArray(Charsets.UTF_8))
  publish(c,true)
 }
}
class SpotifyRemoteListener:WearableListenerService(){
 override fun onMessageReceived(e:MessageEvent){
  if(e.path==SpotifyRemote.COMMAND)runCatching{SpotifyRemote.command(this,e.sourceNodeId,JSONObject(String(e.data,Charsets.UTF_8)))}.onFailure{Log.w("CataphractSpotify","Command failed",it)}
 }
}

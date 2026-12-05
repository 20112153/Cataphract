package ie.cataphract.tracker

import android.app.*
import android.content.*
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.media.MediaMetadata
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.widget.*
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.*
import java.io.File
import java.time.Instant
import java.time.Duration
import org.json.JSONObject

/** Watch-face values are trends, not readiness or physiological fatigue diagnoses. */
object FaceStatus {
 data class Status(val recovery:String,val fatigue:String,val cardio:String)
 fun evaluate(c:Context):Status{
  val j=IntelligenceCache.read(c)
  fun value(key:String):String{
   val card=j.optJSONObject(key)?:return "WAITING"
   val h=card.optString("headline","No data")
   val n=h.substringBefore(" ").toDoubleOrNull()
   return when(key){
    "recovery"->if(h.contains("vs base") && n!=null)when{n>=5->"ELEVATED HR";n<=2->"ON BASELINE";else->"SLIGHT RISE"}else if(h.contains("bpm"))h else "NEED REST HR"
    "fatigue"->if(h.endsWith("% reps")){val v=h.removeSuffix("% reps").toDoubleOrNull();when{v==null->"NO MATCH";v<=-10->"FADING";v>=10->"STRONG";else->"NORMAL"}}else if(h.contains("Connect"))"SYNC GYM" else "NEED MATCH"
    else->if(n!=null && (h.contains("vs base") || (card.optString("detail").contains("Matched prior median:") && !card.optString("detail").contains("Matched prior median: none"))))when{n<=-5->"EFFICIENT";n>=5->"OFF BASELINE";else->"STABLE"}else if(h.contains("bpm"))h else "NEED CARDIO"
   }
  }
  val recovery=value("recovery");val fatigue=value("fatigue");val cardio=value("cardio")
  return Status(recovery,fatigue,cardio)
 }
}
abstract class GymStatusSource:SuspendingComplicationDataSourceService(){
 abstract val key:String
 override fun getPreviewData(type:ComplicationType):ComplicationData?=if(type==ComplicationType.LONG_TEXT)make("NO DATA")else null
 override suspend fun onComplicationRequest(request:ComplicationRequest):ComplicationData?{
  if(request.complicationType!=ComplicationType.LONG_TEXT)return null
  val s=runCatching{FaceStatus.evaluate(this)}.getOrNull()
  val value=when(key){"recovery"->s?.recovery;"fatigue"->s?.fatigue;else->s?.cardio}?:"NO DATA"
  return make(value)
 }
 private fun make(value:String):ComplicationData{
  val i=Intent().setClassName("ie.cataphract.intelligence","ie.cataphract.intelligence.Dashboard").putExtra("detail",key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  val tap=PendingIntent.getActivity(this,key.hashCode(),i,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  val compact=value.replace("Low HR ","").replace(".0 bpm"," bpm").replace("ON BASELINE","ON BASE").replace("OFF BASELINE","OFF BASE").replace("ELEVATED HR","HIGH HR").replace("NEED REST HR","NO REST").replace("NEED CARDIO","NO CARDIO").replace("NEED MATCH","NO MATCH")
  return LongTextComplicationData.Builder(PlainComplicationText.Builder(value).build(),PlainComplicationText.Builder("$key: $value").build()).setTitle(PlainComplicationText.Builder(compact).build()).setTapAction(tap).build()
 }
}
class RecoverySource:GymStatusSource(){override val key="recovery"}
class FatigueSource:GymStatusSource(){override val key="fatigue"}
class CardioSource:GymStatusSource(){override val key="cardio"}

/** Only Spotify MediaSession metadata/control; never reads or stores notification contents. */
class SpotifySessionAccess:NotificationListenerService(){
 private val handler=android.os.Handler(android.os.Looper.getMainLooper())
 private var current:MediaController?=null
 private var manager:MediaSessionManager?=null
 private val refreshTask=Runnable{SpotifyMedia.refresh(this)}
 private fun refreshSoon(){handler.removeCallbacks(refreshTask);handler.postDelayed(refreshTask,400)}
 private val callback=object:MediaController.Callback(){
  override fun onMetadataChanged(metadata:MediaMetadata?){refreshSoon()}
  override fun onPlaybackStateChanged(state:PlaybackState?){refreshSoon()}
  override fun onSessionDestroyed(){bind(SpotifyMedia.controller(this@SpotifySessionAccess))}
 }
 private fun bind(next:MediaController?){
  if(current?.sessionToken!=next?.sessionToken){
   current?.unregisterCallback(callback);current=next;next?.registerCallback(callback,handler)
  }
  refreshSoon()
 }
 private val listener=MediaSessionManager.OnActiveSessionsChangedListener{sessions->bind(SpotifyMedia.select(sessions.orEmpty()))}
 override fun onListenerConnected(){
  super.onListenerConnected()
  manager=getSystemService(MediaSessionManager::class.java)
  runCatching{manager?.addOnActiveSessionsChangedListener(listener,ComponentName(this,SpotifySessionAccess::class.java),handler)}
  bind(SpotifyMedia.controller(this))
 }
 override fun onListenerDisconnected(){cleanup();runCatching{NotificationListenerService.requestRebind(ComponentName(this,SpotifySessionAccess::class.java))};super.onListenerDisconnected()}
 override fun onDestroy(){cleanup();super.onDestroy()}
 private fun cleanup(){runCatching{manager?.removeOnActiveSessionsChangedListener(listener)};current?.unregisterCallback(callback);current=null;manager=null;handler.removeCallbacks(refreshTask)}
}
object SpotifyMedia {
 private const val SPOTIFY="com.spotify.music"
 private const val PROXY="com.google.android.wearable.media.sessions"
 fun select(sessions:List<MediaController>):MediaController?=sessions.filter{
  it.packageName==SPOTIFY || (it.packageName==PROXY && it.tag.contains("mbid:$SPOTIFY:"))
 }.maxByOrNull{(if(it.playbackState?.state==PlaybackState.STATE_PLAYING)100 else 0)+(if(!it.metadata?.description?.title.isNullOrBlank())20 else 0)+(if(it.packageName==SPOTIFY)10 else 0)}
 fun controller(c:Context):MediaController?=runCatching{
  select(c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c,SpotifySessionAccess::class.java)))
 }.getOrElse{android.util.Log.w("CataphractMedia","Media access unavailable",it);null}
 fun refresh(c:Context){
  runCatching{ComplicationDataSourceUpdateRequester.create(c,ComponentName(c,SpotifyTitleSource::class.java)).requestUpdateAll()}
 }
 private fun localTitle(ctrl:MediaController?)=ctrl?.metadata?.let{it.getString(MediaMetadata.METADATA_KEY_TITLE)?:it.description.title?.toString()}?.takeIf{it.isNotBlank()}
 private fun localPlaying(ctrl:MediaController?)=ctrl?.playbackState?.state in listOf(PlaybackState.STATE_PLAYING,PlaybackState.STATE_BUFFERING,PlaybackState.STATE_CONNECTING)
 private fun usePhone(c:Context,ctrl:MediaController?):Boolean{
  val remote=SpotifyPhoneLink.state(c)?:return false
  return !localPlaying(ctrl)&&(remote.optBoolean("playing")||localTitle(ctrl)==null)
 }
 fun playing(c:Context):Boolean{val local=controller(c);return if(usePhone(c,local))SpotifyPhoneLink.state(c)?.optBoolean("playing")==true else localPlaying(local)}
 fun title(c:Context):String?{
  val ctrl=controller(c)
  return if(usePhone(c,ctrl))SpotifyPhoneLink.state(c)?.optString("title")?.takeIf{it.isNotBlank()}?.take(80) else localTitle(ctrl)?.take(80)
 }
 fun artist(c:Context):String?{val ctrl=controller(c);return (if(usePhone(c,ctrl))SpotifyPhoneLink.state(c)?.optString("artist") else ctrl?.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST))?.takeIf{it.isNotBlank()}?.take(80)}
 fun detail(c:Context):String{
  val ctrl=controller(c);val remote=SpotifyPhoneLink.state(c)
  val source=when{usePhone(c,ctrl)->"Paired phone";ctrl!=null->if(ctrl.packageName==SPOTIFY)"Spotify on watch / Connect" else "Wear OS Spotify proxy";else->"No Spotify session"}
  val artist=if(usePhone(c,ctrl))remote?.optString("artist") else ctrl?.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
  return source+(artist?.takeIf{it.isNotBlank()}?.let{" • "+it}?:"")
 }
 fun command(c:Context,op:String):String{
  val ctrl=controller(c)
  if(usePhone(c,ctrl))return SpotifyPhoneLink.send(c,op)
  if(ctrl==null){return SpotifyPhoneLink.send(c,op)}
  if(localTitle(ctrl)==null && ctrl.playbackState?.state==PlaybackState.STATE_NONE){
   val response=runCatching{SpotifyPhoneLink.send(c,op)}.getOrDefault("Paired phone unavailable")
   if(response.startsWith("Phone command sent"))return response
   return "Select a track in Spotify first"
  }
  val state=ctrl.playbackState?:return "Spotify has no playback state"
  val playing=localPlaying(ctrl);val actions=state.actions
  val mask=when(op){"previous"->PlaybackState.ACTION_SKIP_TO_PREVIOUS;"next"->PlaybackState.ACTION_SKIP_TO_NEXT;"toggle"->if(playing)PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE else PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE;else->0L}
  if(actions and mask==0L)return "Spotify does not offer this action"
  when(op){"previous"->ctrl.transportControls.skipToPrevious();"next"->ctrl.transportControls.skipToNext();"toggle"->if(playing)ctrl.transportControls.pause()else ctrl.transportControls.play()}
  android.util.Log.i("CataphractMedia","Dispatched $op to ${ctrl.packageName} tag=${ctrl.tag}")
  refresh(c);return "Spotify command dispatched: $op"
 }
 fun open(c:Context){
  val i=c.packageManager.getLaunchIntentForPackage(SPOTIFY)?:Intent().setClassName(SPOTIFY,"com.spotify.wear.main.MainActivity")
  runCatching{c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}.onFailure{Toast.makeText(c,"Spotify unavailable",Toast.LENGTH_SHORT).show()}
 }
}

class SpotifyTitleSource:SuspendingComplicationDataSourceService(){
 override fun getPreviewData(type:ComplicationType):ComplicationData?=if(type==ComplicationType.LONG_TEXT)make("Spotify")else null
 override suspend fun onComplicationRequest(request:ComplicationRequest):ComplicationData?=if(request.complicationType==ComplicationType.LONG_TEXT)make(SpotifyMedia.title(this)?:"Select music",SpotifyMedia.artist(this)?:"Tap to open")else null
 private fun make(title:String,artist:String="Spotify"):ComplicationData{
  val tap=PendingIntent.getActivity(this,991,Intent(this,MediaPanelActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  return LongTextComplicationData.Builder(PlainComplicationText.Builder(title).build(),PlainComplicationText.Builder("Spotify: $title").build()).setTitle(PlainComplicationText.Builder(artist).build()).setTapAction(tap).build()
 }
}
class MediaCommandActivity:Activity(){
 override fun onCreate(b:Bundle?){
  super.onCreate(b)
  val alias=intent.component?.className?.substringAfterLast('.')
  val op=intent.getStringExtra("operation")?.takeIf{it in listOf("previous","toggle","next")}?:when(alias){"MediaPrevious"->"previous";"MediaToggle"->"toggle";"MediaNext"->"next";else->"open"}
  if(op=="open"){SpotifyMedia.open(this);finish();return}
  val app=applicationContext
  Thread{
   val result=runCatching{SpotifyMedia.command(app,op)}.getOrElse{"Spotify command failed: "+(it.message?:it.javaClass.simpleName)}
   android.util.Log.i("CataphractMedia",result)
   runOnUiThread{
    if(!result.startsWith("Spotify command dispatched"))Toast.makeText(app,result,Toast.LENGTH_SHORT).show()
    SpotifyMedia.refresh(app);finish()
   }
  }.start()
 }
}

class MediaPanelActivity:Activity(){
 private val green=0xff74e0ae.toInt()
 private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
 override fun onCreate(b:Bundle?){super.onCreate(b);render()}
 override fun onResume(){super.onResume();render()}
 private fun render(){
  val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(26),dp(20),dp(26),dp(24));setBackgroundColor(android.graphics.Color.BLACK)}
  root.addView(TextView(this).apply{text="SPOTIFY";textSize=18f;setTextColor(green);gravity=android.view.Gravity.CENTER})
  val c=SpotifyMedia.controller(this);val playing=SpotifyMedia.playing(this)
  root.addView(TextView(this).apply{text=SpotifyMedia.title(this@MediaPanelActivity)?: "No accessible Spotify session";textSize=14f;setTextColor(android.graphics.Color.WHITE);gravity=android.view.Gravity.CENTER;setPadding(0,dp(8),0,dp(8))})
  fun button(label:String,op:String){root.addView(Button(this).apply{text=label;minHeight=dp(48);isAllCaps=false;setTextColor(green);setOnClickListener{startActivity(Intent(this@MediaPanelActivity,MediaCommandActivity::class.java).putExtra("operation",op))}})}
  root.addView(TextView(this).apply{text=SpotifyMedia.detail(this@MediaPanelActivity);textSize=12f;setTextColor(green);gravity=android.view.Gravity.CENTER})
  SpotifyPhoneLink.result(this)?.let{msg->root.addView(TextView(this).apply{text=msg;textSize=12f;setTextColor(android.graphics.Color.WHITE)})}
  button("Previous track","previous");button(if(playing)"Pause" else "Play","toggle");button("Next track","next")
  root.addView(Button(this).apply{text="Open Spotify";minHeight=dp(48);setOnClickListener{SpotifyMedia.open(this@MediaPanelActivity)}})
  root.addView(Button(this).apply{text="Refresh phone Spotify";minHeight=dp(48);setOnClickListener{Thread{val msg=runCatching{SpotifyPhoneLink.send(this@MediaPanelActivity,"refresh")}.getOrElse{it.message?:"Phone unavailable"};runOnUiThread{Toast.makeText(this@MediaPanelActivity,msg,Toast.LENGTH_SHORT).show();render()}}.start()}})
  if(c==null)root.addView(Button(this).apply{text="Notification access";minHeight=dp(48);setOnClickListener{runCatching{startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}.onFailure{Toast.makeText(this@MediaPanelActivity,"Use watch settings",Toast.LENGTH_SHORT).show()}}})
  setContentView(ScrollView(this).apply{addView(root)})
 }
}

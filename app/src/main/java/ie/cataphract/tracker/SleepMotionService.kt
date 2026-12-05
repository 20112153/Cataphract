package ie.cataphract.tracker

import android.app.*
import android.content.Intent
import android.hardware.*
import android.os.*
import java.time.Instant
import kotlin.math.sqrt
import kotlin.math.abs

/** Opt-in, non-wakeup batched accelerometer, at most eight hours of observed motion. */
class SleepMotionService:Service(),SensorEventListener{
 private val sm by lazy{getSystemService(SensorManager::class.java)}
 private val h=Handler(Looper.getMainLooper())
 private var begin=0L;private var wall=0L;private var minute=-1L
 private var count=0;private var sum=0.0;private var moving=0;private var off=0;private var known=0
 private var wear:Int?=null;private var total=0;private var minutes=0;private var motionMinutes=0
 private var mode="sleep";private var duration=8*3600000L;private var stillMinutes=0;private var wornMinutes=0
 private var running=false;private var lastEvent=-1L;private var covered=0.0;private var totalCovered=0.0
 private val endTask=Runnable{stopSelf()}
 override fun onBind(i:Intent?)=null
 override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int{
  if(i?.action=="stop" && running){stopSelf();return START_NOT_STICKY}
  if(running)return START_NOT_STICKY
  val nm=getSystemService(NotificationManager::class.java)
  nm.createNotificationChannel(NotificationChannel("sleep_motion","Optional sleep motion",NotificationManager.IMPORTANCE_LOW))
  val stop=PendingIntent.getService(this,1,Intent(this,SleepMotionService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  if(i?.action=="stop"){stopSelf();return START_NOT_STICKY}
  mode=if(i?.getBooleanExtra("daytime",false)==true)"day" else "sleep";duration=if(mode=="day")4*3600000L else 8*3600000L
  startForeground(4242,Notification.Builder(this,"sleep_motion").setSmallIcon(android.R.drawable.ic_menu_recent_history).setContentTitle("Cataphract motion logging").setContentText("Optional wrist motion; tap Stop to end").setOngoing(true).addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"Stop",stop).build()).build())
  val sensor=sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER,false)
  if(sensor==null || !Core.allowed(this,"android.permission.ACTIVITY_RECOGNITION")){stopSelf();return START_NOT_STICKY}
  begin=SystemClock.elapsedRealtime();wall=System.currentTimeMillis()
  running=sm.registerListener(this,sensor,200000,60_000_000)
  if(!running){stopSelf();return START_NOT_STICKY}
  sm.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT,false)?.let{runCatching{sm.registerListener(this,it,1000000,0)}}
  save(0,listOf("start" to wall.toString()))
  h.postDelayed(endTask,duration)
  return START_NOT_STICKY
 }
 private fun save(at:Long,values:List<Pair<String,String>>){
  runCatching{Core.sensorRows(this,values.map{(key,value)->Core.SensorRow(Instant.ofEpochMilli(wall+at),"fitness_intel_"+mode+"_motion_"+key,value,when(key){"rms"->"m/s2";"covered"->"s";"start","end"->"session_id";else->"state"})})}
 }
 override fun onSensorChanged(e:SensorEvent){
  if(!running)return
  val t=e.timestamp/1000000-begin
  if(t<0)return
  if(t>=duration){stopSelf();return}
  if(e.sensor.type==Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT){wear=if(e.values[0]>=0.5f)1 else 0;return}
  if(e.sensor.type!=Sensor.TYPE_ACCELEROMETER||e.values.size<3||e.values.take(3).any{!it.isFinite()})return
  val m=t/60000
  if(m<minute)return
  if(m!=minute){flush();minute=m}
  if(lastEvent>=0 && t-lastEvent in 1..1000)covered+=(t-lastEvent)/1000.0
  lastEvent=t
  val v=e.values;val deviation=abs(sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2])-SensorManager.GRAVITY_EARTH)
  count++;sum+=deviation*deviation;if(deviation>0.6f)moving++;if(wear!=null)known++;if(wear==0)off++
 }
 override fun onAccuracyChanged(s:Sensor?,accuracy:Int){}
 private fun flush(){
  if(minute<0||count==0)return
  val rms=sqrt(sum/count);val at=minOf((minute+1)*60000,(SystemClock.elapsedRealtime()-begin).coerceIn(0,duration))
  save(at,listOf("samples" to count.toString(),"rms" to rms.toString(),"moving_samples" to moving.toString(),"off_wrist_samples" to off.toString(),"wear_known_samples" to known.toString(),"covered" to covered.toString()))
  total+=count;minutes++;totalCovered+=covered
  if(known==count && off==0 && covered>=40){wornMinutes++;if(moving.toDouble()/count<=0.02 && rms<0.2)stillMinutes++}
  if(moving.toDouble()/count>0.1 && off==0 && covered>=20)motionMinutes++
  count=0;sum=0.0;moving=0;off=0;known=0;covered=0.0
 }
 override fun onDestroy(){
  h.removeCallbacksAndMessages(null)
  sm.unregisterListener(this)
  if(running){
   flush();val t=(SystemClock.elapsedRealtime()-begin).coerceIn(0,duration)
   save(t,listOf("end" to wall.toString(),"summary" to "$motionMinutes higher-motion minutes among $minutes sampled minute bins; ${totalCovered.toInt()}s coverage; $total samples; $stillMinutes still-wrist bins of $wornMinutes well-covered confirmed-worn bins"))
  }
  running=false;stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy()
 }
}

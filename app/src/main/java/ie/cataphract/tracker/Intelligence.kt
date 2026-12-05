package ie.cataphract.tracker

import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.io.File
import java.time.*
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Pure, conservative aggregation of recorded evidence, not a medical readiness score. */
object Intelligence {
 data class R(val t:Instant,val metric:String,val value:String,val start:Instant?,val zone:ZoneId){
  val n:Double? get()=value.toDoubleOrNull()?.takeIf{it.isFinite()}
  val day:LocalDate get()=t.atZone(zone).toLocalDate()
 }
 private fun median(v:List<Double>):Double?{if(v.isEmpty())return null;val x=v.sorted();return (x[(x.size-1)/2]+x[x.size/2])/2}
 private fun fmt(n:Double?,unit:String="",digits:Int=1)=if(n==null)"--" else String.format(Locale.US,"%.${digits}f",n)+unit
 private fun card(h:String,d:String)=JSONObject().put("headline",h).put("detail",d)
 fun read(f:File,now:Instant):List<R>{
  if(!f.isFile)return emptyList()
  val earliest=now.minus(Duration.ofDays(32))
  val result=ArrayList<R>()
  f.bufferedReader().useLines{lines->lines.forEach{line->
   val a=line.split(',');if(a.size!=7)return@forEach
   val m=a[1]
   if(m=="fitness_sensor_inventory" || m.startsWith("battery_") || m.endsWith("_accel") || m.endsWith("_gyro") || m.endsWith("_pressure") || m.endsWith("_hr_accuracy") || m.endsWith("_wear") || m.endsWith("_hr") && m!="heart_rate")return@forEach
   val t=runCatching{Instant.parse(a[0])}.getOrNull()?:return@forEach
   if(t.isBefore(earliest)||t.isAfter(now.plusSeconds(60)))return@forEach
   val z=runCatching{ZoneId.of(a[5])}.getOrNull()?:return@forEach
   val start=runCatching{Instant.parse(a[4])}.getOrNull()
   result.add(R(t,m,a[2],start,z))
  }}
  return result.distinctBy{listOf(it.t,it.metric,it.value,it.start,it.zone)}.sortedBy{it.t}
 }
 data class Window(val a:Instant,val b:Instant)
 private fun seconds(a:Instant,b:Instant)=Duration.between(a,b).seconds.coerceAtLeast(0)
 fun summary(f:File,now:Instant=Instant.now(),zone:ZoneId=ZoneId.systemDefault()):JSONObject{
  val gym=GymAnalysis.read(File(f.parentFile,"opengym-workouts.json"))
  val r=read(f,now)
  val today=now.atZone(zone).toLocalDate()
  fun latest(m:String)=r.lastOrNull{it.metric==m}
  fun age(x:R?)=if(x==null)"not recorded" else "${x.day} (${seconds(x.t,now)/3600}h ago)"
  fun dayKey(x:R)=x.t.atZone(zone).toLocalDate()
  val rest=r.filter{it.metric=="fitness_lab_rest_quiet_hr_median" && it.n!=null && it.n!!>0}
  val lastRest=rest.lastOrNull()
  val baseline=lastRest?.let{last->median(rest.filter{it.day<last.day && it.day>=last.day.minusDays(14)}.groupBy{it.day}.values.mapNotNull{v->median(v.mapNotNull{it.n})}.takeIf{it.size>=3}?:emptyList())}
  val change=lastRest?.n?.let{v->baseline?.let{v-it}}
  val hrr=latest("fitness_lab_recovery_hr_change_60s")
  val recentRest=lastRest!=null && seconds(lastRest.t,now)<48*3600
  val sleep=mutableListOf<Window>();val passive=mutableListOf<Window>()
  val states=r.filter{it.metric=="activity_state"}.distinctBy{it.t to it.value}
  states.zipWithNext().forEach{(a,b)->
   val dur=seconds(a.t,b.t)
   if(dur in 1..43200){
    if(a.value.contains("ASLEEP",true))sleep.add(Window(a.t,b.t))
    if(a.value.contains("PASSIVE",true))passive.add(Window(a.t,b.t))
   }
  }
  val workouts=GymAnalysis.workoutWindows(gym).filter{it.b<=now};val open:Instant?=null;val malformed=0
  val deltas=r.filter{it.metric=="steps_delta" && it.start!=null && it.n!=null && it.n!!>=0 && it.start<it.t}
  val nonOverlap=mutableListOf<R>();var ambiguous=0
  var previous:Instant?=null
  deltas.sortedBy{it.start}.forEach{x->if(previous?.let{x.start!!<it}==true){ambiguous++;if(nonOverlap.isNotEmpty() && nonOverlap.last().t>x.start)nonOverlap.removeAt(nonOverlap.lastIndex);if(previous?.let{x.t>it}==true)previous=x.t}else{nonOverlap.add(x);previous=x.t}}
  fun duration(w:List<Window>,day:LocalDate):Long{
   val a=day.atStartOfDay(zone).toInstant();val b=day.plusDays(1).atStartOfDay(zone).toInstant()
   return w.sumOf{seconds(maxOf(a,it.a),minOf(b,it.b))}
  }
  val daily=JSONArray()
  for(i in 29 downTo 0){
   val day=today.minusDays(i.toLong());val list=r.filter{dayKey(it)==day}
   if(list.isEmpty() && duration(sleep,day)==0L)continue
   val obj=JSONObject().put("date",day.toString()).put("zone",zone.id)
   for(m in listOf("steps_daily","distance_daily","calories_daily","floors_daily")){
    val x=list.lastOrNull{it.metric==m && it.zone==zone && it.n!=null && it.n!!>=0}
    if(x!=null){obj.put(m,x.n);obj.put(m+"_timestamp",x.t.toString())}
   }
   val hrs=list.filter{it.metric=="heart_rate" && it.n!=null && it.n!!>0}
   obj.put("passive_hr_samples",hrs.size).put("invalid_hr_samples",list.count{it.metric=="heart_rate" && (it.n==null||it.n!!<=0)})
   median(hrs.mapNotNull{it.n})?.let{obj.put("passive_hr_median",it)}
   val sd=duration(sleep,day);val pd=duration(passive,day)
   if(sd>0)obj.put("observed_asleep_seconds",sd)
   if(pd>0)obj.put("observed_passive_seconds",pd)
   val a=day.atStartOfDay(zone).toInstant();val b=day.plusDays(1).atStartOfDay(zone).toInstant()
   val stepRows=nonOverlap.filter{it.start!!>=a && it.t<=b}
   var marked=0.0;var outside=0.0;var uncertain=0.0
   stepRows.forEach{x->
    val inside=workouts.any{it.a<=x.start!! && it.b>=x.t}
    val overlap=workouts.any{it.a<x.t && it.b>x.start!!}
    if(inside)marked+=x.n!! else if(overlap || (open?.let{x.t>it}==true))uncertain+=x.n!! else outside+=x.n!!
   }
   if(stepRows.isNotEmpty()){
    obj.put("recorded_nonoverlap_step_delta_sum",stepRows.sumOf{it.n!!})
    if(gym.available)obj.put("marked_workout_steps",marked).put("outside_marked_workouts_steps",outside).put("ambiguous_steps",uncertain)
   }
   if(gym.available)obj.put("marked_workout_seconds",duration(workouts,day)); obj.put("step_delta_coverage_seconds",stepRows.sumOf{seconds(it.start!!,it.t)}); obj.put("observed_activity_state_seconds",duration(sleep,day)+duration(passive,day))
   daily.put(obj)
  }
  val todayObj=(0 until daily.length()).map{daily.getJSONObject(it)}.lastOrNull{it.optString("date")==today.toString()}?:JSONObject()
  val cardio=r.filter{it.metric=="fitness_intel_cardio_result"}
  fun fields(x:R?)=x?.value?.split('|')?:emptyList()
  val cLast=cardio.lastOrNull();val cf=fields(cLast)
  val matched=if(cf.size>=4)cardio.dropLast(1).filter{val x=fields(it);x.size>=4 && x[0]==cf[0] && x[1]==cf[1]}.takeLast(5)else emptyList()
  val cBase=median(matched.mapNotNull{fields(it).getOrNull(2)?.toDoubleOrNull()})
  val cHr=cf.getOrNull(2)?.toDoubleOrNull()
  val cChange=if(cHr!=null && cBase!=null)cHr-cBase else null
  val sets=r.filter{it.metric=="fitness_intel_set_result"}
  val sLast=sets.lastOrNull();val sf=fields(sLast)
  val same=if(sf.size>=5)sets.dropLast(1).filter{val x=fields(it);x.size>=5 && x.take(3)==sf.take(3)}.takeLast(5)else emptyList()
  val sBase=median(same.mapNotNull{fields(it).getOrNull(4)?.toDoubleOrNull()})
  val tempo=sf.getOrNull(4)?.toDoubleOrNull()
  val slow=if(tempo!=null && sBase!=null && sBase>0)(tempo/sBase-1)*100 else null
  val sleepText=if(todayObj.has("observed_asleep_seconds"))fmt(todayObj.optDouble("observed_asleep_seconds")/3600,"h") else "unknown"
  val night=latest("fitness_intel_sleep_motion_summary");val dayMotion=latest("fitness_intel_day_motion_summary")
  // Low-range observed HR: time-balanced, not a resting HR or clinical recovery measure.
  val observed=r.filter{it.metric=="heart_rate" && (it.n?:0.0) in 30.0..240.0 && workouts.none{w->it.t>=w.a&&it.t<=w.b}}
   .groupBy{it.t.epochSecond/60}.values.mapNotNull{g->
    if(g.size<2||seconds(g.first().t,g.last().t)<10)null else g.first() to median(g.mapNotNull{it.n})!!
   }.groupBy{(sample,_)->val z=sample.t.atZone(zone);z.toLocalDate() to z.hour/4}
   .mapNotNull{(key,g)->
    if(g.size<5||seconds(g.first().first.t,g.last().first.t)<240)null else {
     val values=g.map{it.second}.sorted();Triple(key,values[(values.size-1)/5],g.size)
    }
   }
  val auto=observed.filter{it.first.first>=today.minusDays(1)}.maxWithOrNull(compareBy({it.first.first},{it.first.second}))
  val autoHistory=auto?.let{a->observed.filter{it.first.first<a.first.first&&it.first.second==a.first.second&&it.first.first>=a.first.first.minusDays(14)}.map{it.second}}?:emptyList()
  val autoBase=median(autoHistory.takeIf{it.size>=3}?:emptyList())
  val autoChange=if(auto!=null&&autoBase!=null)auto.second-autoBase else null

  val recovery=card(if(!recentRest)"Need morning check" else if(change==null)fmt(lastRest?.n," bpm",0) else fmt(change," bpm vs base"),
   "Morning quiet HR: "+fmt(lastRest?.n," bpm",0)+"; "+age(lastRest)+"\n14-day prior median: "+fmt(baseline," bpm",0)+" (3+ separate days)\nChange: "+fmt(change," bpm")+"\n60s post-cardio HR change: "+fmt(hrr?.n," bpm",0)+"; "+age(hrr)+"\nObserved asleep today: "+sleepText+" (not complete sleep duration)\nOvernight motion: "+(night?.value?:"not recorded")+"\nRecent OpenGym workload: "+(if(gym.available)(workouts.filter{seconds(it.b,now)<86400}.sumOf{seconds(maxOf(it.a,now.minusSeconds(86400)),it.b)}/60).toString()+" min" else "not synced")+". No readiness score or training prescription.")
  if(!recentRest && auto!=null){
   recovery.put("headline","Low HR "+fmt(auto.second," bpm",0))
   recovery.put("detail","Observed low-range HR proxy: "+fmt(auto.second," bpm",0)+"; "+auto.first.first+" "+(auto.first.second*4)+":00-"+((auto.first.second+1)*4)+":00; "+auto.third+" observed minute bins.\nMatched time-block baseline: "+fmt(autoBase," bpm",0)+" ("+autoHistory.size+" prior days). Change: "+fmt(autoChange," bpm",1)+".\nExcludes recorded OpenGym windows only; unlogged activity may remain. This is not resting HR or a validated recovery score. Record a quiet morning HR for a stronger comparison.\n"+recovery.optString("detail"))
  }
  val fatigue=card(if(slow!=null)fmt(slow,"% cycle change",0) else if(tempo!=null)fmt(tempo,"s cycle") else "Need matched sets",
   "Latest set: "+(sf.getOrNull(0)?:"none")+"\nLoad kg: "+(sf.getOrNull(1)?:"--")+"; entered reps: "+(sf.getOrNull(2)?:"--")+"\nExperimental wrist-motion peaks: "+(sf.getOrNull(3)?:"--")+"\nMedian cycle: "+fmt(tempo,"s")+"; "+age(sLast)+"\nMatched exercise/load/reps baseline: "+fmt(sBase,"s")+" ("+same.size+" sets)\nChange: "+fmt(slow,"%")+"\nWrist motion is not bar velocity or muscle fatigue; compare with OpenGym load, reps and RIR.")
  val cardioCard=card(if(cHr==null)"Need cardio test" else if(cChange==null)fmt(cHr," bpm",0) else fmt(cChange," bpm vs base"),
   "Speed: "+(cf.getOrNull(0)?:"--")+" km/h; grade: "+(cf.getOrNull(1)?:"--")+"%\nFinal 2-min HR median: "+fmt(cHr," bpm",0)+"; "+age(cLast)+"\nMatched baseline: "+fmt(cBase," bpm",0)+" ("+matched.size+" tests)\nChange: "+fmt(cChange," bpm")+"\nCoverage seconds: "+(cf.getOrNull(3)?:"--")+"\nSame workload, compare under similar conditions; not VO2max.")
  val quality=card(if(todayObj.has("steps_daily"))todayObj.optString("steps_daily")+" steps" else "Awaiting data",
   "Today (local): "+today+"\nSteps: "+todayObj.optString("steps_daily","unknown")+"\nRecorded calories: "+todayObj.optString("calories_daily","unknown")+" (includes resting expenditure)\nHR samples: "+todayObj.optInt("passive_hr_samples")+"; invalid: "+todayObj.optInt("invalid_hr_samples")+"\nObserved passive state: "+fmt(if(todayObj.has("observed_passive_seconds"))todayObj.optDouble("observed_passive_seconds")/3600 else null,"h")+" (not sedentary time)\nDaytime motion: "+(dayMotion?.value?:"not recorded")+"\nOutside OpenGym workout windows: "+todayObj.optString("outside_marked_workouts_steps","unknown")+" steps (unmarked exercise may be included)\nOpenGym workout steps: "+todayObj.optString("marked_workout_steps","unknown")+"\nOverlapping step intervals excluded: "+ambiguous+"; OpenGym sync: "+(gym.syncedAt?.toString()?:"not synced")+"\nNo inference from missing data.")
  return JSONObject().put("schema",1).put("generated_at",now.toString()).put("zone",zone.id).put("recovery",recovery).put("fatigue",GymAnalysis.fatigue(gym,now)).put("cardio",GymAnalysis.cardio(gym,r.filter{it.metric=="heart_rate"},now)?:cardioCard).put("opengym",JSONObject().put("available",gym.available).put("workouts",gym.workouts.size).put("synced_at",gym.syncedAt?.toString()?:JSONObject.NULL)).put("daily",quality).put("daily_records",daily).put("step_overlap_exclusions",ambiguous).put("workout_marker_errors",malformed).put("open_workout",open!=null)
 }
}
class IntelligenceProvider:ContentProvider(){
 override fun onCreate()=true
 override fun call(method:String,arg:String?,extras:Bundle?):Bundle{
  val c=requireNotNull(context)
  c.enforceCallingOrSelfPermission("ie.cataphract.tracker.permission.FITNESS_INTELLIGENCE","Same-signed app required")
  require(method=="summary" || method=="sync")
  val sync=if(method=="sync"){Thread{runCatching{OpenGymImport.sync(c)}.onFailure{android.util.Log.w("CataphractSentinel","OpenGym sync",it)};IntelligenceCache.request(c)}.start();"Sync requested; refresh shortly"}else null
  return Bundle().apply{putString("json",IntelligenceCache.read(c).toString());if(sync!=null)putString("sync",sync)}
 }
 override fun query(u:Uri,p:Array<out String>?,s:String?,a:Array<out String>?,o:String?):Cursor?=null
 override fun getType(u:Uri):String?=null
 override fun insert(u:Uri,v:ContentValues?):Uri?=null
 override fun delete(u:Uri,s:String?,a:Array<out String>?)=0
 override fun update(u:Uri,v:ContentValues?,s:String?,a:Array<out String>?)=0
}

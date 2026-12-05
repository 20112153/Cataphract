package ie.cataphract.tracker

import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.Duration
import kotlin.math.abs
import java.util.Locale

object GymAnalysis {
 data class SetRecord(val workout:String,val exercise:String,val label:String,val at:Instant?,val unit:String,val raw:JSONObject,val start:Instant?,val end:Instant?)
 data class Workout(val id:String,val name:String,val start:Instant?,val end:Instant?,val sets:List<SetRecord>)
 data class Data(val workouts:List<Workout>,val available:Boolean,val syncedAt:Instant?)
 private fun stamp(o:JSONObject,k:String)=o.optLong(k,0).takeIf{it in 946684800000L..4102444800000L}?.let(Instant::ofEpochMilli)
 fun read(f:File):Data{
  if(!f.isFile)return Data(emptyList(),false,null)
  return runCatching{
   val o=ie.cataphract.shared.OpenGymFormat.validate(f.readBytes())
   val unit=o.optString("unit","unknown");val a=o.getJSONArray("workouts")
   val ws=(0 until a.length()).map{ i->
    val w=a.getJSONObject(i);val id=w.getString("id");val start=stamp(w,"start");val end=stamp(w,"end")
    val list=mutableListOf<SetRecord>()
    val es=w.getJSONArray("entries")
    for(j in 0 until es.length()){
     val e=es.getJSONObject(j);val ex=e.getString("id")
     val label=e.optString("name").ifBlank{e.optString("label")}.ifBlank{"Exercise "+ex}
     val ss=e.getJSONArray("sets")
     for(k in 0 until ss.length()){
      val s=ss.getJSONObject(k)
      if(s.optBoolean("done",false))list.add(SetRecord(id,ex,label,stamp(s,"at"),s.optString("unit",e.optString("unit",unit)),s,start,end))
     }
    }
    Workout(id,w.optString("name",id),start,end,list)
   }
   Data(ws.sortedBy{it.end ?: Instant.EPOCH},true,Instant.ofEpochMilli(f.lastModified()))
  }.getOrDefault(Data(emptyList(),false,null))
 }
 private fun card(h:String,d:String)=JSONObject().put("headline",h).put("detail",d)
 private fun num(s:JSONObject,k:String)=s.optDouble(k,Double.NaN).takeIf{it.isFinite()}
 private fun median(v:List<Double>):Double?{if(v.isEmpty())return null;val x=v.sorted();return (x[(x.size-1)/2]+x[x.size/2])/2}
 private fun f(n:Double)=String.format(Locale.US,"%.1f",n)
 private fun work(s:SetRecord):Boolean{
  val t=s.raw.optString("type",s.raw.optString("kind","")).lowercase()
  return !s.raw.optBoolean("warmup",false) && !s.raw.optBoolean("warmUp",false) && t !in listOf("warmup","warm-up","warm_up","drop","restpause","rest-pause") && num(s.raw,"w")!=null && (num(s.raw,"r")?:0.0)>0
 }
 fun fatigue(d:Data,now:Instant):JSONObject{
  if(!d.available)return card("Connect OpenGym","No imported OpenGym history. Configure Cataphract Phone to read OpenGym backups.")
  val ws=d.workouts.filter{it.end?.let{t->t<=now}==true}
  val latest=ws.lastOrNull()?:return card("No completed workouts","OpenGym history is empty or lacks completed sessions.")
  val prior=ws.dropLast(1).takeLast(15)
  val matches=mutableListOf<Double>();val detail=mutableListOf<String>()
  latest.sets.filter(::work).groupBy{Triple(it.exercise,it.unit,num(it.raw,"w"))}.forEach{(key,sets)->
   val current=sets.maxOf{num(it.raw,"r")!!}
   val history=prior.flatMap{it.sets.filter{r->work(r)&&Triple(r.exercise,r.unit,num(r.raw,"w"))==key}.takeIf{it.isNotEmpty()}?.let{v->listOf(v.maxOf{num(it.raw,"r")!!})}?:emptyList()}
   val base=median(history)
   if(history.size>=2 && base!=null && base>0){matches.add((current/base-1)*100);detail.add(sets.first().label+" "+key.third+" "+key.second+": "+f(current)+" vs "+f(base)+" reps ("+history.size+" sessions)")}
  }
  val change=median(matches)
  val last=latest.end
  val age=if(last!=null)Duration.between(last,now).toHours() else -1
  val h=if(change==null)"Need matched loads" else if(age>168)"Old workout" else (if(change>0)"+" else "")+f(change)+"% reps"
  val wCount=latest.sets.count(::work)
  return card(h,"OpenGym: "+latest.name+"\nCompleted sets with reps/load: "+wCount+"\nFinished: "+latest.end+"\nMatched-load best reps change: "+(change?.let{f(it)+"%"}?:"unavailable")+"\n"+detail.take(8).joinToString("\n")+"\nPerformance proxy only; not physiological fatigue. Same exercise ID and recorded unit; prior 15 completed sessions. Warmup flags excluded where identifiable.")
 }
 fun cardio(d:Data,hr:List<Intelligence.R>,now:Instant):JSONObject?{
  data class Trial(val s:SetRecord,val speed:Double,val grade:Double,val minutes:Double,val hr:Double,val points:Int)
  val trials=mutableListOf<Trial>()
  d.workouts.flatMap{it.sets}.forEach{s->
   val at=s.at?:return@forEach;val start=s.start?:return@forEach;val end=s.end?:return@forEach
   val speed=num(s.raw,"speed")?:return@forEach;val grade=num(s.raw,"incline")?:return@forEach
   val min=num(s.raw,"min")?:return@forEach
   if(speed<=0||min !in 6.0..180.0||at>now||at> end.plusSeconds(30)||at.minusSeconds((min*60).toLong())<start.minusSeconds(30))return@forEach
   // OpenGym at is completion/tick time, not necessarily exact sensor session end.
   val readings=hr.filter{it.t>=at.minusSeconds(120)&&it.t<=at&&it.n!=null&&it.n!!>0}.distinctBy{it.t}
   if(readings.size<5||Duration.between(readings.first().t,readings.last().t).seconds<60)return@forEach
   val m=median(readings.mapNotNull{it.n})?:return@forEach
   trials.add(Trial(s,speed,grade,min,m,readings.size))
  }
  val sorted=trials.sortedBy{it.s.at};val last=sorted.lastOrNull()?:return null
  val prev=sorted.dropLast(1).filter{it.s.exercise==last.s.exercise && it.speed==last.speed&&it.grade==last.grade&&abs(it.minutes-last.minutes)<0.01}.takeLast(5)
  val base=median(prev.map{it.hr});val change=base?.let{last.hr-it}
  return card(if(change==null)f(last.hr)+" bpm" else (if(change>0)"+" else "")+f(change)+" bpm",
   "OpenGym cardio: "+last.s.label+"\nRecorded speed "+last.speed+"; incline "+last.grade+"; "+last.minutes+" min\nApproximate final 2-min HR: "+f(last.hr)+" bpm ("+last.points+" points)\nMatched prior median: "+(base?.let{f(it)+" bpm"}?:"none")+" ("+prev.size+" sessions)\nSet tick time used as estimated end; not an exact exercise timestamp. Compare only identical workload fields. Use standard benchmark for more precise coverage.")
 }
 fun workoutWindows(d:Data)=d.workouts.mapNotNull{w->val a=w.start;val b=w.end;if(a!=null&&b!=null&&b>a&&Duration.between(a,b).seconds<=21600)Intelligence.Window(a,b)else null}.sortedBy{it.a}.fold(mutableListOf<Intelligence.Window>()){acc,w->
  val prev=acc.lastOrNull();if(prev!=null&&w.a<=prev.b){acc[acc.lastIndex]=Intelligence.Window(prev.a,maxOf(prev.b,w.b))}else acc.add(w);acc
 }
}

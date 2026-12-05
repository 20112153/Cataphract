package ie.cataphract.phone
import android.content.Context
import org.json.*
import java.io.File
import java.time.*
import java.util.zip.ZipFile
import kotlin.math.*
import java.util.Locale
import java.security.MessageDigest

object AnomalyEngine {
 data class Sample(val t:Long,val kind:String,val value:String,val zone:String)
 data class Workout(val id:String,val name:String,val start:Long,val end:Long,val json:JSONObject)
 data class Bin(val t:Long,val end:Long,val value:Double,val count:Int,val context:String,val key:String,val day:String)
 private fun med(v:List<Double>):Double {val s=v.sorted();return (s[(s.size-1)/2]+s[s.size/2])/2}
 private fun list(a:JSONArray?)=(0 until (a?.length()?:0)).mapNotNull{a?.optJSONObject(it)}
 private fun fmt(v:Double)=String.format(Locale.US,"%.1f",v)
 private fun id(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString(""){"%02x".format(it.toInt() and 255)}
 private fun event(kind:String,key:String,from:Long,to:Long,value:Double,base:List<Double>,unit:String,context:String,n:Int,explanation:String,extra:String,identity:String,zone:String,noise:Double):JSONObject{
  val m=med(base);val mad=med(base.map{abs(it-m)});val scale=max(noise,1.4826*mad);val delta=value-m
  return JSONObject().put("id",id(kind+"|"+identity)).put("kind",kind).put("key",key).put("start",from).put("end",to).put("zone",zone)
   .put("observed",value).put("baseline",m).put("delta",delta).put("percent",if(m!=0.0)delta/m*100 else JSONObject.NULL)
   .put("mad",mad).put("robust_score",abs(delta)/scale).put("baseline_n",base.size).put("samples",n).put("unit",unit)
   .put("direction",if(delta>0)"high" else "low").put("context",context).put("explanation",explanation).put("evidence",extra)
 }
 fun detect(zipFile:File,music:List<ResonanceExport.Span>):List<JSONObject>{
  val rows=mutableListOf<Sample>();var gym=JSONObject()
  ZipFile(zipFile).use{zip->
   val e=zip.getEntry("metrics.csv")?:error("Missing metrics")
   zip.getInputStream(e).bufferedReader().useLines{lines->lines.drop(1).forEach{line->
    val a=line.split(',');if(a.size<7||a[1] !in setOf("heart_rate","activity_state","fitness_lab_rest_quiet_hr_median","fitness_intel_cardio_result"))return@forEach
    val t=runCatching{Instant.parse(a[0]).toEpochMilli()}.getOrNull()?:return@forEach
    if(t>System.currentTimeMillis()+60000L)return@forEach
    rows.add(Sample(t,a[1],a[2],a[5]))
   }}
   zip.getEntry("opengym-workouts.json")?.let{entry->if(entry.size in 1..16L*1024*1024)gym=JSONObject(zip.getInputStream(entry).bufferedReader().use{it.readText()})}
  }
  val ws=list(gym.optJSONArray("workouts")).mapNotNull{w->
   val a=w.optLong("start");val b=w.optLong("end");if(a>0 && b>a && b-a<=21600000L)Workout(w.optString("id"),w.optString("name","OpenGym workout"),a,b,w)else null
  }.sortedBy{it.end}
  val states=rows.filter{it.kind=="activity_state"}.distinctBy{it.t to it.value}.sortedBy{it.t}
  fun zone(s:Sample)=runCatching{ZoneId.of(s.zone)}.getOrDefault(ZoneId.systemDefault())
  val hr=rows.filter{it.kind=="heart_rate" && (it.value.toDoubleOrNull()?:0.0) in 30.0..240.0}.distinctBy{it.t to it.value}.groupBy{it.t/60000L}
  val bins=hr.values.mapNotNull{group->
   val g=group.sortedBy{it.t};if(g.size<2 || g.last().t-g.first().t<10000L)return@mapNotNull null
   val s=g.first();val t=s.t;val z=Instant.ofEpochMilli(t).atZone(zone(s));val w=ws.lastOrNull{t>=it.start&&t<=it.end}
   val st=states.lastOrNull{it.t<=t&&t-it.t<=4*3600000L}
   val state=when{w!=null->"Workout: "+w.name;st?.value?.contains("ASLEEP",true)==true->"Observed asleep";st?.value?.contains("PASSIVE",true)==true->"Passive state (not necessarily resting)";st?.value?.contains("EXERCISE",true)==true->"Exercise, workload unknown";else->"Activity unknown"}
   val key=when{w!=null->"workout:"+w.name+":"+(t-w.start)/900000L;state.startsWith("Observed asleep")->"sleep";state.startsWith("Passive")->"passive:"+(z.hour/4);else->"unknown:"+(z.hour/4)}
   Bin(t,g.last().t,med(g.map{it.value.toDouble()}),g.size,state,key,z.toLocalDate().toString())
  }.sortedBy{it.t}
  val result=mutableListOf<JSONObject>()
  val pending=mutableListOf<Pair<Bin,List<Double>>>()
  fun flush(){
   if(pending.size>=3){
    val a=pending.first().first;val b=pending.last().first
    if(b.end-a.t>=120000L){
     val base=pending.first().second;val obs=med(pending.map{it.first.value})
     val confidence=if(a.key.startsWith("unknown"))"Limited: activity not known" else "Moderate: context matched, intensity may differ"
     result.add(event("Heart rate deviation",a.key,a.t,b.end,obs,base,"bpm",a.context,pending.sumOf{it.first.count},
      "Possible contributors: different activity intensity, heat, hydration, stress or sensor error. No cause established.",
      "Sustained deviation across "+pending.size+" observed minute bins. "+confidence,"hr:"+a.key+":"+a.t/60000L,rows.firstOrNull{it.t==a.t}?.zone?:"",5.0))
    }
   };pending.clear()
  }
  val byKey=bins.groupBy{it.key}
  val baselines=mutableMapOf<Pair<String,String>,List<Double>>()
  for(b in bins){
   val base=baselines.getOrPut(b.key to b.day){
    val previous=byKey[b.key].orEmpty().filter{it.day<b.day && b.t-it.t<=28*86400000L && it.t<b.t}
    if(previous.map{it.day}.distinct().size>=3 && previous.size>=30)previous.map{it.value} else emptyList()
   }
   if(base.isEmpty()){flush();continue}
   val m=med(base);val mad=med(base.map{abs(it-m)});val delta=b.value-m
   val floor=if(b.key.startsWith("unknown"))25.0 else 15.0
   val yes=abs(delta)>=max(floor,3.5*max(5.0,1.4826*mad))
   if(!yes){flush();continue}
   val last=pending.lastOrNull()
   if(last!=null&&(last.first.key!=b.key||b.t-last.first.t>90000L||(last.first.value-med(last.second)>0)!=(delta>0)))flush()
   pending.add(b to base)
  };flush()
  val unit=gym.optString("unit","unknown")
  data class Strength(val w:Workout,val key:String,val label:String,val v:Double,val t:Long,val detail:String,val unit:String)
  val strength=mutableListOf<Strength>()
  for(w in ws){
   for(e in list(w.json.optJSONArray("entries"))){
    val ex=e.optString("id");if(ex.isBlank())continue
    val label=e.optString("name").ifBlank{e.optString("label")}.ifBlank{"Exercise ID "+ex}
    val sets=list(e.optJSONArray("sets")).filter{s->
     val reps=s.optDouble("r");val load=s.optDouble("w");val type=s.optString("type",s.optString("kind","")).lowercase()
     s.optBoolean("done") && reps in 1.0..10.0 && load.isFinite() && load>0 && !s.optBoolean("warmup")&&!s.optBoolean("warmUp")&&type !in setOf("warmup","warm-up","drop","restpause","rest-pause")
    }
    val best=sets.maxByOrNull{it.optDouble("w")*(1+it.optDouble("r")/30.0)}?:continue
    val u=best.optString("unit",e.optString("unit",unit));if(u !in setOf("kg","lb","lbs"))continue
    val at=best.optLong("at").takeIf{it in w.start..w.end}?:w.end
    strength.add(Strength(w,ex+"|"+u,label,best.optDouble("w")*(1+best.optDouble("r")/30.0),at,"${best.optDouble("w")} $u x ${best.optInt("r")} reps",u))
   }
  }
  for((key,group) in strength.groupBy{it.key}){
   val best=group.groupBy{it.w.id}.values.map{it.maxByOrNull{v->v.v}!!}.sortedBy{it.w.end}
   for((i,s) in best.withIndex()){
    val base=best.take(i).takeLast(8).map{it.v};if(base.size<3)continue
    val m=med(base);val mad=med(base.map{abs(it-m)});if(abs(s.v-m)<max(m*.10,3.5*max(m*.025,1.4826*mad)))continue
    result.add(event("Strength performance deviation",key,s.t,s.t,s.v,base,s.unit,s.w.name+" | "+s.label,1,
     "Possible differences in effort, exercise technique, rest, fatigue or progression. Estimated 1RM is a performance proxy, not a measured maximum.",
     s.detail+"; compared with prior best sets of same recorded exercise and unit.",s.w.id+":"+key,"",m*.025))
   }
  }
  for((name,group) in ws.groupBy{it.name}){
   for((i,w) in group.withIndex()){
    val base=group.take(i).takeLast(8).map{(it.end-it.start)/60000.0};if(base.size<3)continue
    val dur=(w.end-w.start)/60000.0;val m=med(base);val mad=med(base.map{abs(it-m)})
    if(abs(dur-m)<max(10.0,max(m*.25,3.5*max(3.0,1.4826*mad))))continue
    result.add(event("Workout duration deviation",name,w.start,w.end,dur,base,"min",w.name,1,"Potentially changed workout volume, rest periods, interruptions or logging habits. Actual cause unknown.","Completed session duration compared with prior sessions of the same name.",w.id,"",3.0))
   }
  }
  // Standardised cardio observations: exact workload and sufficient measured coverage.
  data class Trial(val t:Long,val label:String,val key:String,val hr:Double,val n:Int,val start:Long,val zone:String,val evidence:String)
  val trials=mutableListOf<Trial>()
  for(s in rows.filter{it.kind=="fitness_intel_cardio_result"}){
   val a=s.value.split('|');if(a.size<4)continue
   val speed=a[0].toDoubleOrNull()?:continue;val grade=a[1].toDoubleOrNull()?:continue
   val bpm=a[2].toDoubleOrNull()?:continue;val coverage=a[3].toDoubleOrNull()?:continue
   if(bpm !in 30.0..240.0||coverage<60)continue
   trials.add(Trial(s.t,"Standardised cardio test","manual:$speed:$grade",bpm,coverage.toInt(),s.t-120000L,s.zone,"Final 2-min window; reported coverage ${coverage.toInt()} s."))
  }
  val rawHr=rows.filter{it.kind=="heart_rate" && (it.value.toDoubleOrNull()?:0.0) in 30.0..240.0}.distinctBy{it.t}.sortedBy{it.t}
  for(w in ws)for(e in list(w.json.optJSONArray("entries")))for(s in list(e.optJSONArray("sets"))){
   if(!s.optBoolean("done"))continue
   val speed=s.optDouble("speed");val grade=s.optDouble("incline");val min=s.optDouble("min");val at=s.optLong("at")
   if(!speed.isFinite()||speed<=0||!grade.isFinite()||min !in 6.0..180.0||at !in w.start..w.end||at-(min*60000).toLong()<w.start-30000)continue
   val g=rawHr.filter{it.t in at-120000L..at}
   if(g.size<5||g.last().t-g.first().t<60000L)continue
   trials.add(Trial(at,w.name,"gym:"+e.optString("id")+":$speed:$grade:$min",med(g.map{it.value.toDouble()}),g.size,at-120000L,g.first().zone,"Speed $speed, grade $grade, duration $min min; final 2-min window estimated using OpenGym set completion timestamp."))
  }
  for((key,group) in trials.groupBy{it.key}){
   val sorted=group.sortedBy{it.t}
   for((i,s) in sorted.withIndex()){
    val base=sorted.take(i).filter{s.t-it.t>3600000L}.takeLast(8).map{it.hr};if(base.size<3)continue
    val m=med(base);val mad=med(base.map{abs(it-m)});if(abs(s.hr-m)<max(8.0,3.5*max(3.0,1.4826*mad)))continue
    result.add(event("Cardio HR deviation",key,s.start,s.t,s.hr,base,"bpm",s.label,s.n,"Different exercise demand, recovery, heat or hydration may contribute. Same recorded workload does not prove equal physiological demand.",s.evidence,key+":"+s.t,s.zone,3.0))
   }
  }
  val quiet=rows.filter{it.kind=="fitness_lab_rest_quiet_hr_median" && (it.value.toDoubleOrNull()?:0.0) in 30.0..180.0}.sortedBy{it.t}
  for(s in quiet){
   val day=Instant.ofEpochMilli(s.t).atZone(zone(s)).toLocalDate()
   val base=quiet.filter{it.t<s.t && s.t-it.t<=28*86400000L && Instant.ofEpochMilli(it.t).atZone(zone(it)).toLocalDate()<day}.groupBy{Instant.ofEpochMilli(it.t).atZone(zone(it)).toLocalDate()}.values.map{med(it.map{r->r.value.toDouble()})}
   if(base.size<3)continue
   val m=med(base);val mad=med(base.map{abs(it-m)});val v=s.value.toDouble()
   if(abs(v-m)<max(7.0,3.5*max(2.0,1.4826*mad)))continue
   result.add(event("Quiet HR deviation","quiet",s.t,s.t,v,base,"bpm","Manual quiet-HR measurement",1,"Sleep, stress, hydration, illness, stimulants or recovery may affect quiet HR. No cause established.","Validated quiet-session median compared with prior daily medians.","quiet:"+s.t,s.zone,2.0))
  }

  for(o in result){
   val a=o.getLong("start");val b=o.getLong("end");val mid=a+(b-a)/2
   val tracks=listOf(a,mid,b).mapNotNull{ResonanceExport.match(music,it)?.event}.distinctBy{it.optString("title")+"|"+it.optString("artist")}
   o.put("music",if(tracks.isEmpty())"No reliable playback match" else tracks.joinToString("; "){it.optString("title")+" - "+it.optString("artist")})
   val preceding=ws.lastOrNull{it.end<a && a-it.end<=2*3600000L}
   o.put("preceding",if(preceding==null)"No completed OpenGym workout recorded in previous 2h" else preceding.name+" ended "+(a-preceding.end)/60000L+" min earlier")
   o.put("cause_confidence","Unestablished; observed timing does not demonstrate causation")
  }
  return result.filter{it.getLong("start")>=System.currentTimeMillis()-32*86400000L}.distinctBy{it.getString("id")}.sortedByDescending{it.getLong("start")}
 }
}

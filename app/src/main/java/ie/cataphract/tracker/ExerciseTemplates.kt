package ie.cataphract.tracker
import kotlin.math.sqrt
object ExerciseTemplates {
 data class Example(val label:String,val vector:List<Double>)
 fun vector(accel:List<List<Float>>,gyro:List<List<Float>>):List<Double>?{
  if(accel.size<50||gyro.size<50)return null
  fun rms(x:List<List<Float>>)= (0..2).map{i->sqrt(x.map{it[i].toDouble()*it[i]}.average())}
  fun normalize(x:List<Double>):List<Double>{val s=sqrt(x.sumOf{it*it});return if(s>0)x.map{it/s}else x}
  return (normalize(rms(accel))+normalize(rms(gyro))+normalize((0..2).map{i->accel.map{it[i].toDouble()}.average()})).takeIf{it.all(Double::isFinite)}
 }
 private fun dist(a:List<Double>,b:List<Double>)=sqrt(a.zip(b).sumOf{(x,y)->(x-y)*(x-y)})
 fun classify(vector:List<Double>,raw:List<Example>):String?{
  val examples=raw.filter{it.vector.size==vector.size && it.vector.all(Double::isFinite)}
      .groupBy{it.label.lowercase()}.filterValues{it.size>=3}.values.flatMap{it.takeLast(10)}
  if(examples.map{it.label.lowercase()}.distinct().size<2)return null
  fun nearest(v:List<Double>,set:List<Example>):Pair<String,Double>?{
   val ranks=set.groupBy{it.label.lowercase()}.map{(_,xs)->xs.last().label to xs.map{dist(v,it.vector)}.sorted().take(2).average()}.sortedBy{it.second}
   if(ranks.size<2||ranks[1].second<=0)return null
   return ranks[0].first to (ranks[0].second/ranks[1].second)
  }
  val correct=examples.indices.count{i->nearest(examples[i].vector,examples.filterIndexed{j,_->i!=j})?.let{it.first.equals(examples[i].label,true)&&it.second<=0.85}==true}
  if(correct.toDouble()/examples.size<0.80)return null
  val result=nearest(vector,examples)?:return null
  return result.first.takeIf{result.second<=0.65}
 }
}

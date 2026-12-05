package ie.cataphract.tracker

import kotlin.math.sqrt

/** Experimental cycle detector for repeated wrist motion. No claim of automatic exercise recognition. */
object MotionAnalysis {
 data class Point(val ms:Long,val magnitude:Double)
 data class Result(val peaks:Int,val cycleSeconds:Double?,val confidence:String)
 fun analyse(input:List<Point>):Result{
  val x=input.filter{it.magnitude.isFinite() && it.magnitude>=0}.sortedBy{it.ms}.distinctBy{it.ms}
  if(x.size<50 || x.last().ms-x.first().ms<2000)return Result(0,null,"insufficient")
  val smooth=x.mapIndexed{i,p->Point(p.ms,x.subList((i-2).coerceAtLeast(0),(i+3).coerceAtMost(x.size)).map{it.magnitude}.average())}
  val sorted=smooth.map{it.magnitude}.sorted()
  val low=sorted[sorted.size/5];val high=sorted[(sorted.size*9/10).coerceAtMost(sorted.lastIndex)]
  if(high-low<0.20)return Result(0,null,"low_motion")
  val threshold=low+0.55*(high-low)
  val peaks=mutableListOf<Point>()
  for(i in 1 until smooth.lastIndex){
   val a=smooth[i]
   if(a.magnitude>=threshold && a.magnitude>smooth[i-1].magnitude && a.magnitude>=smooth[i+1].magnitude){
    val prior=peaks.lastOrNull()
    if(prior==null || a.ms-prior.ms>=650)peaks.add(a)
    else if(a.magnitude>prior.magnitude)peaks[peaks.lastIndex]=a
   }
  }
  val gaps=peaks.zipWithNext().map{(a,b)->(b.ms-a.ms)/1000.0}.filter{it in 0.65..12.0}.sorted()
  if(gaps.size<2)return Result(peaks.size,null,"insufficient_cycles")
  val med=(gaps[(gaps.size-1)/2]+gaps[gaps.size/2])/2
  val mean=gaps.average();val cv=sqrt(gaps.map{(it-mean)*(it-mean)}.average())/mean
  val good=gaps.size==peaks.size-1 && cv<=0.35
  return Result(peaks.size,if(good)med else null,if(good)"regular_cycles" else "irregular")
 }
}

import ie.cataphract.tracker.*
import java.io.File
import java.time.Instant
import kotlin.math.*
fun main(args:Array<String>){
 val dir=File(args[0]);dir.mkdirs()
 val flat=(0..200).map{MotionAnalysis.Point(it*50L,0.02)}
 check(MotionAnalysis.analyse(flat).cycleSeconds==null)
 val trace=(0..199).map{MotionAnalysis.Point(it*50L,0.2+2*(1+cos(2*PI*it*0.05/2.0)))}
 val m=MotionAnalysis.analyse(trace)
 check(m.cycleSeconds!=null && abs(m.cycleSeconds!!-2.0)<0.15 && m.peaks in 3..5){"Synthetic cycle: $m"}
 val a=listOf(1.0,0.0,0.0);val b=listOf(0.0,1.0,0.0)
 val examples=(0..3).flatMap{j->listOf(ExerciseTemplates.Example("A",listOf(1.0,j*0.01,0.0)),ExerciseTemplates.Example("B",listOf(j*0.01,1.0,0.0)))}
 check(ExerciseTemplates.classify(a,emptyList())==null)
 check(ExerciseTemplates.classify(a,examples)=="A")
 check(ExerciseTemplates.classify(b,examples)=="B")
 check(ExerciseTemplates.classify(listOf(.5,.5,0.0),examples)==null)
 val f=File(dir,"records.csv")
 val row="2026-11-29T08:00:00Z,heart_rate,65,bpm,,Europe/Dublin,wear_health_services"
 f.writeText(Archive.DETAIL_HEADER+"\n"+row+"\n"+row+"\nmalformed\n2026-11-29T08:01:00Z,fitness_lab_set_gyro,1|2|3,rad/s_xyz,,Europe/Dublin,android_sensor_lab\n2026-11-29T08:02:00Z,fitness_intel_cardio_result,6.0|8.0|120|90,benchmark,,Europe/Dublin,android_sensor_lab\n")
 val rr=Intelligence.read(f,Instant.parse("2026-11-29T12:00:00Z"))
 check(rr.size==2 && rr.first().n==65.0 && rr.last().metric=="fitness_intel_cardio_result")
 val zip=File(dir,"fixture.zip")
 check(runCatching{Archive.write(zip,File(dir,"missing"),f,"{}")}.isFailure)
 f.writeText(f.readText().replace("malformed\n",""))
 check(Archive.write(zip,File(dir,"missing"),f,"{}")==4)
 java.util.zip.ZipFile(zip).use{check(it.getEntry("metrics.json")!=null);check(it.getEntry("metadata.json")!=null)}
 println("PASS: cycle detection, abstention, personal classification, timestamp parsing, deduplication, malformed row handling, archive preservation.")
}

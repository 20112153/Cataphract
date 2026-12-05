import ie.cataphract.tracker.Archive
import java.io.File
fun main(args:Array<String>){
 val dir=File(args[0]); dir.mkdirs()
 val legacy=File(dir,"legacy.csv"); legacy.writeText(Archive.HEADER+"\n2026-11-28T09:00:00Z,heart_rate,72,bpm\n")
 val detail=File(dir,"detail.csv"); detail.writeText(Archive.DETAIL_HEADER+"\n2026-11-28T10:00:00Z,steps_daily,1200,steps,2026-11-28T00:00:00Z,Europe/Dublin,wear_health_services\n2026-11-28T11:00:00Z,activity_state,asleep,state,,Europe/Dublin,wear_health_services\n")
 val zip=File(dir,"sample.zip"); check(Archive.write(zip,legacy,detail,"{\"synthetic\":true}")==3); check(Archive.sha256(zip).length==64)
 val missing=File(dir,"missing"); check(Archive.write(File(dir,"empty.zip"),missing,missing,"{}")==0)
 val bad=File(dir,"bad.csv"); bad.writeText("bad header\n"); check(runCatching { Archive.write(File(dir,"bad.zip"),bad,missing,"{}") }.isFailure)
 println("PASS: mixed legacy/current records, missing logs, malformed header, checksum")
}

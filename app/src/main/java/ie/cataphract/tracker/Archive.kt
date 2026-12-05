package ie.cataphract.tracker

import java.io.File
import java.io.OutputStreamWriter
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Platform-independent archive writer; intentionally does not aggregate daily totals. */
object Archive {
    const val HEADER = "timestamp_utc,metric,value,unit"
    const val DETAIL_HEADER = "timestamp_utc,metric,value,unit,interval_start_utc,zone_id,source"
    fun quote(s: String): String = buildString {
        append('"'); s.forEach { c -> when(c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if(c.code < 32) append("\\u%04x".format(c.code)) else append(c)
        } }; append('"')
    }
    fun sha256(f: File): String {
        val digest=MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> val buf=ByteArray(32768); while(true){val n=input.read(buf); if(n<0)break; digest.update(buf,0,n)} }
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    fun write(out: File, legacy: File, detailed: File, metadata: String, openGym: File?=null): Int =
        writeInternal(out,legacy,detailed,metadata,openGym,true)
    fun writeCompact(out: File, legacy: File, detailed: File, metadata: String, openGym: File?=null): Int =
        writeInternal(out,legacy,detailed,metadata,openGym,false)
    private fun writeInternal(out: File, legacy: File, detailed: File, metadata: String, openGym: File?, includeJson:Boolean): Int {
        var count=0
        ZipOutputStream(out.outputStream().buffered(65536)).use { zip ->
            if(!includeJson)zip.setLevel(java.util.zip.Deflater.BEST_SPEED)
            zip.putNextEntry(ZipEntry("metadata.json")); zip.write(metadata.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            if(openGym?.isFile==true){zip.putNextEntry(ZipEntry("opengym-workouts.json"));openGym.inputStream().use{it.copyTo(zip)};zip.closeEntry()}
            // Snapshots are captured under Core's writer lock before this method runs.
            val sources=listOf(legacy to HEADER, detailed to DETAIL_HEADER)
            val valid=sources.filter { (f,_) -> f.isFile && f.length()>0 }
            fun rows(consumer:(List<String>)->Unit){
                valid.forEach { (f,header) -> f.bufferedReader().useLines { lines ->
                    val it=lines.iterator(); require(it.hasNext() && it.next()==header){"Unexpected log header"}
                    while(it.hasNext()) { val line=it.next(); if(line.isBlank())continue; val cells=line.split(','); require(cells.size==if(header==HEADER)4 else 7){"Malformed metric row"}; consumer(if(cells.size==4) cells+listOf("","","legacy_cataphract") else cells) }
                } }
            }
            zip.putNextEntry(ZipEntry("metrics.csv"))
            val csv=OutputStreamWriter(zip,Charsets.UTF_8).buffered(65536)
            csv.write(DETAIL_HEADER);csv.write("\n")
            valid.forEach{(f,header)->
                f.bufferedReader(bufferSize=65536).use{reader->
                    require(reader.readLine()==header){"Unexpected log header"}
                    while(true){
                        val line=reader.readLine()?:break
                        if(line.isBlank())continue
                        require(line.count{it==','}==if(header==HEADER)3 else 6){"Malformed metric row"}
                        csv.write(line)
                        if(header==HEADER)csv.write(",,,legacy_cataphract")
                        csv.write("\n");count++
                    }
                }
            }
            csv.flush();zip.closeEntry()
            if(includeJson){
            zip.putNextEntry(ZipEntry("metrics.json")); val writer=OutputStreamWriter(zip,Charsets.UTF_8); writer.write("[\n"); var first=true
            val keys=DETAIL_HEADER.split(',')
            rows { cells -> if(!first)writer.write(",\n"); first=false; writer.write(keys.zip(cells).joinToString(",","{","}"){(k,v)->quote(k)+":"+if(v.isEmpty())"null" else if(k=="value" && v.toDoubleOrNull()?.isFinite()==true) v.toDouble().toString() else quote(v)}) }
            writer.write("\n]\n"); writer.flush(); zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("ANALYSIS.txt")); zip.write(("UTC timestamps. interval_start_utc and zone_id may be missing on older rows. Daily metrics are cumulative local-day totals: do not sum them. Delta metrics are interval values; avoid overlap and deduplicate repeated intervals. Calories include resting expenditure; do not add workout calories again. Sleep state is not sleep staging. Missing metrics mean unavailable, not zero. Historical Mi Fitness private data are not included. The optional opengym-workouts.json is the most recently synced OpenGym backup workout subset, with original workout IDs, entry IDs, sets, timestamps, units and available effort/cardio fields. It is authoritative for gym session data; old Cataphract manual logs are retained only as historical raw observations. Do not add workouts or calories twice. Battery rows sharing a UTC timestamp form one snapshot. Drain rows represent the interval from interval_start_utc, with matching observed profile/settings and unplugged endpoints; intervening charging or manual changes can be missed. Compare matched usage periods, not instantaneous current or individual setting causality. Current is signed uA; charge counter is uAh, voltage mV. Missing values are unsupported or unknown. battery_attribution_* rows are cumulative Android BatteryStats model estimates at each snapshot, NOT measured consumption or interval deltas. Component totals and UID totals overlap and may disagree with computed drain. Never sum the two or normalize to measured drain. Use differences only for stable same-statistics epochs; discard resets or negative deltas. Shared UIDs cannot be split. fitness_lab_* rows are user-started foreground sensor sessions, grouped by mode and session_start/session_end IDs (epoch milliseconds). XYZ vector values use pipe separators in sensor coordinates, not body coordinates. HR is valid positive optical sensor output with reported accuracy; no HRV or ECG is derived. Rest medians require a complete quiet session; recovery HR change uses first valid post-stop reading, not peak-based clinical HRR. Relative elevation is barometric, not treadmill grade or distance. Partial sessions are marked. Do not double-count these with workout metrics. fitness_intel_* records include labelled set motion-cycle estimates (not true bar velocity), manually confirmed reps, timed rests, cardio workload and HR-coverage/zone estimates, optional overnight motion coverage, and manual workout markers. metadata.json fitness_intelligence may contain cached last 30 days of daily summaries (see generated_at and cache_status); raw records are authoritative, data-quality counts and personal comparisons. Missing/unmarked exercise cannot be classified as NEAT; passive activity state is not sedentary time. Overnight motion is not sleep staging. Experimental motion peaks are not validated automatic rep counts. Personal exercise classification uses labelled motion templates and may abstain; do not treat a match as ground truth. Daytime still-wrist bins do not prove sedentary posture. Sensor inventory metadata indicates exposed sensor descriptors only, not validated vendor signals. Labels may be missing because Android limits package visibility.\n").toByteArray()); zip.closeEntry()
        }
        return count
    }
}

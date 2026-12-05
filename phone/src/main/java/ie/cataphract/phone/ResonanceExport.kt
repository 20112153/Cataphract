package ie.cataphract.phone

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs

object ResonanceExport {
    private const val MAX_GAP = 90_000L
    data class Span(val start: Long, val end: Long, val event: JSONObject)
    fun spans(events: List<JSONObject>): List<Span> = events.zipWithNext().mapNotNull { (a,b) ->
        val start = a.optLong("utc_ms")
        val end = b.optLong("utc_ms")
        val gap = end - start
        val monotonicGap = b.optLong("elapsed_ms") - a.optLong("elapsed_ms")
        if (a.optString("state") != "playing" || a.optString("title").isBlank() ||
            b.optString("state") == "unknown" || a.optString("epoch") != b.optString("epoch") ||
            gap !in 1..MAX_GAP || abs(gap - monotonicGap) > 2000L) null
        else Span(start,end,a)
    }.sortedBy { it.start }

    fun match(spans: List<Span>, t: Long): Span? {
        var lo = 0
        var hi = spans.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (spans[mid].start <= t) lo = mid + 1 else hi = mid
        }
        var result: Span? = null
        var i = lo - 1
        while (i >= 0 && t - spans[i].start < MAX_GAP) {
            val s = spans[i--]
            if (t < s.end) {
                if (result != null) return null
                result = s
            }
        }
        return result
    }

    private fun csv(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    fun enrich(c: Context, original: File, output: File) = enrich(c,original,output,null,true)
    fun enrich(c: Context, original: File, output: File, expectedRows:Int?, includeJson:Boolean) {
        val log = File.createTempFile("spotify-", ".jsonl", c.cacheDir)
        try {
            SpotifyLog.snapshot(c,log)
            val observations = log.useLines { lines -> lines.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.toList() }
            val spans = spans(observations)
            ZipFile(original).use { source ->
                ZipOutputStream(output.outputStream().buffered()).use { dest ->
                    dest.setLevel(java.util.zip.Deflater.BEST_SPEED)
                    val entries = source.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if(!includeJson&&entry.name=="metrics.json")continue
                        dest.putNextEntry(ZipEntry(entry.name))
                        source.getInputStream(entry).use { it.copyTo(dest) }
                        dest.closeEntry()
                    }
                    // Date-filtered exports reconstruct only their selected JSON rows in DatedArchive.
                    // Full exports reconstruct the compatibility JSON when the watch sent CSV only.
                    if(includeJson&&source.getEntry("metrics.json")==null){
                        dest.putNextEntry(ZipEntry("metrics.json"))
                        val writer=OutputStreamWriter(dest,Charsets.UTF_8).buffered(65536)
                        val rows=source.getInputStream(source.getEntry("metrics.csv")).reader(Charsets.UTF_8).use{
                            ie.cataphract.shared.MetricsProjection.writeJson(it,writer)
                        }
                        check(expectedRows==null||rows==expectedRows){"Watch metric count mismatch"}
                        writer.flush();dest.closeEntry()
                    }else if(expectedRows!=null){
                        val rows=source.getInputStream(source.getEntry("metrics.csv")).bufferedReader().useLines{lines->lines.drop(1).count{it.isNotBlank()}}
                        check(rows==expectedRows){"Watch metric count mismatch"}
                    }
                    dest.putNextEntry(ZipEntry("anomalies.json"))
                    dest.write(runCatching{AnomalyStore.snapshot(c).toString(2)}.getOrElse{JSONObject().put("error","Anomaly review data unavailable").toString()}.toByteArray(Charsets.UTF_8));dest.closeEntry()
                    dest.putNextEntry(ZipEntry("spotify-playback.jsonl"))
                    log.inputStream().use { it.copyTo(dest) }
                    dest.closeEntry()
                    dest.putNextEntry(ZipEntry("spotify-heart-rate.csv"))
                    val writer = OutputStreamWriter(dest, Charsets.UTF_8)
                    writer.write("timestamp_utc,heart_rate_bpm,hr_source,match_status,track_id,title,artist,album,estimated_position_ms,observation_utc,observation_end_utc\n")
                    var hr = 0L
                    var matched = 0L
                    source.getInputStream(source.getEntry("metrics.csv")).bufferedReader().useLines { lines ->
                        lines.drop(1).forEach { line ->
                            val f = line.split(',')
                            if (f.size < 4 || f[1] != "heart_rate" || f[3] != "bpm") return@forEach
                            val bpm = f[2].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return@forEach
                            val t = runCatching { Instant.parse(f[0]).toEpochMilli() }.getOrNull() ?: return@forEach
                            hr++
                            val span = match(spans,t)
                            val e = span?.event
                            if (span != null && e != null) {
                                matched++
                                val duration = e.optLong("duration_ms")
                                val position = if (e.isNull("position_ms")) "" else {
                                    val p = (e.optLong("position_ms") + (t - span.start) * e.optDouble("speed",1.0)).toLong().coerceAtLeast(0)
                                    (if (duration > 0) p.coerceAtMost(duration) else p).toString()
                                }
                                writer.write(listOf(f[0], bpm.toString(), f.getOrElse(6){""}, "observed_interval",e.optString("track_id"),e.optString("title"),e.optString("artist"),e.optString("album"),position,Instant.ofEpochMilli(span.start).toString(),Instant.ofEpochMilli(span.end).toString()).joinToString(","){csv(it)}+"\n")
                            } else writer.write(listOf(f[0],bpm.toString(),f.getOrElse(6){""},"unmatched","","","","","","","").joinToString(","){csv(it)}+"\n")
                        }
                    }
                    writer.flush()
                    dest.closeEntry()
                    dest.putNextEntry(ZipEntry("spotify-analysis.json"))
                    dest.write(JSONObject().put("schema_version",1).put("observations",observations.size).put("eligible_intervals",spans.size)
                        .put("heart_rate_samples",hr).put("matched_samples",matched)
                        .put("max_observation_gap_ms",MAX_GAP)
                        .put("note","Only Spotify sessions visible to Android on this phone are recorded. UTC timestamps use device clocks; keep both clocks synchronized. Matches are inferred between consecutive observations in the same listener connection; paused, missing, ambiguous and long-gap intervals are excluded. Position is an estimate, not exact after seeks. Music associations do not demonstrate causation. Passive heart rate sampling is variable; no HRV is inferred. Use workout and activity data to control for exertion.").toString(2).toByteArray(Charsets.UTF_8))
                    dest.closeEntry()
                }
            }
        } finally { log.delete() }
    }
}

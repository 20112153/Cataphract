package ie.cataphract.phone

import org.json.JSONObject
import org.json.JSONArray
import java.io.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.zip.*

/** Inclusive local calendar dates; use a half-open instant interval, including DST. */
data class ExportPeriod(val from:LocalDate,val through:LocalDate,val zone:ZoneId){
    init{require(!through.isBefore(from)){"End date must be on or after start date"}}
    val start:Instant=from.atStartOfDay(zone).toInstant()
    val end:Instant=through.plusDays(1).atStartOfDay(zone).toInstant()
    fun contains(t:Instant)=!t.isBefore(start)&&t.isBefore(end)
    fun includes(value:String?):Boolean=parse(value)?.let(::contains)?:false
    fun label()="$from to $through"
    fun parse(value:String?):Instant?{
        val s=value?.trim()?.takeIf{it.isNotEmpty()}?:return null
        s.toLongOrNull()?.let{v->if(v in 946684800000L..4102444800000L)return Instant.ofEpochMilli(v);if(v in 946684800L..4102444800L)return Instant.ofEpochSecond(v)}
        runCatching{return Instant.parse(s)}
        runCatching{return OffsetDateTime.parse(s).toInstant()}
        runCatching{return ZonedDateTime.parse(s).toInstant()}
        runCatching{return LocalDateTime.parse(s.replace(' ','T')).atZone(zone).toInstant()}
        runCatching{return LocalDate.parse(s).atStartOfDay(zone).toInstant()}
        // Locale-specific date strings can be ambiguous: do not silently swap day and month.
        val formats=listOf("uuuu.M.d","uuuu/M/d","d/M/uuuu","M/d/uuuu","d-M-uuuu","M-d-uuuu","d.M.uuuu")
        val results=linkedSetOf<LocalDate>()
        for(pattern in formats)runCatching{results.add(LocalDate.parse(s,DateTimeFormatter.ofPattern(pattern).withResolverStyle(ResolverStyle.STRICT)))}
        return results.singleOrNull()?.atStartOfDay(zone)?.toInstant()
    }
    fun json()=JSONObject().put("from_local_date",from.toString()).put("through_local_date",through.toString()).put("zone_id",zone.id)
        .put("start_utc_inclusive",start.toString()).put("end_utc_exclusive",end.toString())
}
object DatedArchive {
    data class Result(val watchRows:Int,val nutrition:Int,val scale:Int,val workouts:Int,val omitted:Int)
    private fun entry(z:ZipOutputStream,n:String,b:ByteArray){z.putNextEntry(ZipEntry(n));z.write(b);z.closeEntry()}
    private fun json(z:ZipOutputStream,n:String,o:Any)=entry(z,n,o.toString().toByteArray(Charsets.UTF_8))
    private fun objectAt(s:ZipFile,n:String)=s.getEntry(n)?.let{e->
        require(e.size in 0..(64L*1024*1024)){"Oversized JSON: "+n}
        s.getInputStream(e).bufferedReader().use{JSONObject(it.readText())}
    }
    private fun q(s:String)="\""+s.replace("\"","\"\"")+"\""
    private fun writeRows(z:ZipOutputStream,n:String,rows:JSONArray){
        if(rows.length()==0)return
        val keys=linkedSetOf<String>()
        for(i in 0 until rows.length())rows.getJSONObject(i).keys().forEach{keys.add(it)}
        z.putNextEntry(ZipEntry(n));val w=OutputStreamWriter(z,Charsets.UTF_8)
        w.write(keys.joinToString(","){q(it)}+"\n")
        for(i in 0 until rows.length()){val r=rows.getJSONObject(i);w.write(keys.joinToString(","){q(if(r.isNull(it))"" else r.opt(it)?.toString().orEmpty())}+"\n")}
        w.flush();z.closeEntry()
    }
    // Reads RFC-style quoted cells, embedded line breaks, CRLF and alternate separators.
    internal class Csv(reader:Reader,val separator:Char){
        private val r=PushbackReader(reader.buffered(),1)
        fun next():List<String>?{
            val cells=ArrayList<String>();val v=StringBuilder();var quoted=false;var started=false
            while(true){
                val k=r.read()
                if(k<0){if(quoted)throw IOException("Unterminated quoted CSV");if(!started&&cells.isEmpty()&&v.isEmpty())return null;cells.add(v.toString());return cells}
                started=true;val c=k.toChar()
                if(quoted){
                    if(c=='"'){val n=r.read();if(n=='"'.code)v.append('"') else {quoted=false;if(n>=0)r.unread(n)}}else v.append(c)
                }else when(c){
                    '"'->if(v.isEmpty())quoted=true else v.append(c)
                    separator->{cells.add(v.toString());v.setLength(0)}
                    '\n','\r'->{if(c=='\r'){val n=r.read();if(n>=0&&n!='\n'.code)r.unread(n)};cells.add(v.toString());return cells}
                    else->v.append(c)
                }
                require(v.length<=1024*1024&&cells.size<1000){"CSV cell or row too large"}
            }
        }
    }
    private fun norm(s:String)=s.removePrefix("\uFEFF").lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]"),"")
    private data class Stats(var kept:Int=0,var outside:Int=0,var unknown:Int=0){
        fun json()=JSONObject().put("included",kept).put("outside_range",outside).put("unknown_timestamp",unknown)
    }
    private fun accept(period:ExportPeriod,raw:String?,stats:Stats):Boolean{
        val t=period.parse(raw)
        return when{t==null->{stats.unknown++;false};period.contains(t)->{stats.kept++;true};else->{stats.outside++;false}}
    }
    private fun rowTimestamp(row:JSONObject,keys:List<String>):String?=keys.firstNotNullOfOrNull{k->row.opt(k)?.takeUnless{it==JSONObject.NULL}?.toString()?.takeIf{it.isNotBlank()}}
    private fun filterArray(rows:JSONArray,period:ExportPeriod,keys:List<String>,stats:Stats):JSONArray{
        val out=JSONArray()
        for(i in 0 until rows.length()){
            val r=rows.optJSONObject(i)
            if(r==null){stats.unknown++;continue}
            if(accept(period,rowTimestamp(r,keys),stats))out.put(r)
        }
        return out
    }
    private fun gym(source:JSONObject,period:ExportPeriod,stats:Stats):JSONObject{
        val rows=filterArray(source.optJSONArray("workouts")?:JSONArray(),period,listOf("end","start","date","timestamp"),stats)
        source.put("workouts",rows)
        return source
    }
    private fun csvFilter(source:ZipFile,e:ZipEntry,z:ZipOutputStream,period:ExportPeriod,stats:Stats):Boolean{
        val sep=source.getInputStream(e).bufferedReader().use{r->val h=r.readLine()?:return false;listOf(',',';','\t').maxByOrNull{c->h.count{it==c}}?:','}
        return source.getInputStream(e).bufferedReader().use{reader->
            val csv=Csv(reader,sep);val header=csv.next()?:return@use false
            val keys=header.map(::norm)
            val dateKeys=listOf("timestamputc","timeutc","startutc","utcms","datetime","dateandtime","measurementtime","date","timestamp","time","measurementdate","recorddate")
            val ix=dateKeys.firstNotNullOfOrNull{k->keys.indexOf(k).takeIf{it>=0}}?:return@use false
            val timeIndex=keys.indexOf("time").takeIf{it>=0&&it!=ix}
            z.putNextEntry(ZipEntry(e.name));val w=OutputStreamWriter(z,Charsets.UTF_8)
            w.write(header.joinToString(","){q(it)}+"\n")
            while(true){
                val row=csv.next()?:break
                if(row.all{it.isBlank()})continue
                if(row.size!=header.size){stats.unknown++;continue}
                val raw=row[ix].replace(Regex("^([0-9]{4})\\.([0-9]{2})\\.([0-9]{2})$"),"$1-$2-$3")
                // If date and time are separate, use their combined value when ISO-style.
                val stamp=if(timeIndex!=null&&keys[ix]=="date"&&row[timeIndex].isNotBlank()&&raw.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))raw+"T"+row[timeIndex] else raw
                if(accept(period,stamp,stats))w.write(row.joinToString(","){q(it)}+"\n")
            }
            w.flush();z.closeEntry();true
        }
    }
    fun filter(input:File,output:File,period:ExportPeriod):Result {
        val report=JSONObject();val omitted=JSONArray();var watch=0;var nutrition=0;var scale=0;var workout=0
        ZipFile(input).use{s->
            val old=objectAt(s,"unified-manifest.json")?:error("Missing source coverage")
            val newCoverage=JSONObject()
            ZipOutputStream(output.outputStream().buffered()).use{z->
                // The watch uses an unquoted, fixed seven-column metric format. Regenerate JSON from the same rows.
                val metric=s.getEntry("metrics.csv")?:error("Missing watch metrics")
                val stats=Stats()
                val keys=s.getInputStream(metric).bufferedReader().use{it.readLine()?.split(',')?:error("Missing watch header")}
                require(keys.firstOrNull()=="timestamp_utc"&&keys.size in 4..7){"Unsupported watch metrics"}
                z.putNextEntry(ZipEntry("metrics.csv"))
                val mw=OutputStreamWriter(z,Charsets.UTF_8);mw.write(keys.joinToString(",")+"\n")
                s.getInputStream(metric).bufferedReader().useLines{lines->lines.drop(1).forEach{line->
                    if(line.isNotBlank()){
                        val f=line.split(',');if(f.size!=keys.size)stats.unknown++ else if(accept(period,f[0],stats))mw.write(line+"\n")
                    }
                }}
                mw.flush();z.closeEntry();watch=stats.kept;report.put("metrics.csv",stats.json())
                z.putNextEntry(ZipEntry("metrics.json"));val jw=OutputStreamWriter(z,Charsets.UTF_8);jw.write("[\n");var first=true
                s.getInputStream(metric).bufferedReader().useLines{lines->lines.drop(1).forEach{line->
                    val f=line.split(',');if(f.size==keys.size&&period.includes(f[0])){
                        val r=JSONObject();keys.zip(f).forEach{(k,v)->r.put(k,if(v.isEmpty())JSONObject.NULL else if(k=="value")v.toDoubleOrNull()?.takeIf{it.isFinite()}?:v else v)}
                        if(!first)jw.write(",\n");first=false;jw.write(r.toString())
                    }
                }}
                jw.write("\n]\n");jw.flush();z.closeEntry()
                val meta=objectAt(s,"metadata.json")?:JSONObject()
                val selectedMeta=JSONObject()
                for(k in listOf("schema_version","app_version","exported_at_utc","export_zone_id","watch_model","android_api","logging_enabled","logging_status","passive_flush_requested_successfully","opengym_sync_status"))if(meta.has(k))selectedMeta.put(k,meta.get(k))
                selectedMeta.put("selected_period",period.json()).put("scope","Date-filtered watch observations; all-time intelligence snapshot omitted")
                json(z,"metadata.json",selectedMeta)
                val entries=s.entries();val generated=hashSetOf("metrics.csv","metrics.json","metadata.json","ANALYSIS.txt","unified-manifest.json","READ_ME_FIRST.txt","spotify-analysis.json")
                while(entries.hasMoreElements()){
                    val e=entries.nextElement();val n=e.name;if(e.isDirectory||n in generated)continue
                    val f=Stats()
                    when{
                        n=="opengym-workouts.json"||n=="phone/opengym/workouts.json"->{
                            val data=gym(objectAt(s,n)?:error("Missing gym data"),period,f);json(z,n,data);if(n.startsWith("phone/"))workout=f.kept;report.put(n,f.json())
                        }
                        n=="spotify-playback.jsonl"->{
                            z.putNextEntry(ZipEntry(n));val w=OutputStreamWriter(z,Charsets.UTF_8)
                            s.getInputStream(e).bufferedReader().useLines{lines->lines.forEach{line->
                                val obj=runCatching{JSONObject(line)}.getOrNull()
                                if(obj==null)f.unknown++ else if(accept(period,obj.opt("utc_ms")?.toString(),f))w.write(obj.toString()+"\n")
                            }};w.flush();z.closeEntry();report.put(n,f.json())
                        }
                        n=="anomalies.json"->{
                            val original=objectAt(s,n)?:JSONObject();val all=original.optJSONObject("events")?:JSONObject();val kept=JSONObject()
                            all.keys().forEach{k->val a=all.optJSONObject(k);if(a==null)f.unknown++ else if(accept(period,rowTimestamp(a,listOf("start","time","timestamp")),f)){
                                a.optJSONArray("review_history")?.let{a.put("review_history",filterArray(it,period,listOf("at"),Stats()))};kept.put(k,a)
                            }}
                            json(z,n,JSONObject().put("schema",1).put("events",kept).put("note","Anomaly baseline/context may refer to earlier observations; event start is in range."));report.put(n,f.json())
                        }
                        n.matches(Regex("phone/(myfitnesspal|renpho|google_health)/(myfitnesspal_nutrition|renpho_weight|renpho_body_fat|renpho_lean_mass|google_health_nutrition|google_health_weight|google_health_body_fat)\\.json"))->{
                            val dataset=objectAt(s,n)?:error("Missing health dataset")
                            val sourceCount=dataset.optJSONArray("records")?.length()?:0
                            val rows=filterArray(dataset.optJSONArray("records")?:JSONArray(),period,listOf("time_utc","start_utc","end_utc"),f)
                            dataset.put("records",rows).put("source_count_before_filter",sourceCount).put("count",rows.length())
                            if(f.kept==0&&dataset.optString("status")=="ok")dataset.put("status","no_records_in_range")
                            json(z,n,dataset);writeRows(z,n.removeSuffix(".json")+".csv",rows);generated.add(n.removeSuffix(".json")+".csv")
                            newCoverage.put(n.substringAfterLast('/').removeSuffix(".json"),JSONObject(dataset.toString()).apply{remove("records")})
                            if(n.contains("/myfitnesspal/"))nutrition+=f.kept else if(n.contains("/renpho/"))scale+=f.kept
                            report.put(n,f.json())
                        }
                        n.matches(Regex("phone/(myfitnesspal|renpho|google_health)/(myfitnesspal_nutrition|renpho_weight|renpho_body_fat|renpho_lean_mass|google_health_nutrition|google_health_weight|google_health_body_fat)\\.csv"))->{/* JSON is authoritative; regenerated above. */}
                        n=="spotify-heart-rate.csv"||n=="phone/myfitnesspal/history/nutrition.csv"||n=="phone/renpho/history/measurements.csv"||n.startsWith("phone/myfitnesspal/imported/")&&n.endsWith(".csv",true)||n.startsWith("phone/renpho/imported/")&&n.endsWith(".csv",true)->{
                            if(csvFilter(s,e,z,period,f))report.put(n,f.json())else omitted.put(JSONObject().put("entry",n).put("reason","No supported date column"))
                        }
                        else->omitted.put(JSONObject().put("entry",n).put("reason","Unknown date schema; excluded"))
                    }
                }
                old.put("schema_version",3).put("selected_period",period.json()).put("watch_rows",watch)
                old.put("health_connect_datasets",newCoverage)
                old.optJSONObject("opengym_phone")?.let{it.put("count",workout).remove("latest_end_raw")}
                old.remove("myfitnesspal_imports");old.remove("renpho_imports")
                val historical=JSONObject()
                for((source,path) in listOf("myfitnesspal" to "phone/myfitnesspal/history/nutrition.csv","renpho" to "phone/renpho/history/measurements.csv")){
                    historical.put(source,JSONObject().put("canonical_count_in_range",report.optJSONObject(path)?.optInt("included")?:0).put("range_filter",report.optJSONObject(path)?:JSONObject()).put("note","Canonical historical rows, raw imported CSVs may overlap. Full-range revision metadata omitted."))
                }
                old.put("historical_imports",historical)
                old.put("range_filter",report).put("omitted_entries",omitted)
                old.put("range_note","Watch metrics by observation timestamp; workouts by completion; nutrition by start; scale by measurement; anomalies by event start. Intervals are not prorated. Original stored history is unchanged.")
                json(z,"unified-manifest.json",old)
                entry(z,"ANALYSIS.txt","Date-filtered watch records. Daily totals are cumulative; avoid summing or double-counting workouts. Interval rows are retained by their recorded timestamp and are not prorated. All-time derived watch summaries are excluded.\n".toByteArray())
                entry(z,"READ_ME_FIRST.txt",("CATAPHRACT / DATE-FILTERED EXPORT\n"+period.label()+" ("+period.zone.id+")\nRead unified-manifest.json for source counts, permission failures, omitted files and invalid dates. Unknown timestamps are excluded, not assigned a date. Full source history remains on the devices. Spotify matches may include observations adjacent to the selected interval. No readings are fabricated.\n").toByteArray())
            }
        }
        ZipFile(output).use{require(it.getEntry("metrics.csv")!=null&&it.getEntry("unified-manifest.json")!=null)}
        var bad=omitted.length();report.keys().forEach{bad+=report.getJSONObject(it).optInt("unknown_timestamp")}
        return Result(watch,nutrition,scale,workout,bad)
    }
}

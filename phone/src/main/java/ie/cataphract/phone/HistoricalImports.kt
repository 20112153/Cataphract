package ie.cataphract.phone

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.StringReader
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** Historical source records: original values preserved; duplicate keys reconciled explicitly. */
object HistoricalImports {
    data class Part(val name:String,val filename:String,val sha:String,val text:String)
    data class Candidate(val fields:Map<String,String>,val name:String,val filename:String,val sha:String,val revision:LocalDate?)
    data class History(val source:String,val rows:List<Map<String,String>>,val coverage:JSONObject){
        fun csv():ByteArray{
            val columns=linkedSetOf<String>()
            rows.forEach{columns.addAll(it.keys)}
            fun q(s:String)="\""+s.replace("\"","\"\"")+"\""
            return buildString{
                if(columns.isNotEmpty()){
                    append(columns.joinToString(","){q(it)});append('\n')
                    rows.forEach{r->append(columns.joinToString(","){q(r[it].orEmpty())});append('\n')}
                }
            }.toByteArray(Charsets.UTF_8)
        }
        fun summary():String{
            val count=coverage.optInt("canonical_count")
            val label=if(source=="myfitnesspal")"meal summaries" else "measurements"
            return "$count historical $label"+(if(count>0)" ("+coverage.optString("first_date")+" to "+coverage.optString("last_date")+")" else "")+
                (if(coverage.optInt("unresolved_keys")>0)"; "+coverage.optInt("unresolved_keys")+" conflicting keys excluded" else "")+
                (if(coverage.optInt("revised_keys")>0)"; "+coverage.optInt("revised_keys")+" revised key(s)" else "")
        }
    }
    private fun norm(s:String)=s.removePrefix("\uFEFF").lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"),"")
    private fun date(s:String):LocalDate?{
        val value=s.trim()
        for(pattern in listOf("uuuu-M-d","uuuu.M.d","uuuu/M/d")){
            runCatching{return LocalDate.parse(value,DateTimeFormatter.ofPattern(pattern).withResolverStyle(ResolverStyle.STRICT))}
        }
        return null
    }
    private fun time(s:String):LocalTime?=runCatching{LocalTime.parse(s.trim())}.getOrNull()
    private fun revision(p:Part):LocalDate?{
        val range=Regex("([0-9]{4}-[0-9]{2}-[0-9]{2})-to-([0-9]{4}-[0-9]{2}-[0-9]{2})",RegexOption.IGNORE_CASE)
        return range.find(p.name)?.groupValues?.get(2)?.let(::date)
            ?:range.find(p.filename)?.groupValues?.get(2)?.let(::date)
    }
    fun merge(source:String,parts:List<Part>):History{
        require(source in setOf("myfitnesspal","renpho"))
        val groups=sortedMapOf<String,MutableList<Candidate>>()
        var raw=0;var rejected=0;var skipped=0;var files=0
        val errors=JSONArray()
        for(p in parts){
            try{
                val parser=DatedArchive.Csv(StringReader(p.text),',')
                val header=parser.next()?.map{it.removePrefix("\uFEFF")}?:continue
                if(DiscoveryRules.csvSource(header.joinToString(","))!=source){skipped++;continue}
                val names=header.map(::norm)
                val d=names.indexOf("date")
                val t=names.indexOf(if(source=="myfitnesspal")"meal" else "time")
                val numeric=if(source=="myfitnesspal")listOf("calories","proteing","carbohydratesg","fatg") else listOf("weightkg","bodyfatpercentage")
                val ni=numeric.map{names.indexOf(it)}
                require(d>=0&&t>=0&&ni.all{it>=0}){"Required measurement columns missing"}
                files++
                while(true){
                    val v=parser.next()?:break
                    if(v.all{it.isBlank()})continue
                    raw++
                    if(v.size!=header.size){rejected++;continue}
                    val day=date(v[d]);val at=if(source=="renpho")time(v[t]) else null
                    if(day==null||v[t].isBlank()||(source=="renpho"&&at==null)||ni.any{index->v[index].trim().toDoubleOrNull()?.let{it.isFinite()&&it>=0}!=true}){rejected++;continue}
                    val fields=linkedMapOf<String,String>()
                    header.forEachIndexed{i,k->if(names[i] !in setOf("","no"))fields[k]=v[i]}
                    fields[header[d]]=day.toString()
                    if(at!=null)fields[header[t]]=at.toString()
                    val key=day.toString()+"|"+(at?.toString()?:v[t].trim().lowercase(Locale.ROOT))
                    groups.getOrPut(key){mutableListOf()}.add(Candidate(fields,p.name,p.filename,p.sha,revision(p)))
                }
            }catch(e:Exception){errors.put(JSONObject().put("file",p.name).put("error",e.message?:e.javaClass.simpleName))}
        }
        val rows=mutableListOf<Map<String,String>>();val issues=JSONArray()
        var revised=0;var unresolved=0;var exact=0
        for((key,options) in groups){
            val variants=options.groupBy{it.fields}
            exact+=options.size-variants.size
            val selected:Candidate?
            if(variants.size==1)selected=options.sortedWith(compareByDescending<Candidate>{it.revision?:LocalDate.MIN}.thenBy{it.sha}).first()
            else {
                val newest=options.mapNotNull{it.revision}.maxOrNull()
                val newestOptions=options.filter{it.revision==newest}
                selected=if(source=="myfitnesspal"&&newest!=null&&options.all{it.revision!=null}&&newestOptions.map{it.fields}.distinct().size==1)newestOptions.sortedBy{it.sha}.first() else null
                if(selected!=null)revised++ else unresolved++
                issues.put(JSONObject().put("record_key",key).put("variant_count",variants.size).put("resolution",if(selected==null)"excluded_ambiguous" else "latest_dated_export")
                    .put("selected_source_sha256",selected?.sha?:JSONObject.NULL).put("source_files",JSONArray(options.map{it.name}.distinct())))
            }
            if(selected!=null)rows.add(LinkedHashMap(selected.fields).apply{
                put("source_export_file",selected.filename);put("source_csv_name",selected.name);put("source_export_sha256",selected.sha)
                put("source_record_revision",if(variants.size>1)"latest_dated_export" else "single_or_identical")
            })
        }
        val dates=rows.mapNotNull{r->r.entries.firstOrNull{norm(it.key)=="date"}?.value}.sorted()
        val coverage=JSONObject().put("source",source).put("raw_rows",raw).put("canonical_count",rows.size).put("unique_keys",groups.size)
            .put("exact_duplicate_rows",exact).put("revised_keys",revised).put("unresolved_keys",unresolved).put("rejected_rows",rejected)
            .put("parsed_csv_files",files).put("non_primary_csv_files_skipped",skipped).put("first_date",dates.firstOrNull()?:JSONObject.NULL)
            .put("last_date",dates.lastOrNull()?:JSONObject.NULL).put("reconciliation",issues).put("errors",errors)
            .put("note","Primary historical CSV only. Canonical keys: date + meal or date + measurement time. Preserve original units; latest dated nutrition export wins only if unambiguous. Raw imported CSVs are provenance, not additional records. Health Connect data can overlap; do not sum it with historical rows.")
        return History(source,rows,coverage)
    }
    fun collect(c:Context,source:String):History{
        require(source in setOf("myfitnesspal","renpho"))
        val root=File(c.filesDir,"unified-imports/$source")
        val parts=mutableListOf<Part>()
        val errors=JSONArray()
        root.listFiles()?.filter{it.name.endsWith(".json")}?.sortedBy{it.name}?.forEach{f->
            try{
                require(f.length()<=48L*1024*1024){"Import metadata too large"}
                val o=JSONObject(AtomicFile(f).readFully().toString(Charsets.UTF_8))
                val a=o.getJSONArray("parts")
                for(i in 0 until a.length()){
                    val p=a.getJSONObject(i);val bytes=Base64.decode(p.getString("base64"),Base64.DEFAULT)
                    parts.add(Part(p.getString("name"),o.getString("filename"),o.getString("sha256"),bytes.toString(Charsets.UTF_8)))
                }
            }catch(e:Exception){errors.put(JSONObject().put("file",f.name).put("error",e.message?:e.javaClass.simpleName))}
        }
        return merge(source,parts).also{it.coverage.put("import_read_errors",errors)}
    }
}

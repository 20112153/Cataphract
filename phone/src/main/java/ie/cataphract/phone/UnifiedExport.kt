package ie.cataphract.phone

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import ie.cataphract.shared.OpenGymFormat
import org.json.JSONObject
import org.json.JSONArray
import java.io.*
import java.time.Instant
import java.util.zip.*

object UnifiedExport {
    private const val LIMIT = 32*1024*1024
    private val sources=setOf("myfitnesspal","renpho")
    private fun imports(c:Context,source:String):File {require(source in sources);return File(c.filesDir,"unified-imports/$source").apply{mkdirs()}}
    private fun readBounded(input:InputStream,max:Int):ByteArray=input.use{ i->val o=ByteArrayOutputStream();val b=ByteArray(32768);while(true){val n=i.read(b);if(n<0)break;require(o.size()+n<=max){"File exceeds size limit"};o.write(b,0,n)};o.toByteArray()}
    private fun validateCsv(bytes:ByteArray){
        require(bytes.isNotEmpty()){"Empty CSV"}
        val sample=String(bytes.take(8192).toByteArray(),Charsets.UTF_8)
        require(!sample.contains('\u0000') && (sample.contains(',')||sample.contains(';')||sample.contains('\t'))){"Not a delimited UTF-8 CSV"}
    }
    private fun csvParts(bytes:ByteArray,name:String):List<Pair<String,ByteArray>> {
        if(name.endsWith(".csv",true)){validateCsv(bytes);return listOf(name to bytes)}
        require(name.endsWith(".zip",true)){"Choose an official CSV or ZIP export"}
        val out=mutableListOf<Pair<String,ByteArray>>();var total=0;var entries=0
        ZipInputStream(ByteArrayInputStream(bytes)).use{z->while(true){
            val e=z.nextEntry?:break
            require(++entries<=100){"Too many ZIP entries"}
            if(!e.isDirectory && e.name.endsWith(".csv",true)){
                val o=ByteArrayOutputStream();val buf=ByteArray(32768)
                while(true){val n=z.read(buf);if(n<0)break;total+=n;require(total<=LIMIT){"Expanded export too large"};o.write(buf,0,n)}
                val b=o.toByteArray()
                val filename=e.name.substringAfterLast('/').substringAfterLast('\\')
                val emptyMfpMeasurement=filename.startsWith("Measurement-Summary-",true) &&
                    b.toString(Charsets.UTF_8).removePrefix("\uFEFF").trim().equals("Date",true)
                if(!emptyMfpMeasurement){validateCsv(b);out.add(filename to b)}
            }else if(!e.isDirectory){error("ZIP contains non-CSV data; select official CSV export")}
            z.closeEntry()
        }}
        require(out.isNotEmpty()){"No CSV files in export"};return out
    }
    @Synchronized fun import(c:Context,source:String,uri:Uri):String {
        val name=c.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{q->if(q.moveToFirst())q.getString(0) else null}?:error("Missing file name")
        val b=readBounded(c.contentResolver.openInputStream(uri)?:error("Cannot read selected file"),LIMIT)
        val parts=csvParts(b,name)
        storeImport(c,source,name,b,parts,"manual")
        return "${source} imports: ${imports(c,source).listFiles()?.count{it.name.endsWith(".json")}?:0} file(s)."
    }
    private fun storeImport(c:Context,source:String,name:String,b:ByteArray,parts:List<Pair<String,ByteArray>>,method:String):Boolean{
        val hash=OpenGymFormat.sha(b)
        val dir=imports(c,source)
        val f=File(dir,hash+".json")
        if(!f.exists()){
            require((dir.listFiles()?.size?:0)<30){"Import limit reached; clear old imports first"}
            val o=JSONObject().put("filename",name).put("sha256",hash).put("imported_utc",Instant.now().toString()).put("import_method",method).put("parts",JSONArray(parts.map{(n,v)->JSONObject().put("name",n).put("base64",android.util.Base64.encodeToString(v,android.util.Base64.NO_WRAP))}))
            val a=AtomicFile(f);val stream=a.startWrite();try{stream.write(o.toString().toByteArray(Charsets.UTF_8));a.finishWrite(stream)}catch(e:Exception){a.failWrite(stream);throw e}
            return true
        }
        return false
    }
    @Synchronized fun discover(c:Context,uri:Uri,name:String,candidates:Set<String>,folder:String=""):Int{
        val b=readBounded(c.contentResolver.openInputStream(uri)?:error("Unreadable candidate"),LIMIT)
        val parts=csvParts(b,name)
        fun header(p:Pair<String,ByteArray>)=String(p.second.copyOfRange(0,minOf(8192,p.second.size)),Charsets.UTF_8).removePrefix("\uFEFF").lineSequence().firstOrNull().orEmpty()
        val signatures=parts.mapNotNull{DiscoveryRules.csvSource(header(it))}.toSet()
        require(signatures.size<=1){"Mixed source schema"}
        val hint=DiscoveryRules.sourceHint(name,folder)
        val source=signatures.firstOrNull() ?: hint?.takeIf{it=="myfitnesspal"&&parts.all{p->DiscoveryRules.mfpCompanion(p.first,header(p))}} ?: error("Unrecognised source schema")
        require(source in candidates && (hint==null||hint==source)){"Source filename and content disagree"}
        val named=hint==source || parts.any{DiscoveryRules.sourceHint(it.first)==source}
        require(named||parts.any{DiscoveryRules.strongSignature(source,header(it))}){"Ambiguous generic export; choose manually to confirm source"}
        val valid=parts.filter{DiscoveryRules.csvSource(header(it))==source ||
            (source=="myfitnesspal" && DiscoveryRules.mfpCompanion(it.first,header(it)))}
        require(valid.isNotEmpty()){"No validated records"}
        val method=if(named)"automatic_named_schema_match" else "automatic_probable_schema_match"
        return if(storeImport(c,source,name,b,valid,method))1 else 0
    }
    @Synchronized fun importStatus(c:Context,source:String):String = "${imports(c,source).listFiles()?.count{it.name.endsWith(".json")}?:0} saved export(s)"
    @Synchronized fun clear(c:Context,source:String){imports(c,source).listFiles()?.filter{it.name.endsWith(".json")}?.forEach{AtomicFile(it).delete()}}
    @Synchronized private fun addImports(c:Context,source:String,z:ZipOutputStream):JSONObject{
        val items=JSONArray();val errors=JSONArray();val seen=HashSet<String>()
        imports(c,source).listFiles()?.filter{it.name.endsWith(".json")}?.sortedBy{it.name}?.forEach{f->
            try {
                val obj=JSONObject(AtomicFile(f).readFully().toString(Charsets.UTF_8))
                val parts=obj.getJSONArray("parts");val files=JSONArray()
                for(i in 0 until parts.length()){
                    val p=parts.getJSONObject(i);val b=android.util.Base64.decode(p.getString("base64"),android.util.Base64.DEFAULT);validateCsv(b)
                    val hash=OpenGymFormat.sha(b);if(!seen.add(hash))continue
                    val name=p.getString("name").replace(Regex("[^A-Za-z0-9._-]"),"_").takeLast(100)
                    val path="phone/$source/imported/${hash.take(16)}-$name";entry(z,path,b);files.put(path)
                }
                items.put(JSONObject().put("filename",obj.getString("filename")).put("imported_utc",obj.getString("imported_utc")).put("sha256",obj.getString("sha256")).put("import_method",obj.optString("import_method","manual")).put("entries",files))
            }catch(e:IOException){throw e}catch(e:Exception){errors.put(f.name+": "+e.message)}
        }
        return JSONObject().put("status",if(errors.length()>0)"partial" else if(items.length()>0)"ok" else "not_imported").put("files",items).put("errors",errors)
    }
    private fun entry(z:ZipOutputStream,path:String,bytes:ByteArray){z.putNextEntry(ZipEntry(path));z.write(bytes);z.closeEntry()}
    private fun json(z:ZipOutputStream,path:String,obj:JSONObject)=entry(z,path,obj.toString(2).toByteArray(Charsets.UTF_8))
    private fun csv(s:String)="\""+s.replace("\"","\"\"")+"\""
    private fun rowsCsv(z:ZipOutputStream,path:String,rows:JSONArray){
        val cols=linkedSetOf<String>();for(i in 0 until rows.length()){val r=rows.getJSONObject(i);r.keys().forEach{cols.add(it)}}
        if(cols.isEmpty())return
        z.putNextEntry(ZipEntry(path));val w=OutputStreamWriter(z,Charsets.UTF_8)
        w.write(cols.joinToString(","){csv(it)}+"\n")
        for(i in 0 until rows.length()){val r=rows.getJSONObject(i);w.write(cols.joinToString(","){csv(if(r.isNull(it))"" else r.opt(it)?.toString().orEmpty())}+"\n")}
        w.flush();z.closeEntry()
    }
    data class Result(val summary:String)
    fun compile(c:Context,original:File,out:File,watchCreated:Long,watchRows:Int,transfer:String="last_available_snapshot"):Result{
        val (health,gym)=SourceSync.forExport(c)
        return compileInternal(c,original,out,watchCreated,watchRows,health,gym,transfer)
    }
    internal fun compileWithSources(c:Context,original:File,out:File,watchCreated:Long,watchRows:Int,health:JSONObject,gym:kotlin.Result<JSONObject>):Result=compileInternal(c,original,out,watchCreated,watchRows,health,gym,"test_or_legacy_snapshot")
    private fun compileInternal(c:Context,original:File,out:File,watchCreated:Long,watchRows:Int,health:JSONObject,gym:kotlin.Result<JSONObject>,transfer:String):Result{
        val datasets=health.optJSONObject("datasets")?:JSONObject()
        val manifest=JSONObject().put("schema_version",2).put("created_utc",Instant.now().toString()).put("watch_created_utc",Instant.ofEpochMilli(watchCreated).toString()).put("watch_rows",watchRows).put("watch_transfer_status",transfer).put("health_connect",JSONObject(health.toString()).apply{remove("datasets")})
        val coverage=JSONObject()
        ZipOutputStream(out.outputStream().buffered()).use{z->
            ZipFile(original).use{s->val entries=s.entries();while(entries.hasMoreElements()){
                val e=entries.nextElement();require(!e.name.startsWith("phone/") && e.name!="unified-manifest.json" && e.name!="READ_ME_FIRST.txt"){"Conflicting watch archive path"}
                z.putNextEntry(ZipEntry(e.name));s.getInputStream(e).use{it.copyTo(z)};z.closeEntry()
            }}
            for(k in datasets.keys()){
                val dataset=datasets.getJSONObject(k);val rows=dataset.optJSONArray("records")?:JSONArray()
                val source=when{ k.startsWith("myfitnesspal")->"myfitnesspal"; k.startsWith("google_health_")->"google_health";else->"renpho"}
                val path="phone/$source/$k"
                json(z,"$path.json",dataset);rowsCsv(z,"$path.csv",rows)
                coverage.put(k,JSONObject(dataset.toString()).apply{remove("records")})
            }
            manifest.put("health_connect_datasets",coverage)
            if(gym.isSuccess){
                val data=gym.getOrThrow();json(z,"phone/opengym/workouts.json",data)
                manifest.put("opengym_phone",JSONObject().put("status",data.optString("phone_export_mode","ok")).put("note",data.optString("phone_export_note")).put("count",data.getJSONArray("workouts").length()).put("latest_end_raw",OpenGymFormat.latestEnd(data)))
            }else manifest.put("opengym_phone",JSONObject().put("status","unavailable").put("error",gym.exceptionOrNull()?.message))
            val m=addImports(c,"myfitnesspal",z);val r=addImports(c,"renpho",z)
            manifest.put("myfitnesspal_imports",m).put("renpho_imports",r)
            val historical=JSONObject()
            for((source,path) in listOf("myfitnesspal" to "phone/myfitnesspal/history/nutrition.csv","renpho" to "phone/renpho/history/measurements.csv")){
                val h=HistoricalImports.collect(c,source)
                historical.put(source,h.coverage)
                if(h.rows.isNotEmpty())entry(z,path,h.csv())
            }
            manifest.put("historical_imports",historical)
            json(z,"unified-manifest.json",manifest)
            entry(z,"READ_ME_FIRST.txt",("""SYSTEM CATAPHRACT / UNIFIED FITNESS ARCHIVE
Read unified-manifest.json first for source coverage and failures.
Original verified watch export remains at ZIP root, including Spotify and anomaly reviews.
phone/opengym/workouts.json is the phone backup projection. Check its fresh_folder/cached_import/cached_fallback status and coverage. Compare workout IDs with watch history; do not add overlapping records.
Health Connect records contain source package, stable record IDs, UTC times and offsets. Optional phone/google_health files are publisher-labelled bridge data; original upstream partner is unknown. Reconcile overlap, never sum bridge and direct records blindly. Freshness is indicated by retrieval and synced_utc; cached_fallback is a last successful snapshot, not proof of current data. Nutrition energy is kcal; nutrient masses are grams. Weight and lean mass are kg; body fat is percent. Missing fields are unknown, not zero.
Historical canonical nutrition and measurement CSVs are in phone/<source>/history/. Use them instead of summing raw imported copies. See historical_imports in the manifest for reconciliation and overlap. Imported CSV exports retain original units, headers and dates. Automatic probable schema matches are inferred source labels, not authenticated app provenance; verify when analysing. Use them for fuller history and additional scale readings. Cross-check overlaps with Health Connect; never add both sources' meal totals blindly.
No fabricated readings. Health Connect visibility depends on permissions, Android version and source sync. Renpho BMI is not a native Health Connect record; original exports can contain additional fields. BIA values are estimates.
Private fitness data: share only by explicit choice.
""").toByteArray(Charsets.UTF_8))
        }
        ZipFile(out).use{z->require(z.getEntry("unified-manifest.json")!=null && z.getEntry("metrics.csv")!=null){"Unified archive verification failed"}}
        val m=coverage.optJSONObject("myfitnesspal_nutrition")
        val scale=listOf("renpho_weight","renpho_body_fat","renpho_lean_mass").mapNotNull{coverage.optJSONObject(it)}; val r=scale.sumOf{it.optInt("count")}
        val g=gym.getOrNull()?.optJSONArray("workouts")?.length()?:0
        return Result("Watch: $watchRows rows\nMFP: ${m?.optInt("count")?:0} meals (${m?.optString("status")?:health.optString("status")})\nRenpho: $r records (${scale.joinToString("/") { it.optString("status") }.ifBlank{health.optString("status")}})\nOpenGym: $g workouts (${gym.getOrNull()?.optString("phone_export_mode")?:"unavailable"})\nSaved imports: MFP "+importStatus(c,"myfitnesspal")+"; Renpho "+importStatus(c,"renpho")+". See manifest for details.")
    }
}

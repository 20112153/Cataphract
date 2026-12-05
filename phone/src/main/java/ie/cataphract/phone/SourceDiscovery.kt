package ie.cataphract.phone

import android.content.*
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.content.pm.PackageManager
import java.io.File
import java.util.Locale
import java.time.Instant
import ie.cataphract.shared.OpenGymFormat

object DiscoveryRules {
    fun candidates(name:String,folder:String=""):Set<String>{
        val n=name.lowercase(Locale.ROOT);val context=folder.lowercase(Locale.ROOT)
        val tags=n+" "+context
        val out=linkedSetOf<String>()
        if(n.endsWith(".json") && (n.contains("opengym")||n.contains("open_gym")||n.contains("open-gym")||context.contains("opengym")))out.add("opengym")
        if(n.endsWith(".csv")||n.endsWith(".zip")){
            if(listOf("myfitnesspal","my fitness pal","my_fitness_pal","mfp","nutrition-summary","nutrition_summary","exercise-summary","measurement-summary","your nutrition","your exercise","your progress","food_diary").any{tags.contains(it)})out.add("myfitnesspal")
            if(listOf("renpho","qingniu","bodyfat","body-fat","body_fat","body composition","body_composition","smart scale","smart_scale").any{tags.contains(it)})out.add("renpho")
            // Generic filenames require strong content signatures before ingestion.
            if(listOf("nutrition","meal","diary","fitness","export","history","measurement","weight","scale","progress","data","backup").any{n.contains(it)}){out.add("myfitnesspal");out.add("renpho")}
        }
        return out
    }
    fun csvSource(header:String):String?{
        val h=header.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"),"")
        val date=h.contains("date")||h.contains("time")
        val macros=h.contains("protein")&&(h.contains("carbohydrate")||h.contains("carbs"))&&h.contains("calorie")
        if(date && macros && (h.contains("meal")||h.contains("food")))return "myfitnesspal"
        if(date && h.contains("weight") && h.contains("bodyfat") && (h.contains("bmi")||h.contains("musclemass")||h.contains("visceralfat")))return "renpho"
        return null
    }
    fun sourceHint(name:String,folder:String=""):String?{
        val n=(name+" "+folder).lowercase(Locale.ROOT)
        val m=listOf("myfitnesspal","my fitness pal","my_fitness_pal","nutrition-summary","nutrition_summary","exercise-summary","exercise_summary","measurement-summary","measurement_summary","your nutrition","your exercise","your progress").any{n.contains(it)} || Regex("(^|[^a-z0-9])mfp([^a-z0-9]|$)").containsMatchIn(n)
        val r=listOf("renpho","qingniu").any{n.contains(it)}
        return if(m&&!r)"myfitnesspal" else if(r&&!m)"renpho" else null
    }
    fun strongSignature(source:String,header:String):Boolean{
        val h=header.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"),"")
        return when(source){
            "myfitnesspal"->csvSource(header)==source && listOf("saturatedfat","polyunsaturatedfat","monounsaturatedfat","cholesterol","sodium","fiber","sugar").count{h.contains(it)}>=5
            "renpho"->csvSource(header)==source && listOf("skeletalmuscle","fatfreemass","subcutaneousfat","visceralfat","bodywater","bonemass","metabolicage","bmr").count{h.contains(it)}>=5
            else->false
        }
    }
    fun mfpCompanion(name:String,header:String):Boolean{
        val n=name.lowercase(Locale.ROOT);val h=header.lowercase(Locale.ROOT)
        return h.contains("date") && ((n.contains("exercise") && (h.contains("exercise")||h.contains("calories"))) ||
            ((n.contains("measurement")||n.contains("progress")) && (h.contains("weight")||h.contains("measurement"))))
    }
}
object SourceDiscovery {
    private const val MAX_FILES=500
    private const val MAX_DEPTH=4
    private val packages=linkedMapOf("myfitnesspal" to listOf("com.myfitnesspal.android"),"renpho" to listOf("com.renpho.health","com.qingniu.renpho"),"opengym" to listOf("ch.duartesantos.opengym"))
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_discovery",Context.MODE_PRIVATE)
    fun installed(c:Context,key:String):Boolean=packages[key].orEmpty().any{runCatching{c.packageManager.getApplicationInfo(it,0)}.isSuccess}
    fun open(c:Context,key:String):Boolean{
        for(p in packages[key].orEmpty()){
            val intent=c.packageManager.getLaunchIntentForPackage(p)?:continue
            if(runCatching{c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}.isSuccess)return true
        };return false
    }
    data class Candidate(val uri:Uri,val name:String,val folder:String,val modified:Long)
    fun status(c:Context):String{
        val p=prefs(c);return packages.keys.joinToString(" | "){it+": "+if(installed(c,it))"installed" else "not detected"}+
          "\n"+p.getString("status","Discovery has not run yet.")+
          (if(p.getLong("checked",0)>0)"\nLast scan: "+Instant.ofEpochMilli(p.getLong("checked",0)) else "")
    }
    fun addFolder(c:Context,uri:Uri){
        c.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val p=prefs(c);val all=p.getStringSet("folders",emptySet()).orEmpty().toMutableSet();all.add(uri.toString())
        p.edit().putStringSet("folders",all).apply()
    }
    fun forgetFolders(c:Context){
        val p=prefs(c);val gym=OpenGymSync.prefs(c).getString("folder",null)
        p.getStringSet("folders",emptySet()).orEmpty().filter{it!=gym}.forEach{runCatching{c.contentResolver.releasePersistableUriPermission(Uri.parse(it),Intent.FLAG_GRANT_READ_URI_PERMISSION)}}
        p.edit().remove("folders").remove("status").remove("checked").apply()
    }
    private fun candidates(c:Context):List<Candidate>{
        val found=linkedMapOf<String,Candidate>()
        fun add(uri:Uri,name:String,folder:String,time:Long){
            if(found.size<MAX_FILES && DiscoveryRules.candidates(name,folder).isNotEmpty())found[uri.toString()]=Candidate(uri,name,folder,time)
        }
        // Public locations may be visible on some devices; inaccessible files are simply skipped.
        val doc=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val download=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        for(root in listOf(File(doc,"openGym"),File(doc,"OpenGym"),File(doc,"MyFitnessPal"),File(doc,"RENPHO"),File(download,"openGym"),File(download,"MyFitnessPal"),File(download,"RENPHO"),doc,download)){
            runCatching{root.listFiles()?.take(MAX_FILES)?.filter{it.isFile&&it.canRead()}?.forEach{add(Uri.fromFile(it),it.name,root.name,it.lastModified())}}
        }
        // MediaStore visibility is scoped to the caller. No all-files permission requested.
        runCatching{
            val base=MediaStore.Downloads.EXTERNAL_CONTENT_URI
            c.contentResolver.query(base,arrayOf("_id","_display_name","relative_path","date_modified"),null,null,"date_modified DESC")?.use{q->
                var n=0
                while(q.moveToNext()&&n++<MAX_FILES){val name=q.getString(1)?:continue;add(ContentUris.withAppendedId(base,q.getLong(0)),name,q.getString(2).orEmpty(),q.getLong(3)*1000)}
            }
        }
        val allowed=c.contentResolver.persistedUriPermissions.filter{it.isReadPermission && DocumentsContract.isTreeUri(it.uri)}.map{it.uri.toString()}.toSet()
        val chosen=prefs(c).getStringSet("folders",emptySet()).orEmpty()+listOfNotNull(OpenGymSync.prefs(c).getString("folder",null))
        for(s in chosen.filter{it in allowed}){
            val tree=Uri.parse(s);val id=DocumentsContract.getTreeDocumentId(tree);var visited=0
            fun walk(docId:String,folder:String,depth:Int){
                if(depth>MAX_DEPTH||visited>=MAX_FILES||found.size>=MAX_FILES)return
                val child=DocumentsContract.buildChildDocumentsUriUsingTree(tree,docId)
                val cols=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                c.contentResolver.query(child,cols,null,null,null)?.use{q->
                    while(q.moveToNext()&&visited++<MAX_FILES){
                        val childId=q.getString(0);val n=q.getString(1)?:continue
                        if(q.getString(2)==DocumentsContract.Document.MIME_TYPE_DIR)walk(childId,folder+"/"+n,depth+1)
                        else add(DocumentsContract.buildDocumentUriUsingTree(tree,childId),n,folder,q.getLong(3))
                    }
                }
            }
            runCatching{walk(id,id,0)}
        }
        return found.values.sortedByDescending{it.modified}
    }
    @Synchronized fun scan(c:Context):String{
        val files=candidates(c);var gym=0;var imported=0;var unreadable=0;val deadline=android.os.SystemClock.elapsedRealtime()+25_000L;var examined=0
        var bestGym:org.json.JSONObject?=null
        for(f in files.sortedWith(compareByDescending<Candidate>{if("opengym" in DiscoveryRules.candidates(it.name,it.folder))2 else if(DiscoveryRules.sourceHint(it.name,it.folder)!=null)1 else 0}.thenByDescending{it.modified}).take(100)){
            if(android.os.SystemClock.elapsedRealtime()>deadline)break
            examined++
            val matches=DiscoveryRules.candidates(f.name,f.folder)
            try{
                if("opengym" in matches){
                    val data=OpenGymFormat.project(OpenGymFormat.bytes(c.contentResolver.openInputStream(f.uri)?:error("Unreadable")))
                    if(bestGym==null||OpenGymFormat.latestEnd(data)>OpenGymFormat.latestEnd(bestGym!!))bestGym=data
                }else {
                    imported+=UnifiedExport.discover(c,f.uri,f.name,matches,f.folder)
                }
            }catch(e:Exception){unreadable++}
        }
        bestGym?.let{OpenGymSync.storeDiscovered(c,it);gym=it.getJSONArray("workouts").length()}
        val msg="Examined "+examined+" of "+files.size+" candidate files; "+imported+" new validated exports; "+gym+" OpenGym workouts discovered. "+unreadable+" unreadable or rejected candidates. No private app storage accessed."
        prefs(c).edit().putString("status",msg).putLong("checked",System.currentTimeMillis()).apply()
        return msg
    }
}

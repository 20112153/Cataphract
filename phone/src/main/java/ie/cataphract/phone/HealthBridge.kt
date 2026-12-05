package ie.cataphract.phone

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.OutcomeReceiver
import android.health.connect.*
import android.health.connect.datatypes.*
import android.health.connect.datatypes.units.Mass
import org.json.JSONObject
import org.json.JSONArray
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor

object HealthBridge {
    const val PREFIX = "android.permission.health."
    const val GOOGLE_HEALTH = "com.fitbit.FitbitMobile"
    fun googleEnabled(c:Context)=c.getSharedPreferences("health_bridge",Context.MODE_PRIVATE).getBoolean("google_enabled",false)
    fun setGoogleEnabled(c:Context,enabled:Boolean){
        c.getSharedPreferences("health_bridge",Context.MODE_PRIVATE).edit().putBoolean("google_enabled",enabled).commit()
    }
    fun googleStatus(c:Context):String{
        if(!googleEnabled(c))return "Google Health bridge disabled"
        fun show(type:String)=when(sourceWrite(c,GOOGLE_HEALTH,type)){true->"enabled";false->"not granted";null->"not exposed"}
        return "Google Health bridge enabled. Publisher: nutrition "+show("WRITE_NUTRITION")+", weight "+show("WRITE_WEIGHT")+", body fat "+show("WRITE_BODY_FAT")
    }
    const val HISTORY = PREFIX + "READ_HEALTH_DATA_HISTORY"
    const val BACKGROUND = PREFIX + "READ_HEALTH_DATA_IN_BACKGROUND"
    val types = listOf("READ_NUTRITION","READ_WEIGHT","READ_BODY_FAT","READ_LEAN_BODY_MASS").map { PREFIX + it }
    fun granted(c:Context,p:String) = c.checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED
    fun permissions(c:Context):Array<String> {
        if(Build.VERSION.SDK_INT<34)return emptyArray()
        val p=types.toMutableList()
        if(runCatching{c.packageManager.getPermissionInfo(HISTORY,0)}.isSuccess)p.add(HISTORY)
        return p.filterNot{granted(c,it)}.toTypedArray()
    }
    fun backgroundAvailable(c:Context)=Build.VERSION.SDK_INT>=34 && runCatching{c.packageManager.getPermissionInfo(BACKGROUND,0)}.isSuccess
    fun sourceWrite(c:Context,pkg:String,type:String):Boolean?=runCatching{
        val p=c.packageManager.getPackageInfo(pkg,PackageManager.GET_PERMISSIONS)
        val index=p.requestedPermissions?.indexOf(PREFIX+type)?:-1
        if(index<0)null else c.packageManager.checkPermission(PREFIX+type,pkg)==PackageManager.PERMISSION_GRANTED
    }.getOrNull()
    fun sourceStatus(c:Context):String{
        fun show(v:Boolean?)=when(v){true->"enabled";false->"not granted";null->"not exposed or unknown"}
        return "MyFitnessPal nutrition sharing: "+show(sourceWrite(c,"com.myfitnesspal.android","WRITE_NUTRITION"))+
            "\nRenpho weight sharing: "+show(sourceWrite(c,"com.renpho.health","WRITE_WEIGHT"))+
            "\nRenpho body fat sharing: "+show(sourceWrite(c,"com.renpho.health","WRITE_BODY_FAT"))
    }
    fun signature(c:Context)=types.joinToString(","){granted(c,it).toString()}+"|"+granted(c,HISTORY)+"|"+granted(c,BACKGROUND)+"|"+sourceStatus(c)
    fun status(c:Context):String {
        if(Build.VERSION.SDK_INT<34)return "Automatic Health Connect requires Android 14+. Import source exports instead."
        val count=types.count{granted(c,it)}
        return "$count / 4 read permissions granted. History: "+(if(granted(c,HISTORY))"extended" else "system-limited")+". Background: "+(if(granted(c,BACKGROUND))"enabled" else if(backgroundAvailable(c))"permission needed" else "not supported by this Android version")
    }
    fun collect(c:Context):JSONObject {
        if(Build.VERSION.SDK_INT<34)return JSONObject().put("status","unsupported_android").put("datasets",JSONObject())
        return try{PlatformHealth.read(c)}catch(e:Exception){JSONObject().put("status","unavailable").put("error",e.javaClass.simpleName+": "+e.message).put("datasets",JSONObject())}
    }
}
@android.annotation.TargetApi(34)
private object PlatformHealth {
    private val mfp=listOf("com.myfitnesspal.android")
    private val renpho=listOf("com.renpho.health","com.qingniu.renpho")
    private val direct=Executor{it.run()}
    private fun <T:android.health.connect.datatypes.Record> pages(c:Context,manager:HealthConnectManager,cls:Class<T>,origins:List<String>,start:Instant,end:Instant,encode:(T)->JSONObject,serverFilter:Boolean=true,diagnostic:JSONObject?=null):JSONArray {
        val out=JSONArray();val ids=HashSet<String>();val tokens=HashSet<Long>();var token:Long?=null
        do {
            val b=ReadRecordsRequestUsingFilters.Builder(cls).setTimeRangeFilter(TimeInstantRangeFilter.Builder().setStartTime(start).setEndTime(end).build()).setPageSize(1000)
            if(serverFilter)origins.forEach{b.addDataOrigins(DataOrigin.Builder().setPackageName(it).build())}
            token?.let{b.setPageToken(it)}
            val f=CompletableFuture<ReadRecordsResponse<T>>()
            manager.readRecords(b.build(),direct,object:OutcomeReceiver<ReadRecordsResponse<T>,HealthConnectException>{
                override fun onResult(result:ReadRecordsResponse<T>){f.complete(result)}
                override fun onError(error:HealthConnectException){f.completeExceptionally(error)}
            })
            val response=f.get(25,TimeUnit.SECONDS)
            for(r in response.records){
                if(r.metadata.dataOrigin.packageName !in origins){
                    diagnostic?.put("unrelated_records_present",true)
                    continue
                }
                if(ids.add(r.metadata.id))out.put(encode(r).put("record_id",r.metadata.id).put("source_package",r.metadata.dataOrigin.packageName).put("modified_utc",r.metadata.lastModifiedTime.toString()))
            }
            val next=response.nextPageToken
            if(next==-1L)break
            check(tokens.add(next)){"Repeated page token"}
            check(tokens.size<1000){"Health data pagination limit reached"}
            token=next
        }while(true)
        return out
    }
    fun read(c:Context):JSONObject {
        val manager=c.getSystemService(HealthConnectManager::class.java)?:error("Health Connect unavailable")
        val end=Instant.now();val start=Instant.parse("2000-01-01T00:00:00Z")
        val datasets=JSONObject()
        fun <T:android.health.connect.datatypes.Record> dataset(name:String,permission:String,cls:Class<T>,origins:List<String>,encoder:(T)->JSONObject){
            val obj=JSONObject().put("origins",JSONArray(origins)).put("requested_start_utc",start.toString()).put("requested_end_utc",end.toString())
            datasets.put(name,obj)
            if(!HealthBridge.granted(c,HealthBridge.PREFIX+permission)){obj.put("status","permission_missing");return}
            try {
                val history=HealthBridge.granted(c,HealthBridge.HISTORY)
                val effectiveStart=if(history)start else end.minusSeconds(29L*86400)
                obj.put("effective_start_utc",effectiveStart.toString())
                val first=runCatching{pages(c,manager,cls,origins,effectiveStart,end,encoder)}
                var rows=first.getOrNull()
                obj.put("query_route","direct_origin")
                if(rows==null||rows.length()==0){
                    val diag=JSONObject().put("unrelated_records_present",false)
                    val independent=runCatching{pages(c,manager,cls,origins,effectiveStart,end,encoder,false,diag)}
                    if(independent.isSuccess){
                        rows=independent.getOrThrow()
                        obj.put("query_route","independent_client_origin_filter")
                        obj.put("origin_diagnostic",diag)
                        obj.put("publisher_result",if(rows.length()==0)"no_matching_source_records" else "source_records_recovered")
                    }else{
                        obj.put("independent_query_error",independent.exceptionOrNull()?.cause?.message?:independent.exceptionOrNull()?.message)
                        obj.put("publisher_result","independent_query_failed")
                        if(rows==null)throw independent.exceptionOrNull()!!
                    }
                }
                val accepted=rows?:error("Health query failed")
                obj.put("status",if(accepted.length()==0)"no_records" else "ok").put("count",accepted.length()).put("records",accepted)
            }catch(e:Exception){obj.put("status","read_failed").put("error",e.cause?.message?:e.message?:e.javaClass.simpleName)}
        }
        val nutritionEncoder:(NutritionRecord)->JSONObject={r->
            val o=JSONObject().put("start_utc",r.startTime.toString()).put("end_utc",r.endTime.toString()).put("start_zone_offset",r.startZoneOffset.toString()).put("end_zone_offset",r.endZoneOffset.toString()).put("meal_type",r.mealType).put("meal_name",r.mealName?:JSONObject.NULL)
            r.energy?.let{o.put("energy_kcal",it.inCalories/1000.0)}
            r.energyFromFat?.let{o.put("energy_from_fat_kcal",it.inCalories/1000.0)}
            for(m in NutritionRecord::class.java.methods.filter{it.parameterCount==0 && it.returnType==Mass::class.java && it.name.startsWith("get")}.sortedBy{it.name}){
                val name=m.name.removePrefix("get").replace(Regex("([a-z0-9])([A-Z])"),"$1_$2").lowercase()+"_g"
                (m.invoke(r) as? Mass)?.let{o.put(name,it.inGrams)}
            }
            o
        }
        dataset("myfitnesspal_nutrition","READ_NUTRITION",NutritionRecord::class.java,mfp,nutritionEncoder)
        val weightEncoder:(WeightRecord)->JSONObject={r->JSONObject().put("time_utc",r.time.toString()).put("zone_offset",r.zoneOffset.toString()).put("weight_kg",r.weight.inGrams/1000.0)}
        val fatEncoder:(BodyFatRecord)->JSONObject={r->JSONObject().put("time_utc",r.time.toString()).put("zone_offset",r.zoneOffset.toString()).put("body_fat_pct",r.percentage.value)}
        dataset("renpho_weight","READ_WEIGHT",WeightRecord::class.java,renpho,weightEncoder)
        dataset("renpho_body_fat","READ_BODY_FAT",BodyFatRecord::class.java,renpho,fatEncoder)
        dataset("renpho_lean_mass","READ_LEAN_BODY_MASS",LeanBodyMassRecord::class.java,renpho){r->JSONObject().put("time_utc",r.time.toString()).put("zone_offset",r.zoneOffset.toString()).put("lean_mass_kg",r.mass.inGrams/1000.0)}
        if(HealthBridge.googleEnabled(c)){
            val origin=listOf(HealthBridge.GOOGLE_HEALTH)
            dataset("google_health_nutrition","READ_NUTRITION",NutritionRecord::class.java,origin,nutritionEncoder)
            dataset("google_health_weight","READ_WEIGHT",WeightRecord::class.java,origin,weightEncoder)
            dataset("google_health_body_fat","READ_BODY_FAT",BodyFatRecord::class.java,origin,fatEncoder)
            for(k in listOf("google_health_nutrition","google_health_weight","google_health_body_fat"))
                datasets.optJSONObject(k)?.put("origin_note","Google Health publisher verified; original partner not established. May include manually entered or other connected data. Do not sum with direct or historical sources.")
        }
        return JSONObject().put("status","queried").put("history_permission",HealthBridge.granted(c,HealthBridge.HISTORY)).put("google_bridge_enabled",HealthBridge.googleEnabled(c)).put("note","Direct source records and optional Google Health bridge records are separated. Missing, denied or unsynced data is not zero. Original partner attribution of bridge data is unverified.").put("datasets",datasets)
    }
}

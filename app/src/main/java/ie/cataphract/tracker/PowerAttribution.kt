package ie.cataphract.tracker

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Read-only Android power estimates, not measured energy. No history dump or reset. */
object PowerAttribution {
    private const val permission = "android.permission.DUMP"
    private const val interval = 4 * 3600000L
    private val component = Regex("""^\s{6}([\w.-]+):\s+([0-9.eE+-]+)\s+apps:\s+([0-9.eE+-]+)(?:\s+duration:\s+(.*))?$""")
    private val uid = Regex("""^\s*UID (\w+):\s+([0-9.eE+-]+)(.*)$""")
    private val breakdown = Regex("""(?:^|\s)([\w.-]+)=([0-9.eE+-]+)(?=\s|\)|$)""")
    private val header = Regex("""Capacity:\s*([0-9.eE+-]+),\s*Computed drain:\s*([0-9.eE+-]+),\s*actual drain:\s*(.*)""")
    data class Reading(val globals:Map<String,Double>,val apps:Map<String,Double>,val details:Map<String,Double>,val times:Map<String,String>,val summary:List<String>)
    fun parse(raw:String):Reading {
        val globals=linkedMapOf<String,Double>(); val apps=linkedMapOf<String,Double>()
        val details=linkedMapOf<String,Double>(); val times=linkedMapOf<String,String>()
        val summary=mutableListOf<String>()
        var global=false
        fun number(s:String)=s.toDoubleOrNull()?.takeIf{it.isFinite()}
        raw.lineSequence().forEach { line ->
            header.find(line)?.let { summary.add(it.groupValues[1]); summary.add(it.groupValues[2]); summary.add(it.groupValues[3].trim()) }
            if(line.trim()=="Global"){global=true; return@forEach}
            val u=uid.find(line)
            if(u!=null){
                global=false
                val id=u.groupValues[1]
                number(u.groupValues[2])?.let { apps[id]=it }
                breakdown.findAll(u.groupValues[3]).forEach { m ->
                    number(m.groupValues[2])?.let { details[id+"_"+m.groupValues[1]]=it }
                }
            } else if(global) component.find(line)?.let { m ->
                val name=m.groupValues[1]
                number(m.groupValues[2])?.let { globals[name]=it }
                number(m.groupValues[3])?.let { details["global_apps_"+name]=it }
                if(m.groupValues[4].isNotBlank()) times[name]=m.groupValues[4].trim()
            }
        }
        require(globals.isNotEmpty() && summary.size>=3) {"Battery usage format unavailable"}
        return Reading(globals,apps,details,times,summary)
    }
    private fun numericUid(id:String):Int? {
        id.toIntOrNull()?.let{return it}
        val m=Regex("""u(\d+)a(\d+)""").matchEntire(id) ?: return null
        return m.groupValues[1].toInt()*100000+10000+m.groupValues[2].toInt()
    }
    private fun label(c:Context,id:String):String {
        val n=numericUid(id) ?: return id
        if(n==1000)return "Android shared system UID 1000"
        if(n==0)return "Kernel/root UID 0"
        if(n==2000)return "ADB shell UID 2000"
        val pkgs=runCatching { c.packageManager.getPackagesForUid(n) }.getOrNull()
        return if(!pkgs.isNullOrEmpty()) pkgs.sorted().joinToString(" + ") else "UID $id"
    }
    @Synchronized fun collect(c:Context,force:Boolean=false):String {
        val p=Core.prefs(c)
        if(!p.getBoolean("attributionEnabled",true))return "Power attribution paused"
        if(!Core.allowed(c,permission))return "Battery diagnostics permission missing; enable through PC setup."
        val elapsed=SystemClock.elapsedRealtime()
        val last=p.getLong("attributionElapsed",-1)
        if(!force && p.getInt("attributionFormat",0)==3 && last>=0 && elapsed-last in 0 until interval)return p.getString("attributionReport","Waiting for sample")!!
        val tmp=File.createTempFile("power-usage-",".txt",c.cacheDir)
        var process:Process?=null
        try {
            process=ProcessBuilder("/system/bin/dumpsys","-t","8","batterystats","--usage").redirectErrorStream(true).redirectOutput(tmp).start()
            if(!process.waitFor(12,TimeUnit.SECONDS)){process.destroyForcibly(); error("Battery service timed out")}
            check(process.exitValue()==0 && tmp.length() in 1..1048576L) {"Battery service unavailable"}
            val raw=tmp.readText()
            if(raw.contains("Permission Denial",ignoreCase=true)) error("BatteryStats requires usage access and DUMP permission")
            val data=parse(raw)
            val at=Instant.now()
            val rows=mutableListOf<Triple<String,String,String>>()
            fun add(name:String,value:Any,unit:String){rows.add(Triple("battery_attribution_"+name,value.toString(),unit))}
            data.globals.forEach{(k,v)->add("component_"+k,v,"mAh")}
            data.apps.forEach{(k,v)->add("uid_"+k,v,"mAh"); add("label_"+k,label(c,k),"label")}
            data.details.forEach{(k,v)->add("detail_"+k,v,"mAh")}
            data.times.forEach{(k,v)->add("duration_"+k,v,"duration")}
            add("capacity",data.summary[0],"mAh"); add("computed_drain",data.summary[1],"mAh"); add("actual_drain_reported",data.summary[2],"android_report")
            add("profile",p.getString("profile","Original") ?: "Original","state")
            add("elapsed",elapsed,"ms")
            val b=Core.battery(c)
            add("battery_percent",b.pct,"percent"); add("plugged",b.plugged,"state")
            b.charge?.takeIf { it>0 }?.let { add("charge_counter",it,"uAh") }
            add("boot_count",runCatching { android.provider.Settings.Global.getInt(c.contentResolver,android.provider.Settings.Global.BOOT_COUNT,-1) }.getOrDefault(-1),"count")
            Core.attributionRows(c,at,rows)
            fun fmt(v:Double)=String.format(Locale.US,"%.2f mAh",v)
            val report=buildString {
                append("Android estimates (cumulative, not additive)\n")
                append(at.toString()+"\n\nSubsystems\n")
                data.globals.entries.sortedByDescending{it.value}.take(8).forEach{append(it.key+": "+fmt(it.value)+"\n")}
                append("\nApp / shared UID estimates\n")
                data.apps.entries.sortedByDescending{it.value}.take(8).forEach{append(label(c,it.key)+": "+fmt(it.value)+"\n")}
                append("\nEstimates can overlap or disagree with measured drain. Shared UIDs cannot be split. Export for interval analysis.")
            }
            p.edit().putInt("attributionFormat",3).putLong("attributionElapsed",elapsed).putString("attributionReport",report).remove("attributionError").apply()
            return report
        } catch(e:Exception){
            val msg="Power attribution unavailable: "+(e.message ?: e.javaClass.simpleName)
            p.edit().putInt("attributionFormat",3).putLong("attributionElapsed",elapsed).putString("attributionError",msg).apply()
            return msg
        } finally {process?.destroy();tmp.delete()}
    }
}

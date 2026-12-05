package ie.cataphract.phone

import org.json.JSONObject

/** Render actual archive coverage, without summing potentially overlapping sources. */
object ExportPresentation {
    fun summary(m:JSONObject):String{
        val h=m.optJSONObject("historical_imports")?:JSONObject()
        fun history(key:String):String{
            val row=h.optJSONObject(key)?:return "not reported"
            val field=if(row.has("canonical_count_in_range"))"canonical_count_in_range" else "canonical_count"
            return if(row.has(field))row.optInt(field).toString() else "not reported"
        }
        val period=m.optJSONObject("selected_period")
        val range=if(period==null)"All available history" else period.optString("from_local_date")+" to "+period.optString("through_local_date")
        val ds=m.optJSONObject("health_connect_datasets")?:JSONObject()
        fun count(k:String)=ds.optJSONObject(k)?.let{if(it.has("count"))it.optInt("count").toString() else "unavailable"}?:"unavailable"
        val gym=m.optJSONObject("opengym_phone")
        val workouts=if(gym?.has("count")==true)gym.optInt("count").toString() else "unavailable"
        val mode=when(m.optString("watch_transfer_status")){
            "fresh_requested"->"Fresh watch snapshot"
            "last_available_snapshot"->"Previously saved watch snapshot"
            else->"Watch snapshot (transfer status unknown)"
        }
        return "$range\n$mode\nWatch: "+m.optInt("watch_rows")+" records\n"+
            "MyFitnessPal: "+history("myfitnesspal")+" imported meal summaries\n"+
            "Renpho: "+history("renpho")+" imported measurements\n"+
            "OpenGym: $workouts phone workouts\n"+
            "Live Health Connect (separate): "+count("myfitnesspal_nutrition")+" nutrition, "+count("renpho_weight")+" weight, "+count("renpho_body_fat")+" body-fat records.\n"+
            "Spotify and anomaly history included when available. See manifest for coverage and overlap."
    }
    fun sourceOverview(status:String):String{
        val lines=status.lines()
        fun find(prefix:String)=lines.firstOrNull{it.startsWith(prefix)}?.substringAfter(prefix)?.trim()
        return listOf(
            "MyFitnessPal: "+(find("MFP export history:")?:"waiting for check"),
            "Renpho: "+(find("Renpho export history:")?:"waiting for check"),
            "OpenGym: "+(find("OpenGym:")?:"waiting for check"),
            find("Last attempt:")?.let{"Last checked: "+it}?: "Source checks run automatically."
        ).joinToString("\n")
    }
}

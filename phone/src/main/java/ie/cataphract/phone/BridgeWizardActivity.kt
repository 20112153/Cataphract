package ie.cataphract.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.time.Instant

object BridgeVerification {
    fun check(data:JSONObject,since:Long):JSONObject=checkAt(data,since,System.currentTimeMillis())
    fun checkAt(data:JSONObject,since:Long,now:Long):JSONObject{
        require(since in 1..now){"Invalid test window"}
        val ds=data.optJSONObject("datasets")?:JSONObject()
        val out=JSONObject()
        for((name,keys) in listOf(
            "nutrition" to listOf("myfitnesspal_nutrition","google_health_nutrition"),
            "weight" to listOf("renpho_weight","google_health_weight"),
            "body_fat" to listOf("renpho_body_fat","google_health_body_fat"))){
            var count=0;var recent=0;var direct=0;var bridge=0;var modifiedEarlier=0
            val statuses=mutableListOf<String>()
            for(key in keys){
                val o=ds.optJSONObject(key)?:continue
                statuses.add(key+": "+o.optString("status"))
                if(o.optString("status")!="ok"||o.optString("retrieval")!="fresh")continue
                val rows=o.optJSONArray("records")?:continue
                for(i in 0 until rows.length()){
                    val row=rows.optJSONObject(i)?:continue
                    val origin=row.optString("source_package")
                    val validOrigin=if(key.startsWith("google_health"))origin==HealthBridge.GOOGLE_HEALTH else if(key.startsWith("myfitnesspal"))origin=="com.myfitnesspal.android" else origin in setOf("com.renpho.health","com.qingniu.renpho")
                    if(!validOrigin)continue
                    val ts=runCatching{Instant.parse(row.optString(if(name=="nutrition")"start_utc" else "time_utc")).toEpochMilli()}.getOrNull()?:continue
                    count++
                    if(ts in since..now){recent++;if(key.startsWith("google_health"))bridge++ else direct++}
                    else if(name=="nutrition" && ts<since){
                        val modified=runCatching{Instant.parse(row.optString("modified_utc")).toEpochMilli()}.getOrNull()
                        if(modified!=null && modified in since..now)modifiedEarlier++
                    }
                }
            }
            out.put(name,JSONObject().put("count",count).put("recent",recent).put("direct",direct).put("bridge",bridge).put("earlier_meal_modified",modifiedEarlier).put("status",statuses.joinToString("; ")))
        }
        return out
    }
}
class BridgeWizardActivity:Activity(){
    private val green=0xff5effa2.toInt()
    private val purple=0xffc977ff.toInt()
    private val white=0xffedf2f8.toInt()
    private val muted=0xffabb7c1.toInt()
    private lateinit var root:LinearLayout
    private lateinit var scroll:ScrollView
    private var running=false
    private val p get()=getSharedPreferences("bridge_wizard",MODE_PRIVATE)
    private var step=0
    private fun dp(n:Int)=(n*resources.displayMetrics.density+0.5f).toInt()
    private fun label(s:String,size:Float,color:Int=white):TextView=TextView(this).apply{text=s;textSize=size;setTextColor(color);setPadding(0,dp(6),0,dp(6));setLineSpacing(dp(2).toFloat(),1.1f)}
    private fun txt(s:String,size:Float=15f,color:Int=white){root.addView(label(s,size,color))}
    private fun btn(s:String,primary:Boolean=false,enabled:Boolean=true,action:()->Unit){
        root.addView(Button(this).apply{
            text=s;isAllCaps=false;isEnabled=enabled;minHeight=dp(52);setTextColor(if(primary)Color.BLACK else white)
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,if(primary)intArrayOf(green,0xff27c281.toInt()) else intArrayOf(0xff191c26.toInt(),0xff090b12.toInt())).apply{cornerRadius=dp(12).toFloat();setStroke(dp(1),if(primary)green else purple)}
            setPadding(dp(12),dp(10),dp(12),dp(10));setOnClickListener{action()}
        },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9)})
    }
    private fun go(n:Int){step=n.coerceIn(0,5);p.edit().putInt("step",step).apply();render()}
    private fun open(pkg:String){
        val i=packageManager.getLaunchIntentForPackage(pkg)
        if(i==null)Toast.makeText(this,"App unavailable. Open it from your launcher.",Toast.LENGTH_LONG).show()
        else runCatching{startActivity(i)}.onFailure{Toast.makeText(this,"Could not open app",Toast.LENGTH_LONG).show()}
    }
    private fun settings(pkg:String){
        runCatching{startActivity(Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME,pkg))}
        .recoverCatching{startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"))}
        .onFailure{Toast.makeText(this,"Open Health Connect in Android settings",Toast.LENGTH_LONG).show()}
    }
    private fun help(url:String){runCatching{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}}
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        step=p.getInt("step",0).coerceIn(0,5)
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(18),dp(20),dp(28));background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xff13091e.toInt(),0xff050b0a.toInt(),0xff030408.toInt()))}
        scroll=ScrollView(this).apply{isFillViewport=true;addView(root)}
        setContentView(scroll);render()
    }
    override fun onResume(){super.onResume();if(::root.isInitialized&&!running)render()}
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){super.onRequestPermissionsResult(code,permissions,results);if(!running)render()}
    private fun render(){
        if(step>=4 && !HealthBridge.googleEnabled(this)){step=3;p.edit().putInt("step",3).remove("verification").remove("since").apply()}
        root.removeAllViews()
        txt("CATAPHRACT / LINK",24f,purple)
        txt("Automatic nutrition & scale setup",18f)
        txt("STEP ${step+1} OF 6",12f,green)
        root.addView(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=6;progress=step+1;progressTintList=ColorStateList.valueOf(green)},LinearLayout.LayoutParams(-1,dp(7)))
        when(step){
            0->{
                txt("1. Cataphract access",22f)
                txt("Allow Cataphract to read nutrition, weight and body fat. Background access allows hourly checks. History access is optional for older data.",15f,muted)
                txt(HealthBridge.status(this),15f,green)
                val missing=HealthBridge.permissions(this)
                val core=HealthBridge.types.all{HealthBridge.granted(this,it)}
                btn(if(missing.isEmpty())"Read permissions already granted" else "Grant read / history permissions",enabled=missing.isNotEmpty()){requestPermissions(missing,820)}
                val bg=HealthBridge.backgroundAvailable(this)
                val bgOk=HealthBridge.granted(this,HealthBridge.BACKGROUND)
                btn(if(bgOk)"Background access granted" else "Allow background access",enabled=bg&&!bgOk){requestPermissions(arrayOf(HealthBridge.BACKGROUND),821)}
                btn("Continue",true,core&&(!bg||bgOk)){go(1)}
                if(!bg)txt("This Android version may restrict background reading. Foreground retrieval remains available.",13f,muted)
            }
            1->{
                txt("2. Link MyFitnessPal",22f)
                txt("Open MyFitnessPal > More (or Menu) > Apps & Devices > Google Health / Fitbit. Connect or reconnect using your Google account. Allow the requested nutrition sharing. If the older app cannot link, try the official MyFitnessPal website without changing the app version.",15f,muted)
                txt("Important: MyFitnessPal changed its Google Health authorization system on 12 October 2026. A legacy Fitbit link may look connected but fail to sync. Reauthorize through the official website using the same Google account as the Health app. Keep your existing installed app version. MFP supports either Google Health or direct Health Connect, not both; select the Google Health route in MFP. Android permission grants alone do not prove an active partner link.",14f,purple)
                txt("Return here using Android Back or the app switcher. Account linking cannot be confirmed by Cataphract yet.",13f,muted)
                btn("Open Google Health to sign in, if needed"){open(HealthBridge.GOOGLE_HEALTH)}
                btn("Open MyFitnessPal",true){open("com.myfitnesspal.android")}
                btn("Open MyFitnessPal web app gallery"){help("https://www.myfitnesspal.com/apps")}
                btn("Official October 2026 reconnection guide"){help("https://support.myfitnesspal.com/hc/en-us/articles/49173971348365")}
                btn("Check direct vs Google Health conflict"){help("https://support.myfitnesspal.com/hc/en-us/articles/49553147148685")}
                btn("Official linking instructions"){help("https://support.myfitnesspal.com/hc/en-us/articles/360039592171")}
                btn("I've linked my account"){p.edit().putBoolean("mfp_confirmed",true).apply();go(2)}
            }
            2->{
                txt("3. Link Renpho",22f)
                txt("Open Renpho Health > Me > Apps > Google Health (or Fitbit on older versions). Enable the connection and sign in to the same Google account. Allow weight and body fat sharing. Return to Cataphract once connected.",15f,muted)
                txt("Check that you have selected your own scale profile, not a family member or guest. A new measurement must be saved after the connection is authorized. Older measurements may not be forwarded.",14f,muted)
                btn("Open Renpho Health",true){open("com.renpho.health")}
                btn("Official Renpho instructions"){help("https://renpho.com/pages/faq-for-renpho-health-app")}
                btn("I've linked my account"){p.edit().putBoolean("renpho_confirmed",true).apply();go(3)}
            }
            3->{
                txt("4. Google Health publishing",22f)
                txt("In Google Health / Fitbit open Connections > Partner apps > Health Connect (or Manage Health Connect). Enable writing nutrition, weight and body fat. Return here to check the actual permissions.",15f,muted)
                val fields=listOf("WRITE_NUTRITION" to "Nutrition","WRITE_WEIGHT" to "Weight","WRITE_BODY_FAT" to "Body fat")
                val checks=fields.map{HealthBridge.sourceWrite(this,HealthBridge.GOOGLE_HEALTH,it.first)}
                fields.zip(checks).forEach{(field,granted)->txt(field.second+": "+when(granted){true->"granted";false->"not granted";null->"not exposed"},15f,if(granted==true)green else purple)}
                btn("Open Google Health",true){open(HealthBridge.GOOGLE_HEALTH)}
                btn("Review Health Connect permissions"){settings(HealthBridge.GOOGLE_HEALTH)}
                txt("In Google Health: Connections > Partner apps > Manage Health Connect. Check last successful sync, then tap the sync icon. In Android Health Connect, open Data and access to see which apps have actually written records. Do not select any delete-data option.",14f,muted)
                btn("Open Health Connect data and access"){runCatching{startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"))}}
                btn("Official Health Connect instructions"){help("https://support.google.com/googlehealth/answer/14506680")}
                btn("Recheck permissions"){render()}
                btn("Continue to live test",true,checks.all{it==true}){
                    HealthBridge.setGoogleEnabled(this,true);p.edit().remove("verification").remove("since").apply();go(4)
                }
                if(checks.any{it!=true})txt("If a permission is not exposed or remains unavailable, this bridge may not support that data type on your installed version.",13f,muted)
            }
            4->{
                txt("5. Test new real records",22f)
                txt("Start a test window, then log your next real meal in MyFitnessPal and take a real Renpho scale measurement. Check that they appear in Google Health. Do not create fictitious food or measurements. Then return and run the live check.",15f,muted)
                val since=p.getLong("since",0)
                if(since>0)txt("Testing records since "+Instant.ofEpochMilli(since),14f,green)
                btn(if(since==0L)"Start test window" else "Restart test window",true,!running){
                    p.edit().putLong("since",System.currentTimeMillis()).remove("verification").apply();render()
                }
                btn("Open MyFitnessPal",enabled=!running){open("com.myfitnesspal.android")}
                btn("Open Renpho",enabled=!running){open("com.renpho.health")}
                btn("Open Google Health",enabled=!running){open(HealthBridge.GOOGLE_HEALTH)}
                if(running)root.addView(ProgressBar(this))
                btn(if(running)"Reading live sources..." else "Verify new records",true,since>0&&!running){verify(since)}
                val previous=p.getString("verification",null)
                if(previous!=null)showResult(JSONObject(previous))
                if(!running){
                    txt("If nothing arrives: verify MFP's meal is visible in the official web diary, use the app Menu > Sync, and check the same meal in Google Health. Confirm the new Renpho measurement under your own profile, then check weight and body fat in Google Health. Refresh Google Health and trigger its Health Connect sync. If the records never reach Google Health, revisit the partner links. If present there but missing in Health Connect, revisit the publishing link.",14f,muted)
                    btn("Open MFP web diary"){help("https://www.myfitnesspal.com/food/diary")}
                    btn("Revisit MFP partner connection"){go(1)}
                    btn("Revisit Renpho partner connection"){go(2)}
                    btn("Revisit Google Health publishing"){go(3)}
                    btn("Check actual Health Connect data"){runCatching{startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"))}}
                }
            }
            5->{
                txt("6. Review automatic collection",22f)
                txt("The bridge is enabled. Cataphract reads on opening, at export and approximately hourly when Android permits.",15f,green)
                val last=p.getString("verification",null)
                if(last!=null)showResult(JSONObject(last)) else txt("No current verification result",15f,muted)
                txt("Google Health records retain their publisher identity; compare the new records with your source apps to confirm upstream origin. Historical exports and direct records remain separate to prevent double counting.",14f,muted)
                btn("Test again",true){go(4)}
                btn("Finish"){finish()}
            }
        }
        if(!running){
            if(step>0)btn("Back one step"){go(step-1)}
            btn("Save progress & close"){finish()}
            btn("Restart setup"){AlertDialog.Builder(this).setTitle("Restart guided setup?").setMessage("Setup progress resets. No existing records or source connections will be deleted.").setNegativeButton("Cancel",null).setPositiveButton("Restart"){_,_->p.edit().clear().apply();go(0)}.show()}
        }
        scroll.post{scroll.scrollTo(0,0)}
    }
    private fun showResult(v:JSONObject){
        for(k in listOf("nutrition","weight","body_fat")){
            val o=v.optJSONObject(k)?:JSONObject()
            txt(k.replace('_',' ')+": "+o.optInt("count")+" fresh-query records, "+o.optInt("recent")+" since test began",15f,if(o.optInt("recent")>0)green else purple)
            txt("New direct: "+o.optInt("direct")+" | New Google Health: "+o.optInt("bridge")+"\n"+o.optString("status"),12f,muted)
            if(k=="nutrition"&&o.optInt("earlier_meal_modified")>0)txt(o.optInt("earlier_meal_modified").toString()+" earlier meal summaries were modified during this test. These are possible updates, not proof of a newly logged meal. Compare their values against MyFitnessPal before treating them as new.",13f,purple)
        }
    }
    private fun verify(since:Long){
        if(running)return
        running=true;render()
        Thread{
            val outcome=runCatching{BridgeVerification.check(SourceSync.health(applicationContext,false),since)}
            runOnUiThread{
                running=false
                if(isDestroyed||isFinishing)return@runOnUiThread
                outcome.onSuccess{v->
                    p.edit().putString("verification",v.toString()).apply()
                    if(listOf("nutrition","weight","body_fat").all{v.optJSONObject(it)?.optInt("recent")?:0>0})go(5)
                    else {render();Toast.makeText(this,"Some new records are still missing. See live results.",Toast.LENGTH_LONG).show()}
                }.onFailure{render();Toast.makeText(this,"Read failed: "+it.message,Toast.LENGTH_LONG).show()}
            }
        }.start()
    }
}

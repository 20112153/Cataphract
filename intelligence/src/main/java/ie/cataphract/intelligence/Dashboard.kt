package ie.cataphract.intelligence

import android.app.Activity
import android.content.Intent
import android.content.ComponentName
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.*
import android.view.Gravity
import org.json.JSONObject

class Dashboard:Activity(){
 private lateinit var root:LinearLayout
 private var generation=0
 private var selectedDetail:String?=null
 private val green=0xff74e0ae.toInt()
 private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
 override fun onCreate(b:Bundle?){super.onCreate(b);selectedDetail=intent.getStringExtra("detail")?.takeIf{it in listOf("recovery","fatigue","cardio")};layout()}
 override fun onNewIntent(i:Intent){super.onNewIntent(i);setIntent(i);selectedDetail=i.getStringExtra("detail")?.takeIf{it in listOf("recovery","fatigue","cardio")};load()}
 override fun onResume(){super.onResume();load()}
 override fun onDestroy(){generation++;super.onDestroy()}
 private fun layout(){
  val scroll=ScrollView(this);root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(15),dp(20),dp(22));setBackgroundColor(Color.BLACK)}
  scroll.addView(root);setContentView(scroll)
 }
 private fun text(s:String,size:Float=12f,color:Int=Color.WHITE):TextView=TextView(this).apply{text=s;textSize=size;setTextColor(color);gravity=Gravity.CENTER;setPadding(0,dp(2),0,dp(2));root.addView(this)}
 private fun button(s:String,action:()->Unit){root.addView(Button(this).apply{text=s;textSize=12f;isAllCaps=false;setOnClickListener{action()}})}
 private fun open(mode:String){
  val i=Intent().setComponent(ComponentName("ie.cataphract.tracker",if(mode=="export")"ie.cataphract.tracker.MainActivity" else "ie.cataphract.tracker.FitnessLab")).putExtra("lab_mode",mode)
  runCatching{startActivity(i)}.onFailure{Toast.makeText(this,"Update Cataphract first",Toast.LENGTH_SHORT).show()}
 }
 private fun load(sync:Boolean=false){
  val ticket=++generation
  root.removeAllViews();text("FITNESS INTELLIGENCE",14f,green);text("Loading local measurements…")
  android.os.Handler(mainLooper).postDelayed({if(ticket==generation && !isDestroyed && !isFinishing){generation++;root.removeAllViews();text("Request timed out");text("Core did not respond. Retry or open Cataphract.");button("Retry"){load()};button("Open core"){open("export")}}},10000L)
  Thread{
   val result=runCatching{val b=contentResolver.call(Uri.parse("content://ie.cataphract.tracker.intelligence") ,if(sync)"sync" else "summary",null,null);JSONObject(requireNotNull(b?.getString("json"))).apply{b?.getString("sync")?.let{put("sync_message",it)}}}
   runOnUiThread{if(ticket==generation && !isFinishing && !isDestroyed){generation++;result.fold({data->render(data);selectedDetail?.let{key->val label=when(key){"recovery"->"RECOVERY";"fatigue"->"FATIGUE";"cardio"->"CARDIO EFFICIENCY";else->"Daily activity"};detail(label,key,data.optJSONObject(key)?:JSONObject())}},{root.removeAllViews();text("Cataphract connection unavailable");text(it.javaClass.simpleName);button("Retry"){load()}})}}
  }.start()
 }
 private fun render(data:JSONObject){
  root.removeAllViews();text("FITNESS INTELLIGENCE",13f,green)
  for((key,label) in listOf("recovery" to "RECOVERY","fatigue" to "FATIGUE","cardio" to "CARDIO EFFICIENCY")){
   val card=data.optJSONObject(key) ?: JSONObject()
   val t=text(label+"  •  "+card.optString("headline","No data"),12f,green)
   t.setPadding(0,dp(5),0,dp(5));t.isClickable=true;t.setOnClickListener{detail(label,key,card)}
  }
  text(data.optString("cache_status"),10f);text(data.optString("diagnostics"),10f);data.optString("intel_error").takeIf{it.isNotBlank()}?.let{text(it,10f)}
  text("Tap a metric for details",10f,0xffb0beb7.toInt())
  button("Record / tools"){open("menu")}
  button("Daily activity & data quality"){detail("Daily activity","daily",data.optJSONObject("daily")?:JSONObject())}
  button("Export all data"){open("export")}
  data.optString("sync_message").takeIf{it.isNotBlank()}?.let{text(it,10f)}
  button("Sync OpenGym"){load(true)}
  button("Refresh"){load()}
 }
 private fun detail(label:String,key:String,card:JSONObject){
  selectedDetail=key;root.removeAllViews();text(label,16f,green);text(card.optString("detail","No measurements yet"),12f)
  when(key){
   "recovery"->{button("Morning HR"){open("rest")};button("Post-cardio recovery"){open("recovery")};button("Sleep / motion"){open("sleep")}}
   "fatigue"->{button("OpenGym"){open("set")};button("Sync OpenGym"){load(true)}}
   "cardio"->button("Standardised cardio test"){open("cardio")}
   "daily"->{button("Sync OpenGym"){load(true)};button("Sensor inventory"){open("inventory")}}
  }
  button("Back"){selectedDetail=null;load()}
 }
}

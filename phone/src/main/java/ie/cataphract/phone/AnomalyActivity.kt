package ie.cataphract.phone
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.*
import android.view.View
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

class AnomalyActivity:Activity(){
 private lateinit var root:LinearLayout
 private var tab="pending"
 private var deferred=false
 private val green=0xff5effa2.toInt()
 private val purple=0xffc977ff.toInt()
 private var busy=false
 private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
 private fun label(s:String,size:Float=15f,color:Int=Color.WHITE)=TextView(this).apply{text=s;textSize=size;setTextColor(color);setPadding(dp(8),dp(6),dp(8),dp(6))}
 private fun glass(accent:Int)=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,intArrayOf(0xff171822.toInt(),0xff080a10.toInt())).apply{cornerRadius=dp(12).toFloat();setStroke(dp(1),accent and 0x66ffffff)}
 private fun button(s:String,action:()->Unit)=Button(this).apply{text=s;isAllCaps=false;textSize=14f;minHeight=dp(48);setTextColor(Color.WHITE);background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),glass(purple),null);setPadding(dp(6),dp(10),dp(6),dp(10));setOnClickListener{action()}}
 private fun fmt(v:Double)=String.format(Locale.US,"%.1f",v)
 private fun signed(v:Double)=if(v>=0)"+"+fmt(v) else fmt(v)
 private fun stamp(v:Long,z:String):String=runCatching{DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm:ss z").format(Instant.ofEpochMilli(v).atZone(runCatching{ZoneId.of(z)}.getOrDefault(ZoneId.systemDefault())))}.getOrDefault("Unknown time")
 override fun onCreate(b:Bundle?){super.onCreate(b);AnomalySync.schedule(this);render()}
 override fun onResume(){super.onResume();render()}
 private fun render(){
  root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xff10091a.toInt(),0xff05090a.toInt(),Color.BLACK));setPadding(dp(12),dp(18),dp(12),dp(24))}
  setContentView(ScrollView(this).apply{addView(root)})
  root.addView(label("CATAPHRACT // ANOMALY",23f,green))
  val snapshot=runCatching{AnomalyStore.snapshot(this)}
  if(snapshot.isFailure){root.addView(label("Review database unavailable. Existing records retained. "+snapshot.exceptionOrNull()?.message));return}
  val all=AnomalyStore.events(snapshot.getOrThrow())
  val status=AnomalySync.prefs(this).getString("status","Waiting for first watch snapshot")
  root.addView(label(status.orEmpty(),13f,purple))
  val last=snapshot.getOrThrow().optLong("last_analysis")
  if(last>0)root.addView(label("Last analysis: "+stamp(last,""),12f))
  root.addView(button(if(busy)"Checking..." else "Sync and analyse now"){if(!busy){busy=true;render();Thread{AnomalySync.run(this);runOnUiThread{busy=false;if(!isDestroyed)render()}}.start()}})
  val bar=LinearLayout(this)
  for((key,name) in listOf("pending" to "Review","recorded" to "Recorded","dismissed" to "Dismissed")){
   bar.addView(button(name+" ("+all.count{it.optString("decision","pending")==key}+")"){tab=key;render()}.apply{if(tab==key)setTextColor(green)},LinearLayout.LayoutParams(0,-2,1f))
  }
  root.addView(bar)
  if(tab=="pending")root.addView(CheckBox(this).apply{text="Include lower-priority events";setTextColor(Color.WHITE);isChecked=deferred;setOnCheckedChangeListener{_,checked->deferred=checked;render()}})
  val events=AnomalyStore.display(this,tab,deferred)
  if(events.isEmpty())root.addView(label("No qualifying events in this view. Missing data is not normal data; baselines require at least three prior comparable days or sessions."))
  for(e in events.take(80))card(e,all)
  if(events.size>80)root.addView(label("Showing the top 80 events. Full review history is retained in the export.",12f))
 }
 private fun card(e:JSONObject,all:List<JSONObject>){
  val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(10),dp(8),dp(12));background=glass(green)}
  val lp=LinearLayout.LayoutParams(-1,-2);lp.setMargins(0,dp(8),0,dp(8));root.addView(box,lp)
  val start=e.optLong("start");val end=e.optLong("end");val z=e.optString("zone")
  box.addView(label(e.optString("kind"),19f,green))
  box.addView(label(stamp(start,z)+(if(end>start)" to "+stamp(end,z)+" ("+fmt((end-start)/60000.0)+" min)" else " | logged set/session time"),13f,purple))
  val unit=e.optString("unit")
  box.addView(label("Observed "+fmt(e.optDouble("observed"))+" "+unit+" | baseline "+fmt(e.optDouble("baseline"))+" "+unit,16f))
  box.addView(label("Deviation "+signed(e.optDouble("delta"))+" "+unit+" ("+signed(e.optDouble("percent"))+"%)\nRobust score "+fmt(e.optDouble("robust_score"))+" | prior observations "+e.optInt("baseline_n")+" | event samples "+e.optInt("samples"),13f))
  box.addView(label("During: "+e.optString("context"),15f,green))
  box.addView(label("Before: "+e.optString("preceding")+"\nSpotify: "+e.optString("music"),13f))
  box.addView(label("Evidence: "+e.optString("evidence"),13f))
  box.addView(label("Potential context: "+e.optString("explanation")+"\n"+e.optString("cause_confidence"),13f))
  box.addView(label("Personal relevance: "+signed(AnomalyStore.relevance(e,all))+" (feedback adjusts ranking, not physiological validity)",12f,purple))
  val reasons=arrayOf("Uncertain","Meaningful","Expected in context","Measurement error","Not relevant")
  val spinner=Spinner(this).apply{adapter=ArrayAdapter(this@AnomalyActivity,android.R.layout.simple_spinner_dropdown_item,reasons);setSelection(reasons.indexOf(e.optString("reason")).coerceAtLeast(0))}
  box.addView(spinner)
  val note=EditText(this).apply{hint="Optional context: caffeine, sleep, technique...";setTextColor(Color.WHITE);setHintTextColor(0xffaaaaaa.toInt());setText(e.optString("note"));minLines=1;maxLines=3}
  box.addView(note)
  fun choose(decision:String){runCatching{AnomalyStore.review(this,e.getString("id"),decision,spinner.selectedItem.toString(),note.text.toString())}.onSuccess{render()}.onFailure{Toast.makeText(this,it.message,Toast.LENGTH_LONG).show()}}
  val actions=LinearLayout(this)
  if(tab=="pending"){actions.addView(button("Dismiss"){choose("dismissed")},LinearLayout.LayoutParams(0,-2,1f));actions.addView(button("Record"){choose("recorded")},LinearLayout.LayoutParams(0,-2,1f))}
  else{actions.addView(button("Save review"){choose(tab)},LinearLayout.LayoutParams(0,-2,1f));actions.addView(button("Undo"){choose("pending")},LinearLayout.LayoutParams(0,-2,1f))}
  box.addView(actions)
 }
}

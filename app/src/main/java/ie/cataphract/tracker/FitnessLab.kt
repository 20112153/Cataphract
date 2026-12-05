package ie.cataphract.tracker

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.hardware.*
import android.os.*
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import java.time.Instant
import java.util.Locale
import kotlin.math.sqrt

/** Explicit, bounded foreground sessions; never activate undocumented vendor sensors. */
class FitnessLab:Activity(), SensorEventListener {
    private val sm by lazy { getSystemService(SensorManager::class.java) }
    private val handler=Handler(Looper.getMainLooper())
    private lateinit var root:LinearLayout
    private lateinit var status:TextView
    private var mode=""
    private var exercise=""
    private var loadKg=0.0
    private var actualReps=0
    private var speed=6.0
    private var grade=8.0
    private var hrMax=200
    private val gyro=mutableListOf<MotionAnalysis.Point>()
    private val accelVectors=mutableListOf<List<Float>>()
    private val gyroVectors=mutableListOf<List<Float>>()
    private var timerRunning=false
    private var timerStart=0L
    private val timerTick=object:Runnable{override fun run(){if(timerRunning){status.text="Rest: "+(SystemClock.elapsedRealtime()-timerStart)/1000+" s";handler.postDelayed(this,1000)}}}
    private fun record(metric:String,value:Any,unit:String="state"){
        Core.sensorRows(this,listOf(Core.SensorRow(Instant.now(),metric,value.toString(),unit)))
    }
    private var started=0L
    private var wall=0L
    private var limit=0L
    private var running=false
    private var wear:Int?=null
    private var everOff=false
    private val rows=mutableListOf<Core.SensorRow>()
    private val hr=mutableListOf<Pair<Long,Float>>()
    private val pressure=mutableListOf<Pair<Long,Float>>()
    private val motion=mutableListOf<Float>()
    private val last=mutableMapOf<Int,Long>()
    private val active=mutableListOf<String>()
    private val tick=object:Runnable { override fun run(){
        if(!running)return
        val elapsed=SystemClock.elapsedRealtime()-started
        if(elapsed>=limit){finishSession(true);return}
        val latest=hr.lastOrNull()?.second?.let{String.format(Locale.US,"%.0f bpm",it)} ?: "--"
        status.text="$mode\n"+((limit-elapsed+999)/1000)+" s left\nHR: $latest\nWear: "+when(wear){1->"on wrist";0->"off wrist";else->"unknown"}+"\nMotion samples: "+motion.size+"\nPressure samples: "+pressure.size
        handler.postDelayed(this,1000)
    }}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val scroll=ScrollView(this);root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(36,40,36,40);setBackgroundColor(Color.BLACK)}
        scroll.addView(root);setContentView(scroll)
        when(intent.getStringExtra("lab_mode")){
            "rest"->start("rest",60000);"recovery"->start("recovery",120000)
            "set"->openGym();"cardio"->cardioSetup();"timer"->openGym()
            "marker"->openGym();"inventory"->inventory();"sleep"->sleepMenu()
            else->menu()
        }
    }
    private fun text(s:String,size:Float=13f):TextView=TextView(this).apply{
        text=s;textSize=size;setTextColor(Color.WHITE);gravity=Gravity.CENTER;setPadding(0,8,0,8);root.addView(this)
    }
    private fun button(label:String,action:()->Unit){root.addView(Button(this).apply{text=label;isAllCaps=false;setOnClickListener{action()}})}
    private fun menu(){
        root.removeAllViews();text("FITNESS LAB",18f)
        text("Opt-in sensor sessions. Keep watch on wrist. Results are exported with fitness data.")
        button("Morning check (60 s)"){start("rest",60000)}
        button("Post-cardio HR (120 s)"){start("recovery",120000)}
        button("OpenGym workout tracking"){openGym()}
        button("Standardised cardio (6 min)"){cardioSetup()}
        text("Gym sets, rests and workout times come from OpenGym backups.")
        button("Overnight motion"){sleepMenu()}
        button("Relative elevation (120 s)"){start("elevation",120000)}
        button("Sensor inventory"){inventory()}
        button("Back"){finish()}
    }
    private fun field(label:String,value:String,numeric:Boolean=false):EditText{
        text(label,11f)
        return EditText(this).apply{setText(value);setTextColor(Color.WHITE);textSize=14f;setSingleLine();if(numeric)inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED;root.addView(this)}
    }
    private fun openGym(){
        val i=packageManager.getLaunchIntentForPackage("ch.duartesantos.opengym")
        if(i==null)Toast.makeText(this,"OpenGym not installed",Toast.LENGTH_SHORT).show() else startActivity(i)
    }
    private fun setSetup(){
        root.removeAllViews();text("Label your set",18f)
        val p=Core.prefs(this)
        val ex=field("Exercise",p.getString("lastExercise","Bench press")!!)
        val weight=field("Load kg",p.getString("lastLoad","100")!!,true)
        val reps=field("Planned reps (confirm after)",p.getString("lastReps","5")!!,true)
        button("Start motion capture"){
            val e=ex.text.toString().trim().replace('|','_').replace(',','_').replace('\n',' ').take(40)
            val w=weight.text.toString().toDoubleOrNull();val n=reps.text.toString().toIntOrNull()
            if(e.isBlank()||w==null||w !in 0.0..1000.0||n==null||n !in 1..100){Toast.makeText(this,"Enter valid exercise, load and reps",Toast.LENGTH_SHORT).show();return@button}
            exercise=e;loadKg=w;actualReps=n
            p.edit().putString("lastExercise",e).putString("lastLoad",w.toString()).putString("lastReps",n.toString()).apply()
            start("set",60000)
        }
        button("Back"){menu()}
    }
    private fun cardioSetup(){
        root.removeAllViews();text("Cardio benchmark",18f);text("Use the same treadmill workload, after your normal warmup. Stop if uncomfortable. Watch does not control the treadmill.")
        val p=Core.prefs(this);val s=field("Speed km/h",p.getString("cardioSpeed","6.0")!!,true);val g=field("Incline %",p.getString("cardioGrade","8.0")!!,true);val h=field("Your HR max (estimate editable)",p.getString("cardioHRMax","200")!!,true)
        button("Start 6 min test"){
            val a=s.text.toString().toDoubleOrNull();val b=g.text.toString().toDoubleOrNull();val m=h.text.toString().toIntOrNull()
            if(a==null||a !in 1.0..20.0||b==null||b !in -10.0..25.0||m==null||m !in 100..230){Toast.makeText(this,"Invalid workload or HR max",Toast.LENGTH_SHORT).show();return@button}
            speed=a;grade=b;hrMax=m;p.edit().putString("cardioSpeed",a.toString()).putString("cardioGrade",b.toString()).putString("cardioHRMax",m.toString()).apply();start("cardio",360000)
        }
        button("Back"){menu()}
    }
    private fun marker(){
        root.removeAllViews();text("Workout marker",18f)
        val p=Core.prefs(this);val open=p.getBoolean("workoutOpen",false)
        text(if(open)"Workout currently marked active" else "No active marked workout")
        text("Mark the start and end of all deliberate exercise. Unmarked exercise can still appear as everyday activity.")
        button(if(open)"End workout" else "Start workout"){
            runCatching{record("fitness_marker",if(open)"end" else "start");p.edit().putBoolean("workoutOpen",!open).apply()}.onFailure{Toast.makeText(this,"Save failed",Toast.LENGTH_SHORT).show()};marker()
        }
        button("Back"){menu()}
    }
    private fun restTimer(){
        root.removeAllViews();text("Rest timer",18f)
        val p=Core.prefs(this);val previous=p.getLong("lastSetEndElapsed",-1)
        timerStart=if(previous>=0 && SystemClock.elapsedRealtime()-previous in 0..900000)previous else SystemClock.elapsedRealtime()
        p.edit().putLong("lastSetEndElapsed",timerStart).apply()
        timerRunning=true;status=text("Rest: 0 s",20f)
        button("End rest / log"){stopTimer(true);menu()}
        button("Cancel"){stopTimer(false);Core.prefs(this).edit().remove("lastSetEndElapsed").apply();menu()}
        timerTick.run()
    }
    private fun stopTimer(save:Boolean){
        if(!timerRunning)return
        timerRunning=false;handler.removeCallbacks(timerTick)
        if(save){runCatching{record("fitness_intel_rest_duration",(SystemClock.elapsedRealtime()-timerStart)/1000.0,"s")};Core.prefs(this).edit().remove("lastSetEndElapsed").apply()}
    }
    private fun sleepMenu(){
        root.removeAllViews();text("Overnight motion",18f)
        text("Optional 8h sleep or 4h daytime low-rate batched movement logging. Keep watch on wrist; still wrist does not establish sedentary posture or sleep stage. Gaps may occur during suspension.")
        button("Start 8h sleep motion"){if(Core.allowed(this,"android.permission.ACTIVITY_RECOGNITION")){runCatching{startForegroundService(android.content.Intent(this,SleepMotionService::class.java))}.onSuccess{Toast.makeText(this,"Sleep monitoring requested",Toast.LENGTH_SHORT).show()}.onFailure{Toast.makeText(this,"Unable to start",Toast.LENGTH_SHORT).show()}}else Toast.makeText(this,"Grant activity permission in Cataphract",Toast.LENGTH_SHORT).show()}
        button("Start 4h daytime motion"){if(Core.allowed(this,"android.permission.ACTIVITY_RECOGNITION")){runCatching{startForegroundService(android.content.Intent(this,SleepMotionService::class.java).putExtra("daytime",true))}.onSuccess{Toast.makeText(this,"Daytime monitoring requested",Toast.LENGTH_SHORT).show()}.onFailure{Toast.makeText(this,"Unable to start",Toast.LENGTH_SHORT).show()}}else Toast.makeText(this,"Grant activity permission in Cataphract",Toast.LENGTH_SHORT).show()}
        button("Stop monitoring"){stopService(android.content.Intent(this,SleepMotionService::class.java));Toast.makeText(this,"Stopped",Toast.LENGTH_SHORT).show()}
        button("Back"){menu()}
    }
    private fun inventory(){
        root.removeAllViews();text("Sensor inventory",18f)
        text("Hardware listed does not imply usable or validated data. Vendor sensors are not activated.")
        val sensors=sm.getSensorList(Sensor.TYPE_ALL).distinctBy{it.stringType}
        button("Save inventory to export"){
            val at=Instant.now()
            val records=sensors.map{Core.SensorRow(at,"fitness_sensor_inventory",listOf(it.stringType,it.name,it.vendor,it.type,it.minDelay,it.maxDelay,it.resolution,it.maximumRange,it.power,it.isWakeUpSensor).joinToString("|"),"type_name_vendor_id_min_us_max_us_resolution_range_power_mA_wakeup")}
            val ok=runCatching{Core.sensorRows(this,records)}.isSuccess
            Toast.makeText(this,if(ok)"Inventory saved" else "Save failed",Toast.LENGTH_SHORT).show()
        }
        sensors.forEach{text(it.name+"\n"+it.stringType,11f)}
        button("Back"){menu()}
    }
    private fun subscribe(type:Int,period:Int){
        val sensor=sm.getDefaultSensor(type,false) ?: return
        if(runCatching{sm.registerListener(this,sensor,period)}.getOrDefault(false))active.add(sensor.stringType)
    }
    private fun start(kind:String,duration:Long){
        if(running)return
        if(kind in listOf("rest","recovery","cardio") && !Core.allowed(this,"android.permission.BODY_SENSORS")){
            root.removeAllViews();text("Grant fitness permissions from Cataphract first.");button("Back"){menu()};return
        }
        mode=kind;limit=duration;started=SystemClock.elapsedRealtime();wall=System.currentTimeMillis()
        rows.clear();hr.clear();pressure.clear();motion.clear();gyro.clear();accelVectors.clear();gyroVectors.clear();last.clear();active.clear();wear=null;everOff=false
        running=true;window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root.removeAllViews()
        text(when(kind){"rest"->"Sit quietly after resting 5 min.";"recovery"->"Start promptly after normal cardio. Recover safely as usual.";"set"->"Begin your set. Tap Finish set when done."; "cardio"->"Maintain $speed km/h at $grade% grade for six minutes.";else->"Relative height only; weather and wrist position affect it."})
        status=text("Starting sensors…")
        button(if(kind=="set")"Finish set" else "Stop / save partial"){finishSession(kind=="set")}
        subscribe(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT,1000000)
        when(kind){
            "rest","recovery","cardio"->{subscribe(Sensor.TYPE_HEART_RATE,1000000);subscribe(Sensor.TYPE_LINEAR_ACCELERATION,200000)}
            "set"->{subscribe(Sensor.TYPE_ACCELEROMETER,50000);subscribe(Sensor.TYPE_GYROSCOPE,50000)}
            "elevation"->subscribe(Sensor.TYPE_PRESSURE,1000000)
        }
        if(active.none{!it.contains("offbody")}){finishSession(false);return}
        tick.run()
    }
    private fun add(t:Long,name:String,value:Any,unit:String){
        if(rows.size>=4000)return
        rows.add(Core.SensorRow(Instant.ofEpochMilli(wall+t),"fitness_lab_"+mode+"_"+name,value.toString(),unit))
    }
    override fun onSensorChanged(e:SensorEvent){
        if(!running)return
        val t=e.timestamp/1000000-started
        if(t<0 || t>limit || e.values.isEmpty())return
        val type=e.sensor.type
        val v=e.values
        if(type==Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT){
            wear=if(v[0]>=0.5f)1 else 0
            if(wear==0)everOff=true
            add(t,"wear",wear!!,"state");return
        }
        val minGap=when(type){Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_GYROSCOPE->45L;Sensor.TYPE_LINEAR_ACCELERATION->180L;Sensor.TYPE_PRESSURE->800L;else->0L}
        if(t-(last[type] ?: -10000L)<minGap)return
        last[type]=t
        when(type){
            Sensor.TYPE_HEART_RATE->if(v[0].isFinite() && v[0]>0 && e.accuracy>=SensorManager.SENSOR_STATUS_ACCURACY_LOW && wear!=0){
                hr.add(t to v[0]);add(t,"hr",v[0],"bpm");add(t,"hr_accuracy",e.accuracy,"state")
            }
            Sensor.TYPE_PRESSURE->if(v[0].isFinite() && v[0] in 300f..1100f){pressure.add(t to v[0]);add(t,"pressure",v[0],"hPa")}
            Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_GYROSCOPE,Sensor.TYPE_LINEAR_ACCELERATION->if(v.size>=3 && v.take(3).all{it.isFinite()}){
                val mag=sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2])
                if(type!=Sensor.TYPE_GYROSCOPE)motion.add(mag) else gyro.add(MotionAnalysis.Point(t,mag.toDouble()))
                if(mode=="set" && type==Sensor.TYPE_ACCELEROMETER)accelVectors.add(v.take(3))
                if(mode=="set" && type==Sensor.TYPE_GYROSCOPE)gyroVectors.add(v.take(3))
                val name=when(type){Sensor.TYPE_ACCELEROMETER->"accel";Sensor.TYPE_GYROSCOPE->"gyro";else->"linear_accel"}
                add(t,name,v.take(3).joinToString("|"),if(type==Sensor.TYPE_GYROSCOPE)"rad/s_xyz" else "m/s2_xyz")
            }
        }
    }
    override fun onAccuracyChanged(s:Sensor?,accuracy:Int){}
    private fun median(values:List<Float>):Float?{
        if(values.isEmpty())return null
        val x=values.sorted();return (x[(x.size-1)/2]+x[x.size/2])/2
    }
    private fun finishSession(complete:Boolean,show:Boolean=true){
        if(!running)return
        running=false;handler.removeCallbacks(tick);sm.unregisterListener(this);window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val elapsed=(SystemClock.elapsedRealtime()-started).coerceIn(0,limit)
        val msg=mutableListOf("Duration: "+elapsed/1000+" s","Sensors: "+active.size)
        add(0,"session_start",wall,"epoch_ms");add(elapsed,"session_end",wall,"session_id")
        add(elapsed,"completed",complete,"state");add(elapsed,"duration",elapsed/1000.0,"s")
        add(elapsed,"off_wrist_seen",everOff,"state");add(elapsed,"wear_known",wear!=null,"state")
        add(elapsed,"sensors",active.joinToString("|"),"list")
        if(mode=="rest" || mode=="recovery"){
            val rms=if(motion.isNotEmpty())sqrt(motion.map{it.toDouble()*it}.average()) else null
            rms?.let{add(elapsed,"motion_rms",it,"m/s2")}
            if(mode=="rest"){
                val readings=hr.filter{it.first>=15000}.map{it.second}
                if(complete && !everOff && readings.size>=3 && rms!=null && rms<0.5){
                    median(readings)?.let{add(elapsed,"quiet_hr_median",it,"bpm");msg.add("Quiet HR: "+it.toInt()+" bpm")}
                }else msg.add("No reliable complete quiet-HR result; raw valid readings saved.")
            }else{
                fun near(target:Long,tolerance:Long)=hr.minByOrNull{kotlin.math.abs(it.first-target)}?.takeIf{kotlin.math.abs(it.first-target)<=tolerance}?.second
                val initial=hr.firstOrNull()?.takeIf{it.first<=15000}?.second
                val h60=near(60000,8000);val h120=near(120000,8000)
                if(!everOff && initial!=null){
                    add(elapsed,"initial_hr",initial,"bpm")
                    h60?.let{add(elapsed,"hr_at_60s",it,"bpm");add(elapsed,"hr_change_60s",initial-it,"bpm");msg.add("60s change: "+(initial-it).toInt()+" bpm")}
                    h120?.let{add(elapsed,"hr_at_120s",it,"bpm");add(elapsed,"hr_change_120s",initial-it,"bpm");msg.add("120s change: "+(initial-it).toInt()+" bpm")}
                }
                msg.add("First valid post-stop HR, not clinical peak-based HR recovery.")
            }
        }else if(mode=="cardio"){
            add(elapsed,"speed_kmh",speed,"km/h");add(elapsed,"grade",grade,"percent");add(elapsed,"hr_max_assumption",hrMax,"bpm")
            val zones=DoubleArray(6);var covered=0.0;var finalCovered=0.0
            hr.zipWithNext().forEach{(a,b)->
                val gap=b.first-a.first
                if(gap in 1..15000){
                    val fraction=a.second/hrMax;val z=when{fraction<0.5->0;fraction<0.6->1;fraction<0.7->2;fraction<0.8->3;fraction<0.9->4;else->5}
                    zones[z]+=gap/1000.0;covered+=gap/1000.0
                    finalCovered+=(b.first-maxOf(a.first,240000L)).coerceAtLeast(0)/1000.0
                }
            }
            zones.forEachIndexed{i,v->add(elapsed,"zone_"+i+"_seconds",v,"s")}
            add(elapsed,"hr_coverage",covered,"s");add(elapsed,"final_2min_coverage",finalCovered,"s")
            val med=median(hr.filter{it.first>=240000}.map{it.second})
            if(complete && !everOff && med!=null && finalCovered>=60 && hr.count{it.first>=240000}>=5){
                rows.add(Core.SensorRow(Instant.ofEpochMilli(wall+elapsed),"fitness_intel_cardio_result","$speed|$grade|$med|$finalCovered","speed_grade_bpm_coverage"))
                msg.add("Final 2-min HR: "+med.toInt()+" bpm")
            }else msg.add("Insufficient complete HR coverage for benchmark. Raw data saved.")
            msg.add("HR coverage: "+covered.toInt()+" s. Zone estimates use entered HR max.")
        }else if(mode=="set"){
            add(elapsed,"exercise",exercise,"label");add(elapsed,"load",loadKg,"kg")
            val m=MotionAnalysis.analyse(gyro);val vector=ExerciseTemplates.vector(accelVectors,gyroVectors)
            val examples=runCatching{Intelligence.read(java.io.File(filesDir,"metrics-v2.csv"),Instant.now()).filter{it.metric=="fitness_intel_exercise_template"}.mapNotNull{val parts=it.value.split('|');val nums=parts.drop(1).mapNotNull{v->v.toDoubleOrNull()};if(nums.size==9)ExerciseTemplates.Example(parts[0],nums)else null}}.getOrDefault(emptyList())
            val prediction=vector?.let{ExerciseTemplates.classify(it,examples)}
            add(elapsed,"template_prediction",prediction ?: "unknown","label")
            msg.add("Experimental exercise match: "+(prediction ?: "not enough reliable labelled examples"))
            add(elapsed,"estimated_motion_peaks",m.peaks,"count");add(elapsed,"motion_confidence",m.confidence,"state")
            m.cycleSeconds?.let{add(elapsed,"cycle_median",it,"s")}
            msg.add("Experimental peaks: "+m.peaks+"; "+m.confidence)
            msg.add("Cycle median: "+(m.cycleSeconds?.let{String.format(Locale.US,"%.2f s",it)}?:"unavailable"))
            if(complete && !everOff && show){
                val stamp=Instant.ofEpochMilli(wall+elapsed)
                val saved=runCatching{Core.sensorRows(this,rows.toList())}.isSuccess
                Core.prefs(this).edit().putLong("lastSetEndElapsed",SystemClock.elapsedRealtime()).apply()
                root.removeAllViews();text("Confirm completed set",18f);text(msg.joinToString("\n"))
                val rep=field("Actual reps",actualReps.toString(),true)
                button("Save confirmed reps"){
                    val n=rep.text.toString().toIntOrNull()
                    if(n==null||n !in 1..100){Toast.makeText(this,"Enter actual reps",Toast.LENGTH_SHORT).show();return@button}
                    val rr=mutableListOf(Core.SensorRow(stamp,"fitness_intel_set_confirmed","$exercise|$loadKg|$n|"+m.peaks+"|"+m.confidence,"exercise_load_reps_peaks_quality"))
                    if(vector!=null && gyro.size>=50 && accelVectors.size>=50)rr.add(Core.SensorRow(stamp,"fitness_intel_exercise_template",exercise+"|"+vector.joinToString("|"),"label_normalized_motion_features"))
                    if(m.cycleSeconds!=null && kotlin.math.abs(m.peaks-n)<=1)rr.add(Core.SensorRow(stamp,"fitness_intel_set_result","$exercise|$loadKg|$n|"+m.peaks+"|"+m.cycleSeconds,"exercise_load_reps_peaks_seconds"))
                    if(saved && runCatching{Core.sensorRows(this,rr)}.isSuccess){restTimer()}else{Toast.makeText(this,"Save failed",Toast.LENGTH_SHORT).show()}
                }
                button("Skip confirmation"){menu()};return
            }
            msg.add("Partial trace only; no fatigue comparison.")
        }else{
            val first=median(pressure.filter{it.first<=10000}.map{it.second})
            val end=median(pressure.filter{it.first>=elapsed-10000}.map{it.second})
            if(elapsed>=20000 && first!=null && end!=null){
                val delta=SensorManager.getAltitude(first,end)
                if(delta.isFinite()){add(elapsed,"relative_height",delta,"m");msg.add(String.format(Locale.US,"Relative height: %.1f m",delta))}
            }else msg.add("Insufficient pressure readings")
        }
        val saved=runCatching{Core.sensorRows(this,rows.toList())}.isSuccess
        msg.add(if(saved)"Saved to fitness export." else "Save failed.")
        if(show){root.removeAllViews();text("Session result",18f);text(msg.joinToString("\n"));button("Back"){menu()}}
    }
    override fun onResume(){super.onResume();if(timerRunning){handler.removeCallbacks(timerTick);timerTick.run()}}
    override fun onPause(){if(running)finishSession(false);handler.removeCallbacks(timerTick);super.onPause()}
    override fun onDestroy(){if(running)finishSession(false,false);if(timerRunning)stopTimer(false);handler.removeCallbacksAndMessages(null);super.onDestroy()}
}

package ie.cataphract.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.*
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import android.app.DatePickerDialog
import java.util.concurrent.TimeUnit

class PhoneActivity: Activity() {
    private lateinit var status:TextView
    private lateinit var gymStatus:TextView
    private lateinit var musicStatus:TextView
    private lateinit var healthStatus:TextView
    private lateinit var sourceStatus:TextView
    private lateinit var sourceRefreshButton:Button
    private lateinit var sourceProgress:ProgressBar
    private var sourceRefreshTicket=0
    private var sourceRefreshActive=false
    private var sourceRefreshManual=false
    private lateinit var discoveryStatus:TextView
    private lateinit var accessStatus:TextView
    private lateinit var googleBridgeStatus:TextView
    private lateinit var rangeLabel:TextView
    private lateinit var fromButton:Button
    private lateinit var toButton:Button
    private lateinit var freshWatch:CheckBox
    private var lastSourceSignature=""
    private var fromDate:LocalDate?=null
    private var toDate:LocalDate?=null
    private lateinit var mfpStatus:TextView
    private lateinit var renphoStatus:TextView
    private lateinit var gymSync:Button
    private lateinit var receive:Button
    private lateinit var share:Button
    private lateinit var progress:ProgressBar
    private var latest:Uri?=null
    private var busy=false
    private val path="/cataphract/export/v1"
    private val green=Color.rgb(94,255,162)
    private val purple=Color.rgb(201,119,255)
    private val muted=Color.rgb(171,183,193)
    private val white=Color.rgb(237,242,248)
    private fun dp(n:Int)=(n*resources.displayMetrics.density+0.5f).toInt()
    private fun shape(start:Int,end:Int,border:Int,r:Int=16)=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(start,end)).apply{cornerRadius=dp(r).toFloat();setStroke(dp(1),border)}
    private fun label(s:String,size:Float,color:Int=white,bold:Boolean=false)=TextView(this).apply{
        text=s;textSize=size;setTextColor(color);if(bold)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        setLineSpacing(dp(2).toFloat(),1.05f);setPadding(0,dp(3),0,dp(3))
    }
    private fun panel(parent:LinearLayout,kicker:String,title:String,accent:Int):LinearLayout{
        val box=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(15),dp(16),dp(16))
            background=shape(Color.rgb(17,21,29),Color.rgb(7,9,14),accent and 0x66ffffff)
        }
        parent.addView(box,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
        box.addView(label(kicker,11f,accent,true).apply{letterSpacing=.15f})
        box.addView(label(title,21f,white,true))
        return box
    }
    private fun button(parent:LinearLayout,s:String,accent:Int=green,primary:Boolean=false,onTap:()->Unit):Button {
        val b=Button(this).apply{
            text=s;isAllCaps=false;textSize=15f;setTextColor(if(primary)Color.rgb(5,20,13) else white)
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            minHeight=dp(50);minimumHeight=dp(50);setPadding(dp(10),dp(12),dp(10),dp(12))
            val bg=if(primary)shape(green,Color.rgb(39,194,129),green,12) else shape(Color.rgb(20,25,32),Color.rgb(10,12,18),accent and 0x99ffffff.toInt(),12)
            background=RippleDrawable(ColorStateList.valueOf(0x33ffffff),bg,null)
            setOnClickListener{onTap()}
        }
        parent.addView(b,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        return b
    }
    private fun refreshSources(){
        healthStatus.text=HealthBridge.status(this)
        accessStatus.text=HealthBridge.sourceStatus(this)
        googleBridgeStatus.text=HealthBridge.googleStatus(this)
        if(!sourceRefreshActive)sourceStatus.text=ExportPresentation.sourceOverview(SourceSync.status(this))
        discoveryStatus.text=SourceDiscovery.status(this)
        mfpStatus.text="MyFitnessPal: "+UnifiedExport.importStatus(this,"myfitnesspal")
        renphoStatus.text="Renpho: "+UnifiedExport.importStatus(this,"renpho")
    }
    private lateinit var overview:TextView
    private lateinit var lastArchive:TextView
    private lateinit var rangeChoice:Button
    private lateinit var customRange:LinearLayout
    private lateinit var contentScroll:ScrollView
    private lateinit var pages:List<LinearLayout>
    private lateinit var tabButtons:List<Button>
    private var selectedTab=0
    private fun switchTab(index:Int){
        selectedTab=index.coerceIn(0,2)
        pages.forEachIndexed{i,v->v.visibility=if(i==selectedTab)View.VISIBLE else View.GONE}
        tabButtons.forEachIndexed{i,b->
            val chosen=i==selectedTab
            b.setTextColor(if(chosen)Color.rgb(5,20,13) else white)
            b.background=RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                if(chosen)shape(green,Color.rgb(39,194,129),green,10) else shape(Color.rgb(20,25,32),Color.rgb(10,12,18),0xff3d4353.toInt(),10),null)
            b.isSelected=chosen
        }
        contentScroll.post{contentScroll.scrollTo(0,0)}
    }
    private fun folderPicker(code:Int){
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),code)
    }
    private fun chooseRange(){
        val options=arrayOf("Today","Last 7 days","Last 30 days","Last 90 days","All available history","Custom dates")
        AlertDialog.Builder(this).setTitle("Choose export range").setItems(options){_,i->
            val today=LocalDate.now()
            if(i==5){customRange.visibility=View.VISIBLE;pickDate(true)}
            else{customRange.visibility=View.GONE
                if(i==4)setDates(null,null)else setDates(today.minusDays(listOf(0L,6L,29L,89L)[i]),today)
            }
        }.show()
    }
    private fun showSavedArchive(){
        val name=latest?.let{u->runCatching{contentResolver.query(u,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{q->if(q.moveToFirst())q.getString(0)else null}}.getOrNull()}
        lastArchive.text=if(name==null)"No saved archive found. Retrieve data to create one."
            else {
                val p=getPreferences(MODE_PRIVATE)
                val details=p.getString("latest_summary",null)?.takeIf{p.getString("latest_summary_uri",null)==latest?.toString()}
                "Ready to share\n"+(details?:name)
            }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor=Color.rgb(5,7,10);window.navigationBarColor=Color.rgb(5,7,10)
        window.decorView.systemUiVisibility=0
        latest=getPreferences(MODE_PRIVATE).getString("latest",null)?.let(Uri::parse)
        fromDate=runCatching{LocalDate.parse(getPreferences(MODE_PRIVATE).getString("export_from",""))}.getOrNull()
        toDate=runCatching{LocalDate.parse(getPreferences(MODE_PRIVATE).getString("export_to",""))}.getOrNull()
        val shell=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(Color.rgb(13,9,21),Color.rgb(5,9,10),Color.BLACK))
            setPadding(dp(16),dp(10),dp(16),0)
        }
        val header=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        header.addView(ImageView(this).apply{setImageResource(R.drawable.phoenix_mark);scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Cataphract phoenix"},LinearLayout.LayoutParams(dp(54),dp(54)))
        val brand=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),0,0,0)}
        brand.addView(label("CATAPHRACT",22f,white,true))
        brand.addView(label("Fitness data hub",12f,muted))
        header.addView(brand,LinearLayout.LayoutParams(0,-2,1f));shell.addView(header)
        val nav=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        shell.addView(nav,LinearLayout.LayoutParams(-1,-2))
        tabButtons=listOf("Export","Sources","Settings").mapIndexed{i,name->
            button(nav,name,purple){switchTab(i)}.apply{
                layoutParams=LinearLayout.LayoutParams(0,dp(48),1f).apply{marginEnd=if(i==2)0 else dp(6);topMargin=dp(8)}
                minHeight=dp(48);minimumHeight=dp(48);textSize=14f
            }
        }
        val holder=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(0,0,0,dp(28))}
        contentScroll=ScrollView(this).apply{isFillViewport=true;addView(holder)}
        shell.addView(contentScroll,LinearLayout.LayoutParams(-1,0,1f))
        pages=(0..2).map{LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;holder.addView(this,LinearLayout.LayoutParams(-1,-2))}}
        val home=pages[0];val sources=pages[1];val settings=pages[2]
        // Export: one primary workflow, with the previous archive kept available.
        val export=panel(home,"01  /  EXPORT","Create unified ZIP",green)
        rangeLabel=label("",15f,green,true);export.addView(rangeLabel)
        rangeChoice=button(export,"Change date range",purple){chooseRange()}
        customRange=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE};export.addView(customRange)
        fromButton=button(customRange,"From date",purple){pickDate(true)}
        toButton=button(customRange,"Through date (inclusive)",purple){pickDate(false)}
        freshWatch=CheckBox(this).apply{
            text="Require fresh watch data";setTextColor(white);isChecked=getPreferences(MODE_PRIVATE).getBoolean("require_fresh_watch",false)
            setOnCheckedChangeListener{_,checked->getPreferences(MODE_PRIVATE).edit().putBoolean("require_fresh_watch",checked).apply()}
        }
        export.addView(freshWatch);renderRange()
        export.addView(label("Wake the watch and keep it nearby. Every export refreshes the available phone sources. If freshness is not required, an older verified watch snapshot may be used.",12f,muted))
        status=label("Ready to retrieve watch and phone data.",15f,white);export.addView(status)
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{isIndeterminate=true;indeterminateTintList=ColorStateList.valueOf(green);visibility=View.GONE}
        export.addView(progress,LinearLayout.LayoutParams(-1,dp(5)).apply{topMargin=dp(8)})
        receive=button(export,"Retrieve watch & phone data",green,true){fetch()}
        val archive=panel(home,"02  /  SAVED","Last unified ZIP",purple)
        lastArchive=label("",14f,muted);archive.addView(lastArchive)
        share=button(archive,"Share last unified ZIP",purple){shareLatest()}
        archive.addView(label("Saved in Downloads/Cataphract. Only shared when you choose a destination.",12f,muted))
        val data=panel(home,"03  /  COVERAGE","Available phone data",green)
        overview=label("",14f,white);data.addView(overview)
        button(data,"Manage data sources",purple){switchTab(1)}
        // Sources: one refresh, one import workflow, and independent source details.
        val coverage=panel(sources,"01  /  SYNC","Phone data sources",green)
        coverage.addView(label("Saved exports and live Health Connect records are separate. New vendor exports are imported when found in authorised folders.",13f,muted))
        sourceStatus=label("",14f,white);coverage.addView(sourceStatus)
        sourceProgress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{isIndeterminate=true;indeterminateTintList=ColorStateList.valueOf(green);visibility=View.GONE}
        coverage.addView(sourceProgress,LinearLayout.LayoutParams(-1,dp(5)))
        sourceRefreshButton=button(coverage,"Refresh all phone sources",green,true){refreshAuto(true,true)}
        button(coverage,"Request / import fresh exports",purple){startActivity(Intent(this,FreshExportsActivity::class.java))}
        val saved=panel(sources,"02  /  IMPORTS","Nutrition and body composition",purple)
        mfpStatus=label("",14f,white);saved.addView(mfpStatus)
        renphoStatus=label("",14f,white);saved.addView(renphoStatus)
        saved.addView(label("Share a MyFitnessPal ZIP or Renpho CSV directly to Cataphract, or use the export workflow above. Both are included automatically in the unified ZIP.",13f,muted))
        val gym=panel(sources,"03  /  TRAINING","OpenGym",green)
        gymStatus=label(OpenGymSync.prefs(this).getString("status","Choose the OpenGym backup folder.")!!,14f,muted);gym.addView(gymStatus)
        button(gym,"Choose OpenGym backup folder"){folderPicker(421)}
        button(gym,"Import OpenGym JSON once",purple){pick(422)}
        gymSync=button(gym,"Send workouts to watch",purple){syncGym()}
        gym.addView(label("Phone backup collection is included in Refresh all phone sources. Sending workouts to the watch is a separate action.",12f,muted))
        val music=panel(sources,"04  /  MONITORING","Spotify and anomaly review",green)
        musicStatus=label(SpotifyLog.status(this),14f,muted);music.addView(musicStatus)
        button(music,"Manage Spotify access"){startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}
        button(music,"Review anomalies",purple){startActivity(Intent(this,AnomalyActivity::class.java))}
        // Settings: setup and recovery controls, no repeated refresh buttons.
        val health=panel(settings,"01  /  ACCESS","Health Connect",purple)
        healthStatus=label("",14f,muted);health.addView(healthStatus)
        accessStatus=label("",14f,muted);health.addView(accessStatus)
        button(health,"Grant read permissions",purple){
            val p=HealthBridge.permissions(this);if(p.isNotEmpty())requestPermissions(p,700)else refreshSources()
        }.apply{isEnabled=android.os.Build.VERSION.SDK_INT>=34}
        button(health,"Allow background reading",purple){
            if(HealthBridge.backgroundAvailable(this)&&!HealthBridge.granted(this,HealthBridge.BACKGROUND))requestPermissions(arrayOf(HealthBridge.BACKGROUND),701)
            else Toast.makeText(this,"Background access already enabled",Toast.LENGTH_SHORT).show()
        }.apply{isEnabled=HealthBridge.backgroundAvailable(this@PhoneActivity)}
        button(health,"Open Health Connect settings",purple){runCatching{startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"))}.recoverCatching{startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))}}
        googleBridgeStatus=label("",14f,muted);health.addView(googleBridgeStatus)
        button(health,"Optional Google Health setup",purple){startActivity(Intent(this,BridgeWizardActivity::class.java))}
        button(health,"Disable Google Health fallback",purple){
            AlertDialog.Builder(this).setTitle("Disable bridge?").setMessage("Direct sources and saved imports remain intact.").setNegativeButton("Cancel",null).setPositiveButton("Disable"){_,_->HealthBridge.setGoogleEnabled(this,false);refreshAuto(true)}.show()
        }
        val storage=panel(settings,"02  /  STORAGE","Source folders",green)
        discoveryStatus=label("",13f,muted);storage.addView(discoveryStatus)
        button(storage,"Add an authorised import folder",purple){folderPicker(433)}
        button(storage,"Forget additional scan folders",purple){
            AlertDialog.Builder(this).setTitle("Forget additional folders?").setMessage("Existing imported records stay saved. OpenGym's selected backup folder is unchanged.").setNegativeButton("Cancel",null).setPositiveButton("Forget"){_,_->SourceDiscovery.forgetFolders(this);refreshSources()}.show()
        }
        val advanced=panel(settings,"03  /  ADVANCED","Maintenance",purple)
        button(advanced,"Source diagnostics",purple){AlertDialog.Builder(this).setTitle("Latest source check").setMessage(SourceSync.status(this)).setPositiveButton("OK",null).show()}
        button(advanced,"Manage local data",purple){
            AlertDialog.Builder(this).setTitle("Local data maintenance").setItems(arrayOf("Clear Health Connect cache","Remove saved MyFitnessPal imports","Remove saved Renpho imports")){_,i->
                if(i==0)AlertDialog.Builder(this).setTitle("Clear health cache?").setMessage("Original app data and saved ZIPs are unaffected.").setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->SourceSync.clearCache(this);refreshSources()}.show()
                else confirmClear(if(i==1)"myfitnesspal" else "renpho")
            }.show()
        }
        button(advanced,"Device connection / Relay",purple){startActivity(Intent(this,RelayActivity::class.java))}
        advanced.addView(label("Cataphract Phone · build 135",12f,muted))
        setContentView(shell)
        switchTab(savedInstanceState?.getInt("selected_tab",0)?:0)
        showSavedArchive()
        refreshSources()
        AnomalySync.schedule(this,true);SourceSync.schedule(this)
        if(OpenGymSync.prefs(this).contains("folder"))OpenGymSync.schedule(this)
    }
    @Deprecated("Legacy back navigation")
    override fun onBackPressed(){
        if(selectedTab!=0)switchTab(0)else super.onBackPressed()
    }
    override fun onSaveInstanceState(outState:Bundle){
        outState.putInt("selected_tab",selectedTab)
        super.onSaveInstanceState(outState)
    }

    override fun onResume(){
        super.onResume()
        refreshSources()
        SpotifyLog.rebind(this);musicStatus.text=SpotifyLog.status(this);runCatching{SpotifyRemote.publish(this,true)}
        val signature=HealthBridge.signature(this)
        if(!busy)refreshAuto(signature!=lastSourceSignature)
        lastSourceSignature=signature
        if(!busy)showSavedArchive()
    }
    private fun openHealthPermissions(pkg:String){
        runCatching{startActivity(Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME,pkg))}
            .recoverCatching{startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"))}
            .onFailure{Toast.makeText(this,"Open Health Connect in Android settings",Toast.LENGTH_LONG).show()}
    }
    private fun renderRange(){
        rangeLabel.text=if(fromDate==null||toDate==null)"Export range: all available history" else "Export range: ${fromDate} to ${toDate} (inclusive)"
        fromButton.text="From: "+(fromDate?.toString()?:"Choose start date")
        toButton.text="Through: "+(toDate?.toString()?:"Choose end date")
    }
    private fun setDates(from:LocalDate?,to:LocalDate?){
        if(from!=null&&to!=null&&to.isBefore(from)){Toast.makeText(this,"End date cannot precede start date",Toast.LENGTH_LONG).show();return}
        fromDate=from;toDate=to
        getPreferences(MODE_PRIVATE).edit().putString("export_from",from?.toString()).putString("export_to",to?.toString()).apply()
        renderRange()
    }
    private fun pickDate(start:Boolean){
        val today=LocalDate.now();val selected=(if(start)fromDate else toDate)?:if(start)today.minusDays(29) else today
        val dialog=DatePickerDialog(this,{_,y,m,d->
            val date=LocalDate.of(y,m+1,d)
            if(start)setDates(date,toDate?:today)else setDates(fromDate?:date,date)
        },selected.year,selected.monthValue-1,selected.dayOfMonth)
        dialog.datePicker.maxDate=System.currentTimeMillis();dialog.show()
    }
    private fun refreshAuto(force:Boolean,manual:Boolean=false){
        if(sourceRefreshActive&&!force)return
        val ticket=++sourceRefreshTicket
        sourceRefreshManual=sourceRefreshManual||manual
        sourceRefreshActive=true
        sourceRefreshButton.isEnabled=false
        sourceRefreshButton.text="Refreshing phone sources..."
        sourceProgress.visibility=View.VISIBLE
        sourceStatus.text="Reading Health Connect and accessible fitness backups...\n"+(if(SourceSync.isRefreshing())"Waiting for the current sync; a requested fresh check will run next." else "Please keep Cataphract open.")
        val started=android.os.SystemClock.elapsedRealtime()
        val handler=android.os.Handler(mainLooper)
        val tick=object:Runnable{
            override fun run(){
                if(isDestroyed||!sourceRefreshActive||ticket!=sourceRefreshTicket)return
                val elapsed=(android.os.SystemClock.elapsedRealtime()-started)/1000
                sourceRefreshButton.text="Refreshing... ${elapsed}s"
                if(elapsed>=30)sourceStatus.text="Still reading fitness sources (${elapsed}s). Android or a source provider is taking longer than usual."
                handler.postDelayed(this,1000)
            }
        }
        handler.postDelayed(tick,1000)
        fun finishRefresh(error:String?=null){
            if(isDestroyed||ticket!=sourceRefreshTicket)return
            handler.removeCallbacks(tick)
            sourceRefreshActive=false
            sourceProgress.visibility=View.GONE
            sourceRefreshButton.isEnabled=true
            sourceRefreshButton.text="Refresh all phone sources"
            val show=sourceRefreshManual;sourceRefreshManual=false
            refreshSources()
            if(error!=null)sourceStatus.text="Refresh failed: "+error+"\n"+ExportPresentation.sourceOverview(SourceSync.status(this))
            else sourceStatus.text="Latest source check\n"+ExportPresentation.sourceOverview(SourceSync.status(this))
            if(show&&!isFinishing){
                if(error!=null)AlertDialog.Builder(this).setTitle("Source check failed").setMessage(error).setPositiveButton("OK",null).show()
                else Toast.makeText(this,"Source check complete. See latest coverage.",Toast.LENGTH_SHORT).show()
            }
        }
        try{
            SourceSync.schedule(this)
            SourceSync.foreground(this,force){runOnUiThread{finishRefresh()}}
        }catch(e:Exception){finishRefresh(e.message?:e.javaClass.simpleName)}
    }
    private fun pick(code:Int){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),code)}
    private fun confirmClear(source:String){
        AlertDialog.Builder(this).setTitle("Remove imported copies?").setMessage("Only Cataphract's saved imports are removed. Original app data and previously exported ZIPs are unaffected.")
            .setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->UnifiedExport.clear(this,source);refreshSources()}.show()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){super.onRequestPermissionsResult(requestCode,permissions,grantResults);if(requestCode==700||requestCode==701){refreshSources();refreshAuto(true)}}
    @Deprecated("Legacy activity result for document picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        when(requestCode){
            421->{
                try{contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val old=OpenGymSync.prefs(this).getString("folder",null)
                    OpenGymSync.prefs(this).edit().putString("folder",uri.toString()).apply()
                    if(old!=null && old!=uri.toString())runCatching{contentResolver.releasePersistableUriPermission(Uri.parse(old),Intent.FLAG_GRANT_READ_URI_PERMISSION)}
                    OpenGymSync.schedule(this);syncGym();refreshAuto(true)
                }catch(e:Exception){gymStatus.text="Folder access not granted: "+e.message}
            }
            422->syncGym(uri)
            433->{try{SourceDiscovery.addFolder(this,uri);refreshAuto(true)}catch(e:Exception){discoveryStatus.text="Folder access failed: "+e.message}}
            431,432->{
                val source=if(requestCode==431)"myfitnesspal" else "renpho"
                val target=if(requestCode==431)mfpStatus else renphoStatus
                target.text="Reading selected export..."
                Thread{val r=runCatching{UnifiedExport.import(this,source,uri)};runOnUiThread{if(!isDestroyed){target.text=r.getOrElse{"Import failed: "+it.message};if(r.isSuccess)refreshAuto(true)}}}.start()
            }
        }
    }
    private fun syncGym(uri:Uri?=null){
        if(!gymSync.isEnabled)return
        gymSync.isEnabled=false;gymStatus.text="Reading OpenGym backup..."
        Thread{
            val result=runCatching{OpenGymSync.send(this,uri)}
            runOnUiThread{if(!isDestroyed){gymSync.isEnabled=true;gymStatus.text=result.getOrElse{it.message?:it.javaClass.simpleName}}}
        }.start()
    }
    private fun update(s:String){runOnUiThread{if(!isDestroyed)status.text=s}}
    private fun fetch(){
        if(busy)return
        val range=if(fromDate!=null&&toDate!=null)ExportPeriod(fromDate!!,toDate!!,ZoneId.systemDefault())else null
        val requireFresh=freshWatch.isChecked
        busy=true;receive.isEnabled=false;progress.visibility=View.VISIBLE;status.text="Checking paired watch..."
        Thread{
            val result=runCatching{download(range,requireFresh)}
            runOnUiThread{if(!isDestroyed){busy=false;receive.isEnabled=true;progress.visibility=View.GONE
                result.onSuccess{(uri,summary)->
                    latest=uri;share.isEnabled=true;status.text="Archive saved. Ready to share."
                    showSavedArchive()
                    refreshSources()
                }
                                        .onFailure{
                        val message=(it.message?:it.javaClass.simpleName)+"\nNo new ZIP was saved. Open both apps, check Bluetooth, and retry. Existing exports remain intact."
                        status.text=message
                        if(!isFinishing)AlertDialog.Builder(this).setTitle("Retrieval incomplete").setMessage(message).setPositiveButton("OK",null).show()
                    }
            }}
        }.start()
    }
    private fun download(range:ExportPeriod?,requireFresh:Boolean):Pair<Uri,String>{
        val client=Wearable.getDataClient(this)
        val snapshot=WatchPull.get(this,requireFresh){update(it)}
        val map=snapshot.map
        val expected=map.getString("sha256")?:error("Missing checksum")
        val bytes=map.getLong("bytes");require(bytes in 1L..(64L*1024*1024)){"Invalid export size"}
        val count=map.getInt("rows");require(count>0){"Empty export"}
        val asset=map.getAsset("archive")?:error("Missing archive")
        val temp=java.io.File.createTempFile("fitness-", ".zip",cacheDir)
        val enriched=java.io.File.createTempFile("resonance-", ".zip",cacheDir)
        val unified=java.io.File.createTempFile("nexus-", ".zip",cacheDir)
        val dated=java.io.File.createTempFile("nexus-dated-", ".zip",cacheDir)
        try{
            val response=Tasks.await(client.getFdForAsset(asset),60,TimeUnit.SECONDS)
            val digest=MessageDigest.getInstance("SHA-256");var received=0L
            val stream=response.inputStream?:error("Archive is not synced yet. Retry.")
            stream.use{input->temp.outputStream().use{output->val buffer=ByteArray(32768);while(true){val n=input.read(buffer);if(n<0)break;received+=n;require(received<=bytes){"Unexpected archive length"};digest.update(buffer,0,n);output.write(buffer,0,n)}}}
            check(received==bytes&&digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==expected){"Incomplete or corrupt transfer"}
            java.util.zip.ZipFile(temp).use{zip->
                listOf("metrics.csv","metadata.json","ANALYSIS.txt").forEach{check(zip.getEntry(it)!=null){"Invalid archive"}}
                val format=map.getString("archive_format")
                check(format=="csv_v2"||zip.getEntry("metrics.json")!=null){"Unrecognized watch archive format"}
            }
            update("Watch verified. Matching Spotify and anomaly history...")
            runCatching{AnomalySync.analyze(this,temp,map.getLong("created"))}.onFailure{AnomalySync.prefs(this).edit().putString("status","Manual anomaly analysis failed: "+it.message).apply()}
            ResonanceExport.enrich(this,temp,enriched,count,range==null)
            update("Reading phone nutrition, body composition and workout sources...")
            val report=UnifiedExport.compile(this,enriched,unified,map.getLong("created"),count,snapshot.transfer)
            val filtered=range?.let{update("Filtering all sources to "+it.label());DatedArchive.filter(unified,dated,it)}
            val selected=if(filtered!=null)dated else unified
            val manifest=java.util.zip.ZipFile(selected).use{z->
                val e=z.getEntry("unified-manifest.json")?:error("Missing final coverage manifest")
                org.json.JSONObject(z.getInputStream(e).bufferedReader().use{it.readText()})
            }
            val summary=ExportPresentation.summary(manifest)+(if(filtered!=null&&filtered.omitted>0)"\nUnknown-date rows/files excluded: "+filtered.omitted else "")
            val name="cataphract-unified-${Instant.now().toString().replace(':','-')}.zip"
            val values=ContentValues().apply{put(MediaStore.Downloads.DISPLAY_NAME,name);put(MediaStore.Downloads.MIME_TYPE,"application/zip");put(MediaStore.Downloads.RELATIVE_PATH,"Download/Cataphract");put(MediaStore.Downloads.IS_PENDING,1)}
            val uri=contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)?:error("Cannot create Downloads file")
            try{
                contentResolver.openOutputStream(uri)?.use{o->selected.inputStream().use{it.copyTo(o)}}?:error("Cannot write Downloads file")
                check(contentResolver.update(uri,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)==1){"Cannot publish download"}
                val savedBytes=contentResolver.openFileDescriptor(uri,"r")?.use{it.statSize}?:error("Cannot reopen saved archive")
                check(savedBytes<0 || savedBytes==selected.length()){"Saved archive length mismatch"}
                getPreferences(MODE_PRIVATE).edit().putString("latest",uri.toString()).putString("latest_summary",summary).putString("latest_summary_uri",uri.toString()).apply()
                return uri to ("Watch snapshot: "+Instant.ofEpochMilli(map.getLong("created"))+" ("+snapshot.transfer+")\n"+summary)
            }catch(e:Exception){contentResolver.delete(uri,null,null);throw e}
        }finally{temp.delete();enriched.delete();unified.delete();dated.delete()}
    }
    private fun readableArchive(uri:Uri):Boolean=runCatching{
        uri.scheme=="content" && contentResolver.openFileDescriptor(uri,"r")?.use{it.statSize!=0L}==true
    }.getOrDefault(false)
    private fun recoverLatest():Uri?{
        val remembered=latest?:getPreferences(MODE_PRIVATE).getString("latest",null)?.let(Uri::parse)
        if(remembered!=null&&readableArchive(remembered))return remembered
        return runCatching{
            val base=MediaStore.Downloads.EXTERNAL_CONTENT_URI
            contentResolver.query(base,arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.IS_PENDING} = 0",
                arrayOf("Download/Cataphract/","cataphract-unified-%.zip"),
                "${MediaStore.Downloads.DATE_ADDED} DESC")?.use{q->
                var found:Uri?=null
                while(q.moveToNext()){
                    val candidate=android.content.ContentUris.withAppendedId(base,q.getLong(0))
                    if(readableArchive(candidate)){found=candidate;break}
                }
                found
            }
        }.getOrNull()
    }
    private fun shareLatest(){
        if(busy){Toast.makeText(this,"Retrieval is still running. Wait for Archive saved.",Toast.LENGTH_LONG).show();return}
        val uri=recoverLatest()
        if(uri==null){
            latest=null
            val dialog=AlertDialog.Builder(this).setTitle("No completed unified ZIP")
                .setMessage("A unified archive must be saved before it can be shared. "+if(freshWatch.isChecked)"Fresh watch export is required by your current setting. You can retry with the watch connected or explicitly allow an older verified snapshot." else "Connect your watch and retrieve the data. A prior verified snapshot can be used if available.")
                .setPositiveButton("Retrieve now"){_,_->fetch()}
                .setNegativeButton("Cancel",null)
            if(freshWatch.isChecked)dialog.setNeutralButton("Allow older snapshot"){_,_->freshWatch.isChecked=false;fetch()}
            dialog.show()
            return
        }
        latest=uri
        getPreferences(MODE_PRIVATE).edit().putString("latest",uri.toString()).apply()
        runCatching{
            val send=Intent(Intent.ACTION_SEND).apply{
                type="application/zip";putExtra(Intent.EXTRA_STREAM,uri)
                clipData=android.content.ClipData.newRawUri("Cataphract unified archive",uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser=Intent.createChooser(send,"Share unified fitness archive").apply{
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,arrayOf(android.content.ComponentName(this@PhoneActivity,ExportShareActivity::class.java)))
            }
            startActivity(chooser)
        }.onFailure{
            val message="Unable to open Android share menu: "+(it.message?:it.javaClass.simpleName)+". Your ZIP remains in Downloads/Cataphract. You can attach it directly from ChatGPT."
            status.text=message
            AlertDialog.Builder(this).setTitle("Share unavailable").setMessage(message).setPositiveButton("OK",null).show()
        }
    }
}
class HealthPrivacyActivity:Activity(){
    override fun onCreate(b:Bundle?){super.onCreate(b)
        setContentView(ScrollView(this).apply{addView(TextView(this@HealthPrivacyActivity).apply{text="Cataphract reads nutrition and body composition automatically when the app opens, periodically in the background when allowed, and during a unified export. It keeps a private last-successful snapshot; revoked read permissions exclude that source from future exports. You can clear the local cache in the app. It filters records by source app, optionally includes separately labelled Google Health publisher data only when enabled, stores user-selected imports privately, and saves an archive locally to Downloads/Cataphract. Nothing is uploaded automatically. Sharing is your choice. You can revoke Health Connect permissions in Android settings and remove imported copies from Cataphract. Existing Spotify and watch data handling is unchanged.";textSize=18f;setPadding(32,32,32,32)})})
    }
}

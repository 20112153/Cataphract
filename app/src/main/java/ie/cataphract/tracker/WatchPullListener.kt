package ie.cataphract.tracker

import android.app.job.*
import android.content.ComponentName
import android.os.PersistableBundle
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import java.util.concurrent.TimeUnit

/** Requests come from the same signed application on the paired nearby phone. */
class WatchPullListener:WearableListenerService(){
    override fun onMessageReceived(event:MessageEvent){
        if(event.path!="/cataphract/export/request/v1"||event.data.size!=36)return
        val id=event.data.toString(Charsets.UTF_8)
        if(!id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))return
        try{
            val nearby=Tasks.await(Wearable.getNodeClient(this).connectedNodes,10,TimeUnit.SECONDS).any{it.id==event.sourceNodeId&&it.isNearby}
            if(!nearby)return
            val scheduler=getSystemService(JobScheduler::class.java)
            if(scheduler.getPendingJob(4260)!=null||WatchPullJob.running.get())return
            val prefs=getSharedPreferences("phone_pull",MODE_PRIVATE)
            val last=prefs.getLong("last",0L);val now=System.currentTimeMillis()
            if(now-last in 0..15000L)return
            val extras=PersistableBundle().apply{putString("request_id",id)}
            val result=scheduler.schedule(JobInfo.Builder(4260,ComponentName(this,WatchPullJob::class.java)).setExtras(extras).setOverrideDeadline(0).build())
            if(result==JobScheduler.RESULT_SUCCESS)prefs.edit().putLong("last",now).apply()
        }catch(e:Exception){Log.w("CataphractPull","Unable to queue paired export",e)}
    }
}
class WatchPullJob:JobService(){
    companion object{val running=java.util.concurrent.atomic.AtomicBoolean(false)}
    @Volatile private var generation=0
    override fun onStartJob(params:JobParameters):Boolean{
        val id=params.extras.getString("request_id")?:return false
        if(!running.compareAndSet(false,true))return false
        val ticket=++generation
        Thread{
            try{PhoneExport.queue(this,id)}
            catch(e:Exception){Log.w("CataphractPull","Requested export failed",e)}
            finally{running.set(false);if(ticket==generation)jobFinished(params,false)}
        }.start()
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{generation++;return false}
}

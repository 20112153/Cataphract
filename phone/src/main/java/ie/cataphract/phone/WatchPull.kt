package ie.cataphract.phone

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import java.util.UUID
import java.util.concurrent.TimeUnit

object WatchPull {
    data class Snapshot(val map:DataMap,val transfer:String)
    private fun latest(c:Context,node:String?=null,request:String?=null):DataMap?{
        val items=Tasks.await(Wearable.getDataClient(c).dataItems,10,TimeUnit.SECONDS)
        try{
            var best:DataMap?=null
            for(item in items)if(item.uri.path=="/cataphract/export/v1"&&(node==null||node==item.uri.host)){
                val m=DataMapItem.fromDataItem(item).dataMap
                if(request!=null&&m.getString("request_id")!=request)continue
                if(best==null||m.getLong("created")>best.getLong("created"))best=m
            };return best
        }finally{items.release()}
    }
    fun get(c:Context,requireFresh:Boolean,progress:(String)->Unit):Snapshot{
        var failure="Watch must be connected and have the latest tracker update for automatic retrieval."
        val node=runCatching{
            Tasks.await(Wearable.getCapabilityClient(c).getCapability("cataphract_watch_pull_v1",CapabilityClient.FILTER_REACHABLE),10,TimeUnit.SECONDS)
                .nodes.filter{it.isNearby}.singleOrNull()
        }.getOrNull()
        if(node!=null){
            try{
                val id=UUID.randomUUID().toString()
                progress("Requesting a fresh export from your watch...")
                Tasks.await(Wearable.getMessageClient(c).sendMessage(node.id,"/cataphract/export/request/v1",id.toByteArray(Charsets.UTF_8)),15,TimeUnit.SECONDS)
                val started=SystemClock.elapsedRealtime();val deadline=started+240000L
                while(SystemClock.elapsedRealtime()<deadline){
                    latest(c,node.id,id)?.let{return Snapshot(it,"fresh_requested")}
                    progress("Preparing and transferring fresh watch archive... "+((SystemClock.elapsedRealtime()-started)/1000)+"s");Thread.sleep(1500)
                }
                failure="Watch did not deliver the requested snapshot."
            }catch(e:Exception){failure="Fresh watch request failed: "+e.javaClass.simpleName}
        }
        if(requireFresh)error(failure+" Connect/update the watch or allow the last verified snapshot.")
        val cached=latest(c,node?.id)?:error(failure+" No prior watch export available. Send a fitness export from the watch first.")
        progress("Using last available watch snapshot (not a fresh transfer)...")
        return Snapshot(cached,"last_available_snapshot")
    }
}

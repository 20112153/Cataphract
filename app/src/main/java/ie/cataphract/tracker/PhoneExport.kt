package ie.cataphract.tracker

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import androidx.health.services.client.HealthServices
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import org.json.JSONObject

object PhoneExport {
    const val PATH="/cataphract/export/v1"
    @Synchronized fun clear(c:Context) {
        val node=Tasks.await(Wearable.getNodeClient(c).localNode,15,TimeUnit.SECONDS)
        Tasks.await(Wearable.getDataClient(c).deleteDataItems(android.net.Uri.parse("wear://${node.id}$PATH")),30,TimeUnit.SECONDS)
    }
    @Synchronized fun queue(c:Context,requestId:String?=null):String {
        val nodes=Tasks.await(Wearable.getNodeClient(c).connectedNodes,15,TimeUnit.SECONDS)
        require(nodes.any { it.isNearby }) { "Connect the paired Android phone over Bluetooth, then retry." }
        val dir=File(c.cacheDir,"phone-export"); dir.deleteRecursively(); check(dir.mkdirs())
        try {
            val p=Core.prefs(c)
            // Ask Health Services to deliver its buffered passive readings first. Delivery is asynchronous.
            val flush=if(p.getBoolean("health",false)) runCatching {
                HealthServices.getClient(c).passiveMonitoringClient.flushAsync().get(20,TimeUnit.SECONDS); true
            }.getOrDefault(false) else false
            val gymSync=runCatching{OpenGymImport.sync(c)}.getOrElse{it.message?:"OpenGym sync unavailable"}
            Core.snapshot(c,dir)
            val now=Instant.now()
            val meta=JSONObject().put("schema_version",1).put("app_version","1.2-rc9-compact-export").put("opengym_sync_status",gymSync)
                .put("fitness_intelligence",IntelligenceCache.exportSnapshot(c))
                .put("exported_at_utc",now.toString()).put("export_zone_id",ZoneId.systemDefault().id)
                .put("watch_model",Build.MODEL).put("android_api",Build.VERSION.SDK_INT)
                .put("logging_enabled",p.getBoolean("health",false)).put("logging_status",p.getString("healthStatus","Unknown"))
                .put("passive_flush_requested_successfully",flush).put("scope","All Cataphract records and latest imported OpenGym workout snapshot; no direct access to other private databases.")
            val out=File(dir,"cataphract.zip")
            val count=Archive.writeCompact(out,File(dir,"metrics.csv"),File(dir,"metrics-v2.csv"),meta.toString(2),File(dir,"opengym-workouts.json"))
            require(count>0){"No records yet. Start passive logging and wait for samples."}
            require(out.length()<=64L*1024*1024){"Export exceeds 64 MiB; use PC tools to retrieve raw logs."}
            val digest=Archive.sha256(out)
            ParcelFileDescriptor.open(out,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                val request=PutDataMapRequest.create(PATH)
                request.dataMap.putLong("created",now.toEpochMilli()); request.dataMap.putLong("bytes",out.length()); request.dataMap.putString("sha256",digest); request.dataMap.putInt("rows",count); request.dataMap.putString("archive_format","csv_v2")
                requestId?.let{request.dataMap.putString("request_id",it)}
                request.dataMap.putAsset("archive",Asset.createFromFd(fd))
                Tasks.await(Wearable.getDataClient(c).putDataItem(request.asPutDataRequest().setUrgent()),60,TimeUnit.SECONDS)
            }
            return "$count rows queued. Open Cataphract on your phone and tap Receive export. Queued does not mean delivered."
        } finally { dir.deleteRecursively() }
    }
}

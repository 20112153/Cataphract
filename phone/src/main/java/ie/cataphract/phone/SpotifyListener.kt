package ie.cataphract.phone

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

object SpotifyLog {
    const val PACKAGE = "com.spotify.music"
    private const val FILE = "spotify-playback-v1.jsonl"
    fun component(c: Context) = ComponentName(c, SpotifyListener::class.java)
    fun allowed(c: Context) = c.getSystemService(NotificationManager::class.java)
        .isNotificationListenerAccessGranted(component(c))
    fun rebind(c: Context) {
        if (allowed(c)) runCatching { NotificationListenerService.requestRebind(component(c)) }
    }
    fun status(c: Context): String {
        if (!allowed(c)) return "Spotify monitoring OFF - grant notification access."
        val last = c.getSharedPreferences("spotify_monitor", Context.MODE_PRIVATE)
        return "Notification access enabled. " + (last.getString("status", "Waiting for Android to connect listener.") ?: "") +
            (last.getLong("time", 0).takeIf { it > 0 }?.let { "\nLast observation: " + Instant.ofEpochMilli(it) } ?: "")
    }
    @Synchronized fun append(c: Context, event: JSONObject, status: String) {
        File(c.filesDir, FILE).appendText(event.toString() + "\n", Charsets.UTF_8)
        c.getSharedPreferences("spotify_monitor", Context.MODE_PRIVATE).edit()
            .putString("status", status).putLong("time", event.getLong("utc_ms")).apply()
    }
    @Synchronized fun snapshot(c: Context, target: File) {
        val src = File(c.filesDir, FILE)
        if (src.isFile) src.copyTo(target, overwrite = true) else target.writeText("")
    }
}

class SpotifyBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            SpotifyLog.rebind(context)
    }
}

class SpotifyListener : NotificationListenerService() {
    private val handler = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var connected = false
    private var epoch = UUID.randomUUID().toString()
    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = observe("metadata")
        override fun onPlaybackStateChanged(state: PlaybackState?) = observe("playback")
        override fun onSessionDestroyed() = refresh("session_destroyed")
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { refresh("sessions") }
    private val heartbeat = object : Runnable {
        override fun run() {
            if (connected) refresh("heartbeat")
        }
    }
    override fun onListenerConnected() {
        super.onListenerConnected()
        if (connected) return
        epoch = UUID.randomUUID().toString()
        connected = true
        manager = getSystemService(MediaSessionManager::class.java)
        try {
            manager?.addOnActiveSessionsChangedListener(sessions, SpotifyLog.component(this), handler)
            refresh("connected")
        } catch (_: SecurityException) { disconnect("access_lost") }
    }
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn?.packageName == SpotifyLog.PACKAGE && connected) refresh("spotify_notification")
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.packageName == SpotifyLog.PACKAGE && connected) refresh("spotify_notification_removed")
    }
    private fun refresh(reason: String) {
        if (!connected) return
        val available = try {
            manager?.getActiveSessions(SpotifyLog.component(this)).orEmpty().filter { it.packageName == SpotifyLog.PACKAGE }
        } catch (_: SecurityException) { disconnect("access_lost"); return }
        val next = available.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: available.firstOrNull()
        if (next?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = next
            controller?.registerCallback(callback, handler)
        }
        observe(reason)
    }
    private fun observe(reason: String) {
        if (!connected) return
        handler.removeCallbacks(heartbeat)
        val state = controller?.playbackState
        val metadata = controller?.metadata
        val elapsed = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val playing = state?.state == PlaybackState.STATE_PLAYING
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val id = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty()
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val speed = state?.playbackSpeed?.takeIf { it.isFinite() } ?: 0f
        val pos = state?.position?.takeIf { it >= 0 }?.let {
            val delta = if (playing && state.lastPositionUpdateTime > 0) (elapsed - state.lastPositionUpdateTime).coerceAtLeast(0) else 0L
            val p = (it + delta * speed.toDouble()).toLong().coerceAtLeast(0)
            if (duration > 0) p.coerceAtMost(duration) else p
        }
        val event = JSONObject().put("utc_ms", now).put("utc", Instant.ofEpochMilli(now).toString())
            .put("elapsed_ms", elapsed).put("epoch", epoch).put("reason", reason)
            .put("state", if (controller == null) "no_session" else if (playing) "playing" else "not_playing")
            .put("playback_state", state?.state ?: -1).put("track_id", id).put("title", title)
            .put("artist", artist).put("album", album).put("duration_ms", duration)
            .put("position_ms", pos ?: JSONObject.NULL).put("speed", speed.toDouble())
        val status = when {
            controller == null -> "Listener connected; no Spotify session."
            playing -> "Listening: " + title + " - " + artist
            else -> "Listener connected; Spotify not playing."
        }
        runCatching { SpotifyLog.append(this, event, status) }
        runCatching { SpotifyRemote.publish(this) }
        if (controller != null) handler.postDelayed(heartbeat, if(playing)30_000 else 60_000)
    }
    private fun disconnect(reason: String) {
        if (!connected) return
        connected = false
        handler.removeCallbacks(heartbeat)
        controller?.unregisterCallback(callback)
        controller = null
        runCatching { manager?.removeOnActiveSessionsChangedListener(sessions) }
        manager = null
        val now = System.currentTimeMillis()
        runCatching { SpotifyLog.append(this, JSONObject().put("utc_ms", now).put("utc", Instant.ofEpochMilli(now).toString())
            .put("elapsed_ms", SystemClock.elapsedRealtime()).put("epoch", epoch).put("state", "unknown").put("reason", reason),
            "Listener disconnected; waiting for Android to reconnect.") }
    }
    override fun onListenerDisconnected() {
        disconnect("disconnected")
        SpotifyLog.rebind(this)
        super.onListenerDisconnected()
    }
    override fun onDestroy() {
        disconnect("destroyed")
        super.onDestroy()
    }
}

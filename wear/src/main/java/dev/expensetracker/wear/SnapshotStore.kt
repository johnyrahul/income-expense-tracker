package dev.expensetracker.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.expensetracker.watchsync.WatchCodec
import dev.expensetracker.watchsync.WatchPaths
import dev.expensetracker.watchsync.WatchSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import java.io.File

/** The last snapshot from the phone, kept in a file on the watch. */
object SnapshotStore {
    private const val FILE = "snapshot.bin"
    private val _snapshot = MutableStateFlow<WatchSnapshot?>(null)
    val snapshot: StateFlow<WatchSnapshot?> = _snapshot.asStateFlow()
    private var loaded = false

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val f = File(context.filesDir, FILE)
        if (f.exists()) _snapshot.value = WatchCodec.decode(f.readBytes())
    }

    @Synchronized
    fun save(context: Context, data: ByteArray) {
        val decoded = WatchCodec.decode(data) ?: return
        val tmp = File(context.filesDir, "$FILE.tmp")
        tmp.writeBytes(data)
        tmp.renameTo(File(context.filesDir, FILE))
        loaded = true
        _snapshot.value = decoded
    }

    /** Asks a nearby phone for a fresh snapshot. False when no phone is directly connected. */
    suspend fun requestFresh(context: Context): Boolean = runCatching {
        val nodes = Wearable.getNodeClient(context).connectedNodes.await().filter { it.isNearby }
        val client = Wearable.getMessageClient(context)
        nodes.forEach { client.sendMessage(it.id, WatchPaths.REQUEST, ByteArray(0)).await() }
        nodes.isNotEmpty()
    }.getOrElse {
        Log.w("SnapshotStore", "Couldn't ask the phone: $it")
        false
    }
}

/** Saves each snapshot the phone sends, whether or not the app is open. */
class SnapshotListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WatchPaths.SNAPSHOT) SnapshotStore.save(this, event.data)
    }
}

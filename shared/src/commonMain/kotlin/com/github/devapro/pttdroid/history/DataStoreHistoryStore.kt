package com.github.devapro.pttdroid.history

import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.domain.UtcClock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * [HistoryStore] over a preferences DataStore (the index) plus [HistoryFileStorage] (the audio).
 *
 * The index is one JSON list under a single key rather than a key per record: the whole list is
 * read on every screen entry and rewritten whole on every add/delete, which is exactly what
 * `SettingsRepository.save` already does for settings, and it keeps the FIFO trim — which has
 * to see *all* records to know what it is evicting — a single transaction instead of a scan.
 *
 * Takes the `DataStore<Preferences>` directly (a second, history-named store, bound by the
 * platform DI modules) for the same reason `SettingsRepository` does: to keep DataStore and
 * therefore any platform context out of everything that consumes this class.
 */
class DataStoreHistoryStore(
    private val dataStore: DataStore<Preferences>,
    private val fileStorage: HistoryFileStorage,
    private val clock: UtcClock,
    private val retentionLimit: suspend () -> Int = { MAX_RECORDS },
) : HistoryStore {

    private val mutation = Mutex()

    override val records: Flow<List<VoiceRecord>> = dataStore.data.map { prefs ->
        readRecords(prefs)
    }

    override val lastViewedAt: Flow<Long> = dataStore.data.map { prefs ->
        prefs[KEY_LAST_VIEWED] ?: 0L
    }

    override suspend fun addRecord(record: VoiceRecord, wav: ByteArray): Boolean = mutation.withLock {
        val current = records.first()
        val previous = current.firstOrNull { it.id == record.id }
        // A delayed live-capture write must not overwrite an already accepted full message.
        if(record.liveDeliveryId!=null && previous?.delivery?.messageId==record.liveDeliveryId) {
            // Multi-RX may finish draining just after the canonical upload arrives. Only a
            // byte-exact and playback-verified live copy can suppress a still-unheard canonical record.
            if(record.livePlaybackVerified && !record.unheard && previous.unheard && previous.tenantId==record.tenantId &&
                previous.channel==record.channel && fileStorage.read(previous.fileName)?.contentEquals(wav)==true) {
                edit { prefs -> writeRecords(prefs,readRecords(prefs).map {
                    if(it.id==previous.id && it.unheard && it.delivery?.messageId==record.liveDeliveryId)
                        it.copy(unheard=false,delivery=it.delivery.copy(livePlaybackUnverified=false)) else it
                }) }
            }
            return@withLock true
        }
        var replacement=record
        // Match only the same relay message AND original tenant/channel. A partial or muted
        // live capture is replaced and remains eligible for replay. Only byte-exact live audio with a completed native playback checkpoint
        // suppresses automatic replay and permits a listening receipt.
        if(record.delivery?.direction=="IN" && record.delivery.kind=="GROUP" && previous?.liveDeliveryId==record.delivery.messageId &&
            previous.tenantId==record.tenantId && previous.channel==record.channel) {
            val oldWav=fileStorage.read(previous.fileName)
            if(previous.livePlaybackVerified && !previous.unheard && oldWav?.contentEquals(wav)==true)
                replacement=record.copy(unheard=false,delivery=record.delivery.copy(livePlaybackUnverified=false),receivedAtMs=previous.receivedAtMs ?: previous.endedAtMs)
        }
        // Reliable retries must not reset listened state, duplicate index rows or overwrite
        // a different message with the same ID. Restore a missing file only for a matching record.
        if (previous?.delivery != null && record.delivery != null) {
            if (previous.delivery.copy(listenedConfirmed=false,livePlaybackUnverified=false,otherClassListened=false) != record.delivery.copy(listenedConfirmed=false,livePlaybackUnverified=false,otherClassListened=false) || previous.fileName != record.fileName) return@withLock false
            val stored = fileStorage.read(previous.fileName)
            return@withLock if (stored != null) stored.contentEquals(wav) else fileStorage.write(previous.fileName,wav)
        }
        val candidates = (listOf(replacement) + current.filterNot { it.id == record.id })
        // Keep unheard reliable messages; refuse new insertion if there is no safe eviction.
        val protected = candidates.filter { it.unheard && it.delivery?.direction == "IN" }.map { it.id }.toSet()
        val limit=retentionLimit().coerceIn(50,2000)
        // Reducing the preference never deletes protected unheard records. Refuse an
        // insertion if it cannot be retained rather than claiming successful persistence.
        if (protected.size > limit) return@withLock false
        val keptIds = protected + candidates.filterNot { it.id in protected }.take(limit-protected.size).map { it.id }
        if (record.id !in keptIds) return@withLock false
        val kept = candidates.filter { it.id in keptIds }
        if (!fileStorage.write(replacement.fileName,wav)) return@withLock false
        edit { prefs ->
            // Concurrent markListened must not resurrect the unread flag of an existing row.
            val latest = readRecords(prefs).associateBy { it.id }
            writeRecords(prefs,kept.map { if(it.id==record.id) it else latest[it.id] ?: it })
        }
        current.filter { it.id !in keptIds || (it.id==replacement.id && it.fileName!=replacement.fileName) }.forEach { fileStorage.delete(it.fileName) }
        true
    }

    override suspend fun deleteRecord(id: String) = mutation.withLock {
        var fileName: String? = null
        edit { prefs ->
            val current = readRecords(prefs)
            fileName = current.firstOrNull { it.id == id }?.fileName
            val kept = current.filterNot { it.id == id }
            writeRecords(prefs, kept)
        }
        fileName?.let { fileStorage.delete(it) }
        Unit
    }

    override suspend fun deleteEndedAfter(cutoffMs: Long): List<VoiceRecord> = mutation.withLock {
        var removed: List<VoiceRecord> = emptyList()
        edit { prefs ->
            val current = readRecords(prefs)
            removed = current.filter { it.delivery == null && it.liveDeliveryId == null && !it.unheard && it.endedAtMs >= cutoffMs }
            val kept = current.filter { it.delivery != null || it.liveDeliveryId != null || it.unheard || it.endedAtMs < cutoffMs }
            writeRecords(prefs, kept)
        }
        removed.forEach { fileStorage.delete(it.fileName) }
        removed
    }

    override suspend fun markAllSeen(nowMs: Long) = edit { prefs ->
        // Monotonic: a clock that jumped backwards must not resurrect records as unread.
        if (nowMs > (prefs[KEY_LAST_VIEWED] ?: 0L)) prefs[KEY_LAST_VIEWED] = nowMs
    }

    override suspend fun markListened(id: String) = edit { prefs ->
        writeRecords(prefs,readRecords(prefs).map { record ->
            if(record.id==id) record.copy(unheard=false,delivery=record.delivery?.copy(livePlaybackUnverified=false)) else record
        })
    }

    override suspend fun markDeliveryListenedConfirmed(id: String) = edit { prefs ->
        writeRecords(prefs,readRecords(prefs).map { record ->
            if(record.id==id && !record.unheard && record.delivery?.direction=="IN")
                record.copy(delivery=record.delivery.copy(listenedConfirmed=true)) else record
        })
    }

    override suspend fun updateDeliveryReceipt(id:String,receipt:VoiceDeliveryReceipt) = edit { prefs ->
        val current=readRecords(prefs)
        if(current.any { it.id==id && it.delivery?.direction=="OUT" && it.receipt!=receipt })
            writeRecords(prefs,current.map { if(it.id==id && it.delivery?.direction=="OUT") it.copy(receipt=receipt) else it })
    }

    override suspend fun wavOf(record: VoiceRecord): ByteArray? = fileStorage.read(record.fileName)

    override suspend fun pruneOrphans() = mutation.withLock {
        val referenced = records.first().mapTo(mutableSetOf()) { it.fileName }
        fileStorage.list()
            .filterNot { it in referenced }
            .forEach { fileStorage.delete(it) }
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        dataStore.edit(block)
    }

    // Keep the index compatible with v2.0; unread DND state is separate metadata.
    private fun readRecords(prefs: Preferences): List<VoiceRecord> {
        val unheard = prefs[KEY_UNHEARD].orEmpty()
        return prefs[KEY_INDEX]?.let { decode(it) }.orEmpty().map { it.copy(unheard = it.id in unheard) }
    }

    private fun writeRecords(prefs: MutablePreferences, records: List<VoiceRecord>) {
        if (records.isEmpty()) prefs.remove(KEY_INDEX)
        else prefs[KEY_INDEX] = Json.encodeToString(records.map { it.copy(unheard = false) })
        prefs[KEY_UNHEARD] = records.filter { it.unheard }.map { it.id }.toSet()
    }

    private fun decode(text: String): List<VoiceRecord>? = try {
        Json.decodeFromString<List<VoiceRecord>>(text)
    } catch (e: Exception) {
        // A corrupt index must not wedge the store: read it as empty, and the next successful
        // add overwrites it. Orphaned WAV files on disk go with it — nothing lists them any more.
        PttLog.e { "History index unreadable; starting over: ${e.message}" }
        null
    }

    companion object {
        /** Retention cap: the newest N records, older ones dropped file and index together. */
        const val MAX_RECORDS = 500

        private val KEY_INDEX = stringPreferencesKey("history_index")
        private val KEY_UNHEARD = stringSetPreferencesKey("history_unheard_dnd")
        private val KEY_LAST_VIEWED = longPreferencesKey("history_last_viewed")
    }
}

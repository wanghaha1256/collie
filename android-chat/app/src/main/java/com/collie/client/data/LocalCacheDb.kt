package com.collie.client.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class CachedSnapshot(
    val entries: List<ChatEntry> = emptyList(),
    val pending: List<PendingItem> = emptyList(),
    val pinned: List<PinnedItem> = emptyList(),
    val workers: List<WorkerItem> = emptyList(),
    val agents: List<AgentPaneItem> = emptyList(),
    val machines: List<MachineItem> = emptyList(),
    val threads: List<MobileThreadItem> = emptyList(),
    val router: RouterView = RouterView(),
    val relay: RelayStatusView? = null,
    val lastReadEntryId: String = "",
    val latestSeq: Long = 0L,
    val outbox: List<OutboxItem> = emptyList()
)

class LocalCacheDb(context: Context, private val json: Json) :
    SQLiteOpenHelper(context, "collie_plus_cache.db", null, 1) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS cached_entries (
                id TEXT PRIMARY KEY,
                seq INTEGER NOT NULL,
                thread TEXT NOT NULL,
                json TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_entries_thread_seq ON cached_entries(thread, seq)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS cached_meta (
                k TEXT PRIMARY KEY,
                v TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS outbox_queue (
                client_msg_id TEXT PRIMARY KEY,
                created_at INTEGER NOT NULL,
                json TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun loadRecentSessions(): RecentSessionsCache {
        readableDatabase.rawQuery("SELECT v FROM cached_meta WHERE k = ?", arrayOf("recent_sessions")).use { c ->
            return if (c.moveToFirst()) decodeOr(c.getString(0), RecentSessionsCache()) else RecentSessionsCache()
        }
    }

    fun saveRecentSessions(cache: RecentSessionsCache) {
        putMeta(writableDatabase, "recent_sessions", json.encodeToString(cache))
    }

    fun loadInitialSnapshot(thread: String = "chat:main"): CachedSnapshot {
        val db = readableDatabase
        val entries = queryEntries(db, thread)
        val meta = mutableMapOf<String, String>()
        db.rawQuery("SELECT k, v FROM cached_meta", null).use { c ->
            while (c.moveToNext()) {
                meta[c.getString(0)] = c.getString(1)
            }
        }
        val outbox = loadOutbox(db)
        return CachedSnapshot(
            entries = entries,
            pending = decodeOr(meta["pending"], emptyList()),
            pinned = decodeOr(meta["pinned"], emptyList()),
            workers = decodeOr(meta["workers"], emptyList()),
            agents = decodeOr(meta["agents"], emptyList()),
            machines = decodeOr(meta["machines"], emptyList()),
            threads = decodeOr(meta["threads"], emptyList()),
            router = decodeOr(meta["router"], RouterView()),
            relay = meta["relay"]?.let { runCatching { json.decodeFromString<RelayStatusView>(it) }.getOrNull() },
            lastReadEntryId = meta["last_read_entry_id"].orEmpty(),
            latestSeq = meta["latest_seq"]?.toLongOrNull() ?: entries.maxOfOrNull { it.seqNum } ?: 0L,
            outbox = outbox
        )
    }

    fun queryEntriesForThread(thread: String): List<ChatEntry> {
        return queryEntries(readableDatabase, thread)
    }

    private fun queryEntries(db: SQLiteDatabase, thread: String): List<ChatEntry> {
        val list = mutableListOf<ChatEntry>()
        db.rawQuery(
            // Include the entire loaded history. Limiting ascending rows freezes the
            // timeline once 600 older entries exist; limiting the newest rows would
            // discard history just fetched by loadEarlierMessages().
            "SELECT json FROM cached_entries WHERE thread = ? ORDER BY seq ASC",
            arrayOf(thread.ifBlank { "chat:main" })
        ).use { c ->
            while (c.moveToNext()) {
                val raw = c.getString(0)
                runCatching { json.decodeFromString<ChatEntry>(raw) }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    fun saveSuperSnapshot(
        sv: SuperView,
        ps: PaneState? = null,
        threads: List<MobileThreadItem>? = null
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            var maxSeq = getMetaLong(db, "latest_seq")
            for (e in sv.entries) {
                if (e.id.isBlank()) continue
                val normThread = e.thread.ifBlank { "chat:main" }
                val seq = e.seqNum
                if (seq > maxSeq) maxSeq = seq
                val cv = ContentValues().apply {
                    put("id", e.id)
                    put("seq", seq)
                    put("thread", normThread)
                    put("json", json.encodeToString(e.copy(thread = normThread)))
                }
                db.insertWithOnConflict("cached_entries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            putMeta(db, "pending", json.encodeToString(sv.pending))
            putMeta(db, "pinned", json.encodeToString(sv.pinned))
            putMeta(db, "workers", json.encodeToString(sv.workers))
            putMeta(db, "router", json.encodeToString(sv.router))
            putMeta(db, "last_read_entry_id", sv.lastReadEntryId)
            putMeta(db, "latest_seq", maxSeq.toString())
            if (sv.relay != null) {
                putMeta(db, "relay", json.encodeToString(sv.relay))
            }
            if (ps != null) {
                putMeta(db, "agents", json.encodeToString(ps.agents))
                putMeta(db, "machines", json.encodeToString(ps.machines))
            }
            if (threads != null) {
                putMeta(db, "threads", json.encodeToString(threads))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun applyDeltaSync(sync: MobileSyncResponse) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val normThread = sync.thread.ifBlank { "chat:main" }
            for (e in sync.entries) {
                if (e.id.isBlank()) continue
                val cv = ContentValues().apply {
                    put("id", e.id)
                    put("seq", e.seqNum)
                    put("thread", e.thread.ifBlank { normThread })
                    put("json", json.encodeToString(e.copy(thread = e.thread.ifBlank { normThread })))
                }
                db.insertWithOnConflict("cached_entries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            // Patch resolved option picks & claps on already-cached entries
            if (sync.resolvedPicks.isNotEmpty() || sync.claps.isNotEmpty()) {
                val idsToPatch = (sync.resolvedPicks.keys + sync.claps.keys).distinct()
                for (id in idsToPatch) {
                    db.rawQuery("SELECT json FROM cached_entries WHERE id = ?", arrayOf(id)).use { c ->
                        if (c.moveToFirst()) {
                            val existing = runCatching { json.decodeFromString<ChatEntry>(c.getString(0)) }.getOrNull()
                            if (existing != null) {
                                val updated = existing.copy(
                                    pick = sync.resolvedPicks[id] ?: existing.pick,
                                    claps = sync.claps[id] ?: existing.claps
                                )
                                val cv = ContentValues().apply {
                                    put("json", json.encodeToString(updated))
                                }
                                db.update("cached_entries", cv, "id = ?", arrayOf(id))
                            }
                        }
                    }
                }
            }

            putMeta(db, "pending", json.encodeToString(sync.pending))
            putMeta(db, "pinned", json.encodeToString(sync.pinned))
            putMeta(db, "workers", json.encodeToString(sync.workers))
            putMeta(db, "router", json.encodeToString(sync.router))
            putMeta(db, "machines", json.encodeToString(sync.machines))
            putMeta(db, "agents", json.encodeToString(sync.agents))
            putMeta(db, "last_read_entry_id", sync.lastReadEntryId)
            if (sync.latestN > 0) {
                putMeta(db, "latest_seq", sync.latestN.toString())
            }
            if (sync.relay != null) {
                putMeta(db, "relay", json.encodeToString(sync.relay))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun saveEntriesBatch(thread: String, entries: List<ChatEntry>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val normThread = thread.ifBlank { "chat:main" }
            for (e in entries) {
                if (e.id.isBlank()) continue
                val cv = ContentValues().apply {
                    put("id", e.id)
                    put("seq", e.seqNum)
                    put("thread", e.thread.ifBlank { normThread })
                    put("json", json.encodeToString(e.copy(thread = e.thread.ifBlank { normThread })))
                }
                db.insertWithOnConflict("cached_entries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun updateSingleEntry(entry: ChatEntry) {
        val db = writableDatabase
        val normThread = entry.thread.ifBlank { "chat:main" }
        val cv = ContentValues().apply {
            put("id", entry.id)
            put("seq", entry.seqNum)
            put("thread", normThread)
            put("json", json.encodeToString(entry.copy(thread = normThread)))
        }
        db.insertWithOnConflict("cached_entries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun upsertOutbox(item: OutboxItem) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("client_msg_id", item.clientMsgId)
            put("created_at", item.createdAtMs)
            put("json", json.encodeToString(item))
        }
        db.insertWithOnConflict("outbox_queue", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun removeOutbox(clientMsgId: String) {
        writableDatabase.delete("outbox_queue", "client_msg_id = ?", arrayOf(clientMsgId))
    }

    fun listOutbox(): List<OutboxItem> = loadOutbox(readableDatabase)

    private fun loadOutbox(db: SQLiteDatabase): List<OutboxItem> {
        val list = mutableListOf<OutboxItem>()
        db.rawQuery("SELECT json FROM outbox_queue ORDER BY created_at ASC", null).use { c ->
            while (c.moveToNext()) {
                runCatching { json.decodeFromString<OutboxItem>(c.getString(0)) }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    fun clearAll() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("cached_entries", null, null)
            db.delete("cached_meta", null, null)
            db.delete("outbox_queue", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun putMeta(db: SQLiteDatabase, k: String, v: String) {
        val cv = ContentValues().apply {
            put("k", k)
            put("v", v)
        }
        db.insertWithOnConflict("cached_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun getMetaLong(db: SQLiteDatabase, k: String): Long {
        db.rawQuery("SELECT v FROM cached_meta WHERE k = ?", arrayOf(k)).use { c ->
            if (c.moveToFirst()) return c.getString(0).toLongOrNull() ?: 0L
        }
        return 0L
    }

    private inline fun <reified T> decodeOr(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { json.decodeFromString<T>(raw) }.getOrDefault(fallback)
    }
}

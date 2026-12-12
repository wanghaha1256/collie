package com.collie.client

import androidx.test.core.app.ApplicationProvider
import com.collie.client.data.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MobileMessageCacheTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false; isLenient = true }

    @Test fun latestMessageRemainsVisibleAfterCacheExceeds600Entries() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("collie_plus_cache.db")
        val db = LocalCacheDb(ctx, json)
        try {
            db.saveSuperSnapshot(SuperView(entries = (1..600).map { ChatEntry(id="e$it", text="历史 $it") }))
            db.saveSuperSnapshot(SuperView(entries = listOf(ChatEntry(id="e601", text="最新回复 601"))))
            val shown = db.queryEntriesForThread("chat:main")
            assertEquals("Latest entry in DB must be returned to main-chat UI", "e601", shown.last().id)
            assertEquals(601, shown.size)
            assertEquals("e1", shown.first().id)
            assertEquals(601L, db.loadInitialSnapshot().latestSeq)
        } finally { db.close() }
    }

    @Test fun loadingOlderHistoryAndLaterDeltaKeepBothEndsAndThreadIsolation() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("collie_plus_cache.db")
        val db = LocalCacheDb(ctx, json)
        try {
            db.saveSuperSnapshot(SuperView(entries = (201..1000).map { ChatEntry(id="e$it", text="历史 $it") }))
            db.saveEntriesBatch("chat:main", (1..200).map { ChatEntry(id="e$it", text="更早 $it") })
            db.applyDeltaSync(MobileSyncResponse(latestN=1001, entries=listOf(ChatEntry(id="e1001", text="新增回复"))))
            // Replayed snapshots must replace rather than duplicate old entries.
            db.saveSuperSnapshot(SuperView(entries=listOf(ChatEntry(id="e1001", text="更新回复"))))
            db.saveEntriesBatch("chat:other", listOf(ChatEntry(id="e1002",thread="chat:other",text="别的话题")))
            val shown=db.queryEntriesForThread("chat:main")
            assertEquals((1..1001).map { "e$it" }, shown.map { it.id })
            assertEquals("更新回复", shown.last().text)
            assertEquals(listOf("e1002"), db.queryEntriesForThread("chat:other").map { it.id })
            assertEquals(1001L,db.loadInitialSnapshot().latestSeq)
        } finally { db.close() }
    }
}

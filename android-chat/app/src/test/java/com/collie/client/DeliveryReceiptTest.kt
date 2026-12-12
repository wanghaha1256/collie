package com.collie.client

import com.collie.client.data.ChatEntry
import com.collie.client.data.DeliveryReceipt
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class DeliveryReceiptTest {
    @Test fun oldAndNewWire() {
        val json = Json { ignoreUnknownKeys = true }
        assertNull(json.decodeFromString<ChatEntry>("""{"id":"e1"}""").receipt)
        val msg = json.decodeFromString<ChatEntry>("""{"id":"e2","receipt":{"state":"sending","trigger_id":"t1"}}""")
        assertEquals("处理中 · 正在投递", msg.receipt?.label())
        assertNull(DeliveryReceipt("future").label())
    }

    @Test fun deliveryAloneDoesNotCompleteWork() {
        for (state in listOf("queued","sending","in_session","delivered")) {
            assertFalse(DeliveryReceipt(state).label()!!.contains("完成"))
        }
        assertTrue(DeliveryReceipt("failed","会话已退出").label()!!.contains("会话已退出"))
        assertTrue(DeliveryReceipt("unknown").problem)
    }
}

package com.collie.client

import com.collie.client.data.ChatEntry
import com.collie.client.data.ServerPrefs
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerPrefsTest {
    @Test
    fun parseCliPairingSnippet() {
        val raw = "collie node --hub https://relay.example --code AB23CD45"
        val parsed = ServerPrefs.parsePairingInput(raw)
        assertEquals("https://relay.example", parsed.baseUrl)
        assertEquals("AB23CD45", parsed.pairCode)
    }

    @Test
    fun entrySeqNumExtraction() {
        val e = ChatEntry(id = "e1042", text = "done")
        assertEquals(1042L, e.seqNum)
    }
}

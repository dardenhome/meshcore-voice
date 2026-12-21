package com.meshcore.voice

import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.ContactTable
import com.meshcore.voice.gmail.ReplyAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContactTableTest {
    private val addr = ReplyAddress.parse("15550001111.15552223333.AbCdEf1234@txt.voice.google.com")!!

    @Test fun `names are stored and matched in lowercase`() {
        val t = ContactTable()
        t.put(Contact("Mom", "15552223333", addr))
        assertEquals(listOf("mom"), t.names())
        assertEquals("mom", t.get("MOM")?.name)
    }

    @Test fun `reserved and malformed names are refused`() {
        val t = ContactTable()
        for (bad in listOf("help", "Status", "inbox", "test", "a b", "x!", "")) {
            assertFailsWith<IllegalArgumentException>(bad) { t.put(Contact(bad, "15552223333", addr)) }
        }
        assertEquals(0, t.size)
    }

    @Test fun `delete removes the row and reports it`() {
        val changes = mutableListOf<Int>()
        val t = ContactTable(listOf(Contact("mom", "15552223333", addr)), onChange = { changes += it.size })
        assertTrue(t.remove("Mom"))
        assertFalse(t.remove("mom"))
        assertNull(t.get("mom"))
        assertEquals(listOf(0), changes)
    }

    @Test fun `lookup by phone ignores formatting`() {
        val t = ContactTable(listOf(Contact("mom", "+1 (555) 222-3333", addr)))
        assertEquals("mom", t.byPhone("15552223333")?.name)
        assertNull(t.byPhone("15559990000"))
    }
}

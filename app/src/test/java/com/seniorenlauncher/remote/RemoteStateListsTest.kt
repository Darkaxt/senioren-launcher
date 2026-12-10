package com.seniorenlauncher.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The maintenance lists inside the state, and the photo frame, as PROTOCOL.md names them. */
class RemoteStateListsTest {

    private fun lists(bookSize: Int = 1, alarmLabel: String = "Pastillas") = RemoteMessages.Lists(
        contacts = listOf(
            RemoteMessages.Contact(1, "Ana", "+34600000001", sos = true, command = true, order = 0, photo = "0a1b2c3d"),
            RemoteMessages.Contact(2, "Pedro", "+34600000002", sos = false, command = false, order = 1, photo = null),
        ),
        book = List(bookSize) { RemoteMessages.BookEntry("Vecino número $it con nombre largo", "+3460000${1000 + it}") },
        blocked = listOf("+34600000088"),
        alarms = listOf(RemoteMessages.Alarm(4, 8, 30, alarmLabel, on = true)),
    )

    @Test
    fun `the lists carry the agreed field names`() {
        val json = JSONObject(RemoteMessages.state(at = "2026-12-10T10:00:00Z", battery = 50, lists = lists()))
        assertEquals("state", json.getString("t"))
        assertEquals(50, json.getInt("battery"))
        val first = json.getJSONArray("contacts").getJSONObject(0)
        assertEquals(1, first.getLong("id"))
        assertEquals("Ana", first.getString("n"))
        assertEquals("+34600000001", first.getString("p"))
        assertTrue(first.getBoolean("sos"))
        assertTrue(first.getBoolean("cmd"))
        assertEquals(0, first.getInt("o"))
        assertEquals("0a1b2c3d", first.getString("ph"))
        assertFalse(json.getJSONArray("contacts").getJSONObject(1).has("ph"))
        assertEquals("+34600000088", json.getJSONArray("blocked").getString(0))
        val alarm = json.getJSONArray("alarms").getJSONObject(0)
        assertEquals(8, alarm.getInt("h"))
        assertEquals(30, alarm.getInt("m"))
        assertEquals("Pastillas", alarm.getString("l"))
        assertTrue(alarm.getBoolean("on"))
        assertEquals(1, json.getJSONArray("book").length())
    }

    @Test
    fun `without lists the state has none of the list keys`() {
        val json = JSONObject(RemoteMessages.state(at = "2026-12-10T10:00:00Z"))
        assertFalse(json.has("contacts"))
        assertFalse(json.has("book"))
    }

    @Test
    fun `a state that would not fit a frame drops the address book first`() {
        // Full lists of long accented names (two bytes a letter) are more than one frame.
        val long = "ñ".repeat(40)
        val full = lists(bookSize = 30).copy(
            contacts = List(30) { RemoteMessages.Contact(it.toLong(), long, "+3460000${1000 + it}", true, true, it, "0a1b2c3d") },
            book = List(30) { RemoteMessages.BookEntry(long, "+346001${10000 + it}") },
        )
        val text = RemoteMessages.state(at = "2026-12-10T10:00:00Z", lists = full)
        assertTrue(text.toByteArray().size <= RemoteMessages.STATE_LIMIT)
        val json = JSONObject(text)
        assertEquals(30, json.getJSONArray("contacts").length())
        assertFalse(json.has("book"))
        assertEquals(1, json.getJSONArray("alarms").length())
    }

    @Test
    fun `lists are capped so one runaway list cannot sink the state`() {
        val many = lists().copy(blocked = List(50) { "+346002${10000 + it}" })
        val json = JSONObject(RemoteMessages.state(at = "2026-12-10T10:00:00Z", lists = many))
        assertEquals(20, json.getJSONArray("blocked").length())
    }

    @Test
    fun `a photo frame carries id, contact, jpeg and sender`() {
        val message = RemoteMessages.parse("""{"t":"photo","id":"p1","contact":7,"jpeg":"/9j/AAAA","from":"Ana"}""")
        message as RemoteMessages.Incoming.Photo
        assertEquals("p1", message.id)
        assertEquals(7L, message.contact)
        assertEquals("/9j/AAAA", message.jpeg)
        assertEquals("Ana", message.from)
    }
}

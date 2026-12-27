package com.seniorenlauncher.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire format, which three codebases have to agree on: this launcher, the caregivers' app and
 * the relay. A disagreement about a field name here is a bug that only shows up on a phone in
 * another country, so the names are pinned rather than trusted.
 */
class RemoteMessagesTest {

    @Test
    fun `hello carries the name and how much is waiting`() {
        val message = RemoteMessages.parse("""{"t":"hello","name":"telefono","pending":3}""")
        assertTrue(message is RemoteMessages.Incoming.Hello)
        message as RemoteMessages.Incoming.Hello
        assertEquals("telefono", message.name)
        assertEquals(3, message.pending)
    }

    @Test
    fun `hello without a count means nothing is waiting`() {
        val message = RemoteMessages.parse("""{"t":"hello","name":"telefono"}""")
        assertEquals(0, (message as RemoteMessages.Incoming.Hello).pending)
    }

    @Test
    fun `a command carries its id, its text and who sent it`() {
        val message = RemoteMessages.parse("""{"t":"cmd","id":"c7","text":"#WAAR","from":"Luís Alberto"}""")
        message as RemoteMessages.Incoming.Command
        assertEquals("c7", message.id)
        assertEquals("#WAAR", message.text)
        assertEquals("Luís Alberto", message.from)
    }

    @Test
    fun `drained and error are their own things`() {
        assertTrue(RemoteMessages.parse("""{"t":"drained"}""") is RemoteMessages.Incoming.Drained)
        val error = RemoteMessages.parse("""{"t":"error","code":"too_big","msg":"8192"}""")
        error as RemoteMessages.Incoming.Error
        assertEquals("too_big", error.code)
        assertEquals("8192", error.message)
    }

    @Test
    fun `anything we do not know becomes unknown rather than an exception`() {
        // The relay is allowed to grow a message type without this phone being reinstalled. A
        // frame it has never seen must cost it nothing: it is one line in the log and the visit
        // carries on.
        val later = RemoteMessages.parse("""{"t":"whatever_comes_next"}""")
        assertEquals("whatever_comes_next", (later as RemoteMessages.Incoming.Unknown).type)
        val rubbish = RemoteMessages.parse("not json at all")
        assertEquals("unparseable", (rubbish as RemoteMessages.Incoming.Unknown).type)
    }

    @Test
    fun `a reply names the command it answers`() {
        val json = JSONObject(RemoteMessages.reply("c7", "Battery 40%"))
        assertEquals("reply", json.getString("t"))
        assertEquals("c7", json.getString("id"))
        assertEquals("Battery 40%", json.getString("text"))
    }

    @Test
    fun `the ping is the smallest frame there is`() {
        assertEquals("ping", JSONObject(RemoteMessages.ping()).getString("t"))
    }

    @Test
    fun `the goodbye carries nothing but its type`() {
        val json = JSONObject(RemoteMessages.bye())
        assertEquals("bye", json.getString("t"))
        assertEquals(1, json.length())
    }

    @Test
    fun `state sends only what the phone actually knows`() {
        // The point of the test: a phone with no location permission, no fix or no SIM must still
        // be able to say it is alive and at 12%. A missing field is a missing field, never a zero
        // or a null island off the coast of Africa.
        val json = JSONObject(RemoteMessages.state(at = "2026-12-09T15:04:05Z", battery = 12))
        assertEquals("state", json.getString("t"))
        assertEquals("2026-12-09T15:04:05Z", json.getString("at"))
        assertEquals(12, json.getInt("battery"))
        assertFalse(json.has("lat"))
        assertFalse(json.has("lon"))
        assertFalse(json.has("silent"))
        assertFalse(json.has("dnd"))
        assertFalse(json.has("fall"))
    }

    @Test
    fun `a full state keeps every field under its agreed name`() {
        val json = JSONObject(
            RemoteMessages.state(
                at = "2026-12-09T15:04:05Z",
                battery = 40,
                charging = true,
                ringer = 0,
                silent = true,
                dnd = "priority",
                latitude = 40.4168,
                longitude = -3.7038,
                accuracy = 25,
                fixAgeSeconds = 90,
                fall = true,
                fallSeconds = 30,
                quietRadius = 150,
                quiet = false,
            )
        )
        assertEquals(40, json.getInt("battery"))
        assertTrue(json.getBoolean("charging"))
        assertEquals(0, json.getInt("ringer"))
        assertTrue(json.getBoolean("silent"))
        assertEquals("priority", json.getString("dnd"))
        assertEquals(40.4168, json.getDouble("lat"), 0.00001)
        assertEquals(-3.7038, json.getDouble("lon"), 0.00001)
        assertEquals(25, json.getInt("acc"))
        assertEquals(90, json.getLong("fix_age"))
        assertTrue(json.getBoolean("fall"))
        assertEquals(30, json.getInt("fall_s"))
        assertEquals(150, json.getInt("quiet_r"))
        assertFalse(json.getBoolean("quiet"))
    }

    @Test
    fun `no church circle is an absent radius, not a radius of nothing`() {
        // A son reading a circle of 0 m would think one was set and broken. Absent is the answer.
        val json = JSONObject(RemoteMessages.state(at = "2026-12-09T15:04:05Z", fall = false))
        assertFalse(json.getBoolean("fall"))
        assertFalse(json.has("quiet_r"))
        assertFalse(json.has("quiet"))
        assertFalse(json.has("fall_s"))
    }

    @Test
    fun `a silenced phone at zero is not the same as a phone that did not say`() {
        // She silences the phone by touching it everywhere, which is the thing the owner actually
        // wants to see. Nothing may let that arrive as an absent field.
        val json = JSONObject(RemoteMessages.state(at = "2026-12-09T15:04:05Z", ringer = 0, silent = true))
        assertTrue(json.has("ringer"))
        assertEquals(0, json.getInt("ringer"))
        assertTrue(json.getBoolean("silent"))
    }

    @Test
    fun `the state names the versions running and leaves out what is not known`() {
        val full = JSONObject(RemoteMessages.state(at = "x", versions = RemoteMessages.Versions(29, "0.8.22", 3, "0.2.0", "waiting", "30 4")))
        assertEquals(29, full.getInt("app"))
        assertEquals("0.8.22", full.getString("app_n"))
        assertEquals(3, full.getInt("fam"))
        assertEquals("0.2.0", full.getString("fam_n"))
        assertEquals("waiting", full.getString("upd"))
        assertEquals("30 4", full.getString("upd_v"))
        assertFalse(JSONObject(RemoteMessages.state(at = "x")).has("fam"))
    }
}

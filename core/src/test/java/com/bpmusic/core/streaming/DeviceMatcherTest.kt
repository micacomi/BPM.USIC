package com.bpmusic.core.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceMatcherTest {

    private fun phone(id: String, name: String, active: Boolean = false, restricted: Boolean = false) =
        ConnectDevice(id, name, "Smartphone", active, restricted)

    private val laptop = ConnectDevice("pc", "DESKTOP-1", "Computer", active = true)

    @Test
    fun `matches by the name Android gives the phone`() {
        val matcher = DeviceMatcher(listOf("Igor's S22+", "SM-S906B"))
        val devices = listOf(laptop, phone("old", "Old Phone"), phone("mine", "Igor's S22+"))
        assertEquals("mine", matcher.pick(devices)?.id)
    }

    @Test
    fun `matches when Spotify shows the model code instead`() {
        val matcher = DeviceMatcher(listOf("Igor's S22+", "SM-S906B", "samsung SM-S906B"))
        assertEquals("mine", matcher.pick(listOf(laptop, phone("mine", "SM-S906B")))?.id)
    }

    @Test
    fun `an unknown name falls back to the only phone`() {
        val matcher = DeviceMatcher(listOf("Something Else"))
        assertEquals("mine", matcher.pick(listOf(laptop, phone("mine", "Renamed")))?.id)
    }

    @Test
    fun `two unknown phones are not guessed between`() {
        // Guessing here is how music ended up on a phone in a drawer.
        val matcher = DeviceMatcher(listOf("Something Else"))
        assertNull(matcher.pick(listOf(phone("one", "Phone A"), phone("two", "Phone B"))))
    }

    @Test
    fun `of two unknown phones the one playing right now is this one`() {
        val matcher = DeviceMatcher(listOf("Something Else"))
        val devices = listOf(phone("one", "Phone A"), phone("two", "Phone B", active = true))
        assertEquals("two", matcher.pick(devices)?.id)
    }

    @Test
    fun `an active laptop is never picked`() {
        assertNull(DeviceMatcher(listOf("My Phone")).pick(listOf(laptop)))
    }

    @Test
    fun `restricted devices are skipped`() {
        val matcher = DeviceMatcher(listOf("My Phone"))
        assertNull(matcher.pick(listOf(phone("mine", "My Phone", restricted = true))))
    }
}

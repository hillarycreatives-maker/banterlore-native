package com.banterlore.app.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedRotationManagerTest {
    @Test
    fun previousSessionFirstPostIsMovedAwayFromTheTop() {
        val ordered = listOf("previous-first", "fresh-a", "fresh-b", "fresh-c")

        val rotated = FeedRotationManager.enforceFreshFirstItem(
            items = ordered,
            excludedFirstId = "previous-first",
            getId = { it }
        )

        assertEquals("fresh-a", rotated.first())
        assertTrue(rotated.indexOf("previous-first") > 0)
        assertEquals(ordered.size, rotated.size)
    }

    @Test
    fun orderIsUnchangedWhenPreviousFirstPostIsNotAtTheTop() {
        val ordered = listOf("fresh-a", "previous-first", "fresh-b")

        val rotated = FeedRotationManager.enforceFreshFirstItem(
            items = ordered,
            excludedFirstId = "previous-first",
            getId = { it }
        )

        assertEquals(ordered, rotated)
    }
}

package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FavouritesManagerTest {

    @Test
    fun toggleAddsThenRemovesKeepingOrder() {
        val (one, added) = FavouritesManager.toggleList(emptyList(), "a")
        assertTrue(added)
        val (two, _) = FavouritesManager.toggleList(one, "b")
        assertEquals(listOf("a", "b"), two)
        val (back, removed) = FavouritesManager.toggleList(two, "a")
        assertFalse(removed)
        assertEquals(listOf("b"), back)
    }

    @Test
    fun pruneDropsDeletedConfigsOnly() {
        assertEquals(
            listOf("a", "c"),
            FavouritesManager.pruneList(listOf("a", "gone", "c")) { it != "gone" }
        )
    }

    @Test
    fun virtualGroupIdIsStable() {
        assertTrue(FavouritesManager.isFavouritesGroup(FavouritesManager.GROUP_ID))
        assertFalse(FavouritesManager.isFavouritesGroup(""))
    }
}

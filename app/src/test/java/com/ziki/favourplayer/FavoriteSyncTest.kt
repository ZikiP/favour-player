package com.ziki.favourplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 喜爱覆盖层的纯逻辑：本地先生效、其它条目不受影响。 */
class FavoriteSyncTest {

    private fun item(id: String, favorite: Boolean) = LibraryItem(
        id = id,
        url = "https://x.example/$id",
        title = id,
        tags = emptyList(),
        favorite = favorite,
        watched = false,
        lastOpenedAt = 0L,
        sourceName = "",
        extras = emptyList(),
        cover = "",
        createdAt = 0L,
    )

    private val snapshot = LibrarySnapshot(
        items = listOf(item("a", false), item("b", true)),
        updatedAt = 1L,
    )

    @Test
    fun `本地变更覆盖服务端值`() {
        val result = FavoriteStore.applyTo(snapshot, mapOf("a" to true))
        assertTrue(result.items.first { it.id == "a" }.favorite)
    }

    @Test
    fun `未变更的条目保持服务端值`() {
        val result = FavoriteStore.applyTo(snapshot, mapOf("a" to true))
        assertTrue(result.items.first { it.id == "b" }.favorite)
    }

    @Test
    fun `可以取消服务端已有的喜爱`() {
        val result = FavoriteStore.applyTo(snapshot, mapOf("b" to false))
        assertFalse(result.items.first { it.id == "b" }.favorite)
    }

    @Test
    fun `无变更时原样返回`() {
        assertEquals(snapshot, FavoriteStore.applyTo(snapshot, emptyMap()))
    }
}

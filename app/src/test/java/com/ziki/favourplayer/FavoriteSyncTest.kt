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

    @Test
    fun `待推队列带时间戳并兼容旧布尔格式`() {
        val legacy = FavoriteStore.decodeChanges("""{"a":true,"b":false}""")
        assertEquals(FavoriteChange(true, 0L, 0L), legacy["a"])
        assertEquals(FavoriteChange(false, 0L, 0L), legacy["b"])

        val encoded = FavoriteStore.encodeChanges(
            mapOf("a" to FavoriteChange(false, 1234L, 7L)),
        )
        assertEquals(
            mapOf("a" to FavoriteChange(false, 1234L, 7L)),
            FavoriteStore.decodeChanges(encoded),
        )
        assertEquals(emptyMap<String, FavoriteChange>(), FavoriteStore.decodeChanges("not json"))
    }

    @Test
    fun `同一毫秒重复点击时间戳严格递增`() {
        assertEquals(1000L, FavoriteStore.nextTimestamp(0L, 1000L))
        assertEquals(1001L, FavoriteStore.nextTimestamp(1000L, 1000L))
        assertEquals(2000L, FavoriteStore.nextTimestamp(1000L, 2000L))
        assertEquals(1L, FavoriteStore.nextTimestamp(-5L, 0L))
    }
}

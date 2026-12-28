package com.ziki.favourplayer

import org.junit.Assert.assertEquals
import org.junit.Test

/** 播放次数覆盖层与作品排序的纯逻辑。 */
class OpenCountSyncTest {

    private fun item(
        id: String,
        createdAt: Long = 0L,
        openCount: Int = 0,
        releaseDate: String? = null,
    ) = LibraryItem(
        id = id,
        url = "https://x.example/$id",
        title = id,
        tags = emptyList(),
        favorite = false,
        watched = false,
        lastOpenedAt = 0L,
        sourceName = "",
        extras = releaseDate?.let { listOf(LibraryExtra("releaseDate", "发行", it)) } ?: emptyList(),
        cover = "",
        createdAt = createdAt,
        openCount = openCount,
    )

    private fun group(
        id: String,
        createdAt: Long = 0L,
        openCount: Int = 0,
        releaseDate: String? = null,
    ): WorkGroup {
        val version = item(id, createdAt, openCount, releaseDate)
        return WorkGroup(key = id, code = id, versions = listOf(version), primary = version)
    }

    private val snapshot = LibrarySnapshot(
        items = listOf(item("a", openCount = 1), item("b", openCount = 0)),
        updatedAt = 1L,
    )

    @Test
    fun `本地待推增量叠加到服务端值`() {
        val result = OpenCountStore.applyTo(
            snapshot,
            mapOf("a" to OpenCountStore.LocalCount(confirmed = 1, delta = 2)),
        )
        assertEquals(3, result.items.first { it.id == "a" }.openCount)
        assertEquals(0, result.items.first { it.id == "b" }.openCount)
    }

    @Test
    fun `推送成功后确认值抬高但显示不回退`() {
        // delta 已搬到 confirmed，快照还是推送前的旧值
        val result = OpenCountStore.applyTo(
            snapshot,
            mapOf("a" to OpenCountStore.LocalCount(confirmed = 4, delta = 0)),
        )
        assertEquals(4, result.items.first { it.id == "a" }.openCount)
    }

    @Test
    fun `服务端值更高时取服务端值再加待推增量`() {
        val newer = snapshot.copy(items = listOf(item("a", openCount = 6), item("b")))
        val result = OpenCountStore.applyTo(
            newer,
            mapOf("a" to OpenCountStore.LocalCount(confirmed = 3, delta = 2)),
        )
        assertEquals(8, result.items.first { it.id == "a" }.openCount)
    }

    @Test
    fun `连续点击只累加增量不滚雪球`() {
        val first = OpenCountStore.nextCount(null, snapshotValue = 1)
        assertEquals(1, first.confirmed)
        assertEquals(1, first.delta)
        // 第二次传入的仍是叠加后的显示值（2），不能把它当新基线
        val second = OpenCountStore.nextCount(first, snapshotValue = 2)
        assertEquals(1, second.confirmed)
        assertEquals(2, second.delta)
        val third = OpenCountStore.nextCount(second, snapshotValue = 3)
        assertEquals(1, third.confirmed)
        assertEquals(3, third.delta)
        val shown = OpenCountStore.applyTo(
            snapshot,
            mapOf("a" to third),
        ).items.first { it.id == "a" }.openCount
        assertEquals(4, shown) // 服务端 1 + 本机 3 次
    }

    @Test
    fun `无待推记录时原样返回`() {
        assertEquals(snapshot, OpenCountStore.applyTo(snapshot, emptyMap()))
    }

    @Test
    fun `旧版待推增量生成稳定 requestId 且编码解码保留请求`() {
        val legacy = OpenCountStore.decodeCounts("""{"a":{"c":1,"d":2}}""")
        val entry = legacy["a"]!!
        assertEquals(1, entry.confirmed)
        assertEquals(2, entry.delta)
        assertEquals(
            listOf(OpenCountStore.PendingCount(OpenCountStore.legacyRequestId("a"), 2)),
            entry.requests,
        )
        assertEquals(legacy, OpenCountStore.decodeCounts(OpenCountStore.encodeCounts(legacy)))

        val withPinned = OpenCountStore.LocalCount(
            confirmed = 3,
            delta = 1,
            requests = listOf(OpenCountStore.PendingCount("req-stable", 1)),
        )
        val roundTrip = OpenCountStore.decodeCounts(
            OpenCountStore.encodeCounts(mapOf("a" to withPinned)),
        )
        assertEquals(withPinned, roundTrip["a"])
    }

    @Test
    fun `按播放次数降序 相同按加入时间兜底`() {
        val groups = listOf(
            group("a", createdAt = 300L, openCount = 2),
            group("b", createdAt = 100L, openCount = 5),
            group("c", createdAt = 200L, openCount = 5),
        )
        assertEquals(
            listOf("c", "b", "a"),
            sortWorkGroups(groups, LibrarySort.Plays).map { it.id },
        )
    }

    @Test
    fun `按发行时间降序 无日期的沉底`() {
        val groups = listOf(
            group("none", createdAt = 500L),
            group("old", createdAt = 100L, releaseDate = "2023-01-01"),
            group("new", createdAt = 200L, releaseDate = "2025-06-01"),
            group("none2", createdAt = 300L),
        )
        assertEquals(
            listOf("new", "old", "none", "none2"),
            sortWorkGroups(groups, LibrarySort.Released).map { it.id },
        )
    }
}

package com.ziki.favourplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 续播进度全量同步的裁决口径：只有远端严格更新才落地。
 * 与高光一致——时间戳相等通常是「刚推上去、服务端回显同一份」，不能再写回本机。
 */
class ProgressSyncTest {

    @Test
    fun freshDeviceAppliesRemote() {
        assertTrue(ProgressSync.shouldApplyRemote(0L, 1L))
    }

    @Test
    fun newerRemoteWins() {
        assertTrue(ProgressSync.shouldApplyRemote(100L, 200L))
    }

    @Test
    fun olderRemoteDoesNotOverwriteLocal() {
        assertFalse(ProgressSync.shouldApplyRemote(200L, 100L))
    }

    @Test
    fun sameStampKeepsLocal() {
        assertFalse(ProgressSync.shouldApplyRemote(200L, 200L))
    }

    @Test
    fun missingRemoteStampIgnored() {
        assertFalse(ProgressSync.shouldApplyRemote(0L, 0L))
        assertFalse(ProgressSync.shouldApplyRemote(100L, 0L))
    }

    @Test
    fun keyIsStableAndHashed() {
        val a = ProgressSync.key("ABC-123")
        val b = ProgressSync.key("ABC-123")
        val c = ProgressSync.key("ABC-456")
        assertTrue(a == b)
        assertFalse(a == c)
        assertFalse(a.contains("ABC"))
        assertTrue(a.matches(Regex("[a-f0-9]{24}")))
    }

    @Test
    fun parseRecordReadsRevisionAndTombstone() {
        val normal = ProgressSync.parseRecord(
            """{"position":12.5,"duration":100,"clientUpdatedAt":1,"updatedAt":2,"revision":8}""",
        )!!
        assertEquals(12.5, normal.positionSec, 0.001)
        assertEquals(100.0, normal.durationSec, 0.001)
        assertEquals(8L, normal.revision)

        val cleared = ProgressSync.parseRecord(
            """{"position":0,"duration":100,"clientUpdatedAt":3,"updatedAt":4,"revision":9}""",
        )!!
        assertEquals(0.0, cleared.positionSec, 0.001)
        assertEquals(9L, cleared.revision)
    }
}

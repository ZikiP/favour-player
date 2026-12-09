package com.ziki.favourplayer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 高光全量同步的裁决口径：只有远端严格更新才落地。
 * 时间戳相等通常是「刚推上去、服务端回显同一份」，不能再写回本机。
 */
class HighlightSyncTest {

    @Test
    fun freshDeviceAppliesRemote() {
        assertTrue(HighlightSync.shouldApplyRemote(0L, 1L))
    }

    @Test
    fun newerRemoteWins() {
        assertTrue(HighlightSync.shouldApplyRemote(100L, 200L))
    }

    @Test
    fun olderRemoteDoesNotOverwriteLocal() {
        assertFalse(HighlightSync.shouldApplyRemote(200L, 100L))
    }

    @Test
    fun sameStampKeepsLocal() {
        assertFalse(HighlightSync.shouldApplyRemote(200L, 200L))
    }

    @Test
    fun missingRemoteStampIgnored() {
        assertFalse(HighlightSync.shouldApplyRemote(0L, 0L))
        assertFalse(HighlightSync.shouldApplyRemote(100L, 0L))
    }

    @Test
    fun remoteTombstoneWithNewerStampStillApplies() {
        // at=0 的删除墓碑靠时间戳裁决，比本机新就要落地删掉
        assertTrue(HighlightSync.shouldApplyRemote(100L, 101L))
    }
}

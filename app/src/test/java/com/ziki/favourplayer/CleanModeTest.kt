package com.ziki.favourplayer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 干净模式的优先级：默认跟服务端，用户手动改过之后以本机为准。
 */
class CleanModeTest {

    @Before
    fun reset() {
        CleanMode.reset()
    }

    @Test
    fun followsServerByDefault() {
        CleanMode.setRemote(true)
        assertTrue(CleanMode.enabled)
        CleanMode.setRemote(false)
        assertFalse(CleanMode.enabled)
    }

    @Test
    fun localOverrideWins() {
        CleanMode.setRemote(true)
        // 服务端开着，用户在本机关掉：本地说了算
        CleanMode.setLocal(false)
        assertFalse(CleanMode.enabled)
        // 之后同步也不会被服务端改回去
        CleanMode.setRemote(false)
        assertFalse(CleanMode.enabled)
    }

    @Test
    fun localOverrideCanEnableCleanMode() {
        CleanMode.setRemote(false)
        CleanMode.setLocal(true)
        assertTrue(CleanMode.enabled)
        CleanMode.setRemote(false)
        assertTrue(CleanMode.enabled)
    }

    @Test
    fun serverCleanModePausesWritesEvenWhenLocalDisplayOverrideOff() {
        CleanMode.setRemote(true)
        CleanMode.setLocal(false)
        // 本机可以选择继续显示本地数据，但服务端干净模式期间所有自动同步写入都必须暂停
        assertFalse(CleanMode.enabled)
        assertTrue(CleanMode.writesPaused)
    }

    @Test
    fun localCleanModeAlsoPausesWrites() {
        CleanMode.setRemote(false)
        CleanMode.setLocal(true)
        assertTrue(CleanMode.writesPaused)
    }

    @Test
    fun writesResumeWhenBothLocalAndServerCleanModeOff() {
        CleanMode.setRemote(false)
        CleanMode.setLocal(false)
        assertFalse(CleanMode.writesPaused)
        CleanMode.setRemote(true)
        assertTrue(CleanMode.writesPaused)
        CleanMode.setRemote(false)
        assertFalse(CleanMode.writesPaused)
    }

    @Test
    fun cleanModeBlocksSubtitleWritesWithoutTouchingNetwork() {
        CleanMode.setRemote(true)
        val config = PullConfig(url = "http://127.0.0.1:1", token = "test-token")
        assertFalse(SubtitleSync.upload(config, "https://example.com/a", "a.srt", "text", null))
        assertFalse(SubtitleSync.delete(config, "https://example.com/a"))
    }

    @Test
    fun serverCleanModeBlocksSubtitleWritesEvenWhenLocalOverrideOff() {
        CleanMode.setRemote(true)
        CleanMode.setLocal(false)
        val config = PullConfig(url = "http://127.0.0.1:1", token = "test-token")
        assertFalse(CleanMode.enabled)
        assertTrue(CleanMode.writesPaused)
        assertFalse(SubtitleSync.upload(config, "https://example.com/a", "a.srt", "text", null))
        assertFalse(SubtitleSync.delete(config, "https://example.com/a"))
    }
}

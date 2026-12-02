package com.yg.comic.update

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 334：下载进度显示“卡 50%”根因是旧实现 `read * 100 / total` 用 Int，
 * 文件读到约 21_474_836 字节（Int.MAX / 100）后乘法溢出，进度乱跳/看似卡住。
 * 这里锁定 Long 修复后的行为。
 */
class UpdateProgressTest {
    @Test
    fun halfOfLargeFileIs50() {
        // 42MB 文件读到 21MB：旧实现会 Int 溢出，新实现应为 50
        assertEquals(50, UpdateManager.progressPercent(21_000_000L, 42_000_000L))
    }

    @Test
    fun overflowRangeNoLongerBreaks() {
        // 越过 21,474,836 字节溢出门槛后仍线性递增（30/120=25%）
        assertEquals(25, UpdateManager.progressPercent(30_000_000L, 120_000_000L))
    }

    @Test
    fun unknownLengthReturnsZero() {
        assertEquals(0, UpdateManager.progressPercent(5_000_000L, -1L))
    }

    @Test
    fun clampsToOneHundred() {
        assertEquals(100, UpdateManager.progressPercent(200_000_000L, 100_000_000L))
    }
}

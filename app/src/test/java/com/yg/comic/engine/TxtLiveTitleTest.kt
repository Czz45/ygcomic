package com.yg.comic.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归锁：章节标题行与首段正文被 toParagraphs 合并后，旧逻辑按 contains(title) 删首段，
 * 会把第一段正文一起删掉。现在改为分段前只剥离开头的标题行，第一段必须完整保留。
 */
class TxtLiveTitleTest {

    @Test
    fun stripsTitleLineAndKeepsFirstBodyParagraph() {
        val raw = "第1章 说谎\n旧钨丝灯下的黑线悬在屋顶中央，闪烁着昏暗的光。\n静谧的氛围犹如墨汁滴入清水。"
        val title = "第1章 说谎"

        val body = TxtLive.stripLeadingChapterTitle(raw, title)
        assertFalse(body.contains(title))
        assertTrue(body.startsWith("旧钨丝灯下的黑线悬在屋顶中央"))

        val paragraphs = TxtLive.toParagraphs(body, autoPara = true)
        assertEquals(
            listOf(
                "旧钨丝灯下的黑线悬在屋顶中央，闪烁着昏暗的光。",
                "静谧的氛围犹如墨汁滴入清水。",
            ),
            paragraphs,
        )
    }

    @Test
    fun stripsTitleWithVolumePrefixAndKeepsBody() {
        val raw = "第三卷 扬名修魔海 第一百四十一章 斗邪派\n夜色降临，山风卷着寒意掠过。\n第二段正文。"
        val title = "第一百四十一章 斗邪派"

        val body = TxtLive.stripLeadingChapterTitle(raw, title)
        assertTrue(body.startsWith("夜色降临"))

        val paragraphs = TxtLive.toParagraphs(body, autoPara = true)
        assertEquals(listOf("夜色降临，山风卷着寒意掠过。", "第二段正文。"), paragraphs)
    }

    @Test
    fun leavesFirstParagraphIntactWhenNoTitleLine() {
        val raw = "第一段正文。\n第二段正文。"
        val body = TxtLive.stripLeadingChapterTitle(raw, "第1章 标题")
        assertEquals(raw, body)
        assertEquals(listOf("第一段正文。", "第二段正文。"), TxtLive.toParagraphs(body, autoPara = true))
    }

    @Test
    fun titleOnlyChapterBecomesEmptyBody() {
        assertEquals("", TxtLive.stripLeadingChapterTitle("第1章 标题", "第1章 标题"))
        assertTrue(TxtLive.toParagraphs("", autoPara = true).isEmpty())
    }
}
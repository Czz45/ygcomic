package com.yg.comic.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首页听书推荐流默认项与分类文案回归锁。 */
class AudioFeedRecommendTest {
    @Test fun defaultAudioCategoryIsRecommend() {
        assertEquals("推荐", HomeFeedHelper.AUDIO_CATEGORIES.first())
    }

    @Test fun keywordCategoriesDoNotExposeRecommendAsSearchKeyword() {
        assertFalse(HomeFeedHelper.AUDIO_KEYWORD_CATEGORIES.contains("推荐"))
        assertTrue(HomeFeedHelper.AUDIO_KEYWORD_CATEGORIES.contains("玄幻"))
        assertTrue(HomeFeedHelper.AUDIO_KEYWORD_CATEGORIES.contains("都市"))
    }
}
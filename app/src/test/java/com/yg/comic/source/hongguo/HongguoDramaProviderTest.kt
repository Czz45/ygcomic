package com.yg.comic.source.hongguo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 红果/番茄短剧官网 SSR 解析回归锁：首页、分类分页、详情、播放页 item_id、fallback 取流。 */
class HongguoDramaProviderTest {

    @Test fun extractsRouterDataWithBracesInsideStrings() {
        val html = """<html><script>window._ROUTER_DATA = {"loaderData":{"x":{"t":"}{", "n":2}}};</script></html>"""
        val obj = HongguoDramaProvider.extractRouterData(html)
        assertNotNull(obj)
        assertEquals(2, obj!!.getJSONObject("loaderData").getJSONObject("x").getInt("n"))
    }

    @Test fun returnsNullWhenRouterDataMissing() {
        assertNull(HongguoDramaProvider.extractRouterData("<html>no data</html>"))
    }

    @Test fun parsesHomeSectionsAndBannersWithDedupe() {
        val html = """
            <html><script>window._ROUTER_DATA = {"loaderData":{"page":{
              "homeSections":[
                {"tab_type":"all","tab_name":"热播短剧","video_list":[
                  {"series_id":"1001","series_title":"测试短剧A","series_cover":"https://c/a.jpg","episode_cnt":80,"episode_right_text":"全80集","category_list":[{"name":"奇幻"}],"hot_score_data":{"text":"热度 123"}},
                  {"series_id":"1002","series_title":"测试短剧B","series_cover":"https://c/b.jpg","episode_cnt":40}
                ]},
                {"tab_type":"human","tab_name":"热播真人剧","video_list":[
                  {"series_id":"1001","series_title":"测试短剧A","series_cover":"https://c/a.jpg","episode_cnt":80},
                  {"series_id":"1003","series_title":"测试真人剧C","series_cover":"https://c/c.jpg","episode_cnt":60,"tags":["都市"]}
                ]}
              ],
              "bannerList":[{"series_id":"1004","series_title":"Banner剧","series_cover":"https://c/d.jpg","episode_cnt":30}]
            }}};</script></html>
        """.trimIndent()
        val cards = HongguoDramaProvider.parseHomeCards(html)
        assertEquals(4, cards.size)
        assertEquals("测试短剧A", cards[0].title)
        assertEquals("奇幻", cards[0].tags.first())
        assertEquals("全80集", cards[0].episodeText)
        assertEquals("热播短剧", cards[0].section)
        assertEquals("测试真人剧C", cards[2].title)
        assertEquals("Banner剧", cards[3].title)
    }

    @Test fun parsesCategoryRecommendListAndSkipsInvalid() {
        val html = """
            <html><script>window._ROUTER_DATA = {"loaderData":{"category_$":{
              "recommendList":[
                {"series_id":"2001","series_name":"分类剧1","series_cover":"https://c/1.jpg","episode_cnt":84,"series_intro":"简介1","tags":["爱情"],"episode_right_text":"全84集"},
                {"series_id":"0","series_name":"无效"},
                {"series_id":"2002","series_name":"分类剧2","series_cover":"https://c/2.jpg","episode_cnt":65}
              ]
            }}};</script></html>
        """.trimIndent()
        val cards = HongguoDramaProvider.parseCategoryCards(html, "real-drama")
        assertEquals(2, cards.size)
        assertEquals("分类剧1", cards[0].title)
        assertEquals("real-drama", cards[0].section)
        assertEquals(84, cards[0].episodeCount)
    }

    @Test fun parsesDetailEpisodesOnlyPlayableAndActors() {
        val html = """
            <html><script>window._ROUTER_DATA = {"loaderData":{"detail_page":{
              "seriesDetail":{
                "series_id":"3001","series_name":"详情剧","series_cover":"https://c/d.jpg",
                "series_intro":"一段很长很长的简介","tags":["爱情","甜宠"],"episode_cnt":84,
                "accessible_episode_cnt":3,"vid_list":["v1_aaa","v1_bbb","v1_ccc"],
                "celebrities":[{"nickname":"演员甲"},{"nickname":"演员乙"}]
              },
              "seriesSocialInfo":{"rating":9.4,"hot_score_data":{"text":"热度 88万"}}
            }}};</script></html>
        """.trimIndent()
        val d = HongguoDramaProvider.parseDetail(html)
        assertNotNull(d)
        assertEquals("详情剧", d!!.card.title)
        assertEquals(84, d.totalEpisodes)
        assertEquals(3, d.playableEpisodes)
        assertEquals(3, d.episodes.size)
        assertEquals("v1_bbb", d.episodes[1].vid)
        assertEquals(2, d.episodes[1].index)
        assertEquals("9.4", d.score)
        assertEquals(listOf("演员甲", "演员乙"), d.actors)
        assertEquals("爱情", d.card.tags.first())
    }

    @Test fun parsesPlayableItemIdFromPlayerPage() {
        val html = """
            <html><script>window._ROUTER_DATA = {"loaderData":{"player_(series_id)/(vid)/page":{
              "accessibleEpisodeTargets":{"v1_aaa":"7647000001","v1_bbb":"7647000002"}
            }}};</script></html>
        """.trimIndent()
        assertEquals("7647000002", HongguoDramaProvider.parseEpisodeItemId(html, "v1_bbb"))
        assertNull(HongguoDramaProvider.parseEpisodeItemId(html, "v1_ccc"))
    }

    @Test fun parsesFallbackMainUrl() {
        assertEquals("https://v.example.com/a.mp4", HongguoDramaProvider.parseFallbackUrl("""{"main_url":"https://v.example.com/a.mp4","status":0}"""))
        assertEquals("", HongguoDramaProvider.parseFallbackUrl("""{"status":1}"""))
        assertEquals("", HongguoDramaProvider.parseFallbackUrl("not json"))
    }

    @Test fun categoryTabsExposeExpectedKeys() {
        val keys = HongguoDramaProvider.CATEGORIES.map { it.key }
        assertTrue(keys.containsAll(listOf("home", "real-drama", "comic-drama", "ai-drama")))
        assertEquals("推荐", HongguoDramaProvider.CATEGORIES.first().label)
    }
}
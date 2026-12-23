package com.yg.comic.source.qimao

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.365 七猫书源：window.__NUXT__ 压缩变参函数的解析回归锁。
 *
 * 七猫 SSR 把数据写成 `window.__NUXT__=(function(a,b,...){ ...body... }("",false,...));`：
 * body 里出现的是参数名而不是真实值（例如 `title:H` / `is_vip:d`）。
 * 这里锁死：切 args、按名查值、解 JS 字符串转义 三步都正确。
 */
class QimaoProviderNuxtTest {

    // 迷你版：两个参数 + 一个 JSON 对象体，结构跟七猫页一致（但最小）
    private val html = """
        <html><script>window.__NUXT__=(function(a,b){return {layout:"reader",chapterData:"\u003Cp\u003E正文\u003C\u002Fp\u003E",chapterInfo:{book_id:b,chapter_id:a,title:"第1章",is_vip:"0"}}}( "111", "222"));</script></html>
    """.trimIndent()

    @Test fun parsesNuxtVarsAndBody() {
        val (body, amap) = QimaoProvider.parseNuxt(html)!!
        assertTrue(body.contains("chapterData"))
        assertEquals("\"222\"", amap["b"])
        assertTrue(QimaoProvider.unescapeJsString("\"\\u003Cp\\u003E\"").contains("<p>"))
    }

    @Test fun splitArgsSkipsCommasInStringsAndBrackets() {
        val parts = QimaoProvider.splitArgs("\"a,b\",false,[1,2],\"x\"")
        assertEquals(4, parts.size)
        assertEquals("\"a,b\"", parts[0])
        assertEquals("[1,2]", parts[2])
    }

    @Test fun unescapeJsStringRoundTrips() {
        assertEquals("第一行\n第二行", QimaoProvider.unescapeJsString("\"第一行\\n第二行\""))
        assertEquals("https://a.com/x", QimaoProvider.unescapeJsString("\"https:\\u002F\\u002Fa.com\\u002Fx\""))
        assertEquals("a\"b", QimaoProvider.unescapeJsString("\"a\\\"b\""))
    }

    @Test fun parseNuxtReturnsNullWhenParamsArgsMismatch() {
        val bad = """<script>window.__NUXT__=(function(a,b){return {x:1}}(1));</script>"""
        assertNull(QimaoProvider.parseNuxt(bad))
    }

    @Test fun stringFieldStopsAtUnescapedQuote() {
        val body = "chapterData:\"ab\\\"cd\",x:1"
        assertEquals("ab\"cd", QimaoProvider.stringField(body, "chapterData"))
    }

    @Test fun htmlToTextViaChapterDataShape() {
        val body = "chapterData:\"\\u003Cp\\u003E一\\u003C\\u002Fp\\u003E\\u003Cp\\u003E二\\u003C\\u002Fp\\u003E\""
        val s = QimaoProvider.stringField(body, "chapterData")!!
        assertTrue(s.startsWith("<p>"))
    }
}

package com.yg.comic.source.fanqie

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.363 番茄源正文为空（章节列表正常）的回归锁：
 * reader 页 window.__INITIAL_STATE__ 后面跟的是 `...}};\n  }\n)()\n</script>`，
 * 老的「非贪婪到 </script>」正则匹配不上 → content() 抛「找不到正文」。
 * 这里锁死括号配对版 extractInitialState 能把这版页面抠出来。
 */
class FanqieProviderStateTest {

    /** 复刻 0.1.363 reader 页的真实尾结构：state 后有 `; } )() </script>`。 */
    private val html = """
        <html><body><script>
            (
            function(){
                window.__INITIAL_STATE__={"reader":{"chapterData":{"title":"第1章","content":"<p>正文</p>","nextItemId":"123456","needPay":"0"}},"page":true};
            }
        )()
        </script></body></html>
    """.trimIndent()

    @Test fun extractsInitialStateFromReaderPageTail() {
        val raw = FanqieProvider.extractInitialState(html)
        assertNotNull(raw)
        assertTrue(raw!!.contains("\"chapterData\""))
        assertTrue(raw.startsWith("{") && raw.endsWith("}"))
    }

    @Test fun returnsNullWhenMarkerMissing() {
        assertNull(FanqieProvider.extractInitialState("<html>not a reader page</html>"))
    }

    @Test fun braceMatchingSkipsBracesInsideStrings() {
        val h = """<script>window.__INITIAL_STATE__={"a":"}{","b":{"c":1}}</script>"""
        val raw = FanqieProvider.extractInitialState(h)
        assertNotNull(raw)
        assertTrue(raw!!.contains("\"c\":1"))
    }
}

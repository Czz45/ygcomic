package com.yg.comic.anime

internal interface KazumiSniffer {
    /** [useLegacyParser] 对应规则的 useLegacyParser 开关:false 走新解析器,true 走 iframe-src legacy 解析器。 */
    fun sniff(pageUrl: String, useLegacyParser: Boolean = false): KazumiSniff.Media
    fun cancel()
    fun release()
}

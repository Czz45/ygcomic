package com.yg.comic.ui.reader

import org.junit.Assert.*
import org.junit.Test

class ComicSplitTest {
    private class Sheet(val w: Int, val h: Int) {
        val light = BooleanArray(w * h) { true }
        fun ink(l: Int, t: Int, r: Int, b: Int) {
            for (y in t until b) for (x in l until r) light[y * w + x] = false
        }
        fun pair(top: Int, bottom: Int, seam: Int = 91) {
            ink(6, top + 5, seam - 2, bottom - 4)
            ink(seam + 3, top + 6, w - 7, bottom - 5)
        }
        fun scan() = detectComicSplit(ComicSplitSample(w, h, w.toDouble() / h, light))
    }

    @Test fun normalPageAndSingleTallStripStayWhole() {
        val page = Sheet(100, 150).apply { ink(6, 5, 94, 140) }
        val strip = Sheet(180, 460).apply {
            ink(6, 7, 174, 130); ink(6, 144, 174, 294); ink(6, 308, 174, 451)
        }
        assertNull(page.scan())
        assertNull(strip.scan())
    }

    @Test fun splitBiasedDoublePageAtActualGapRightFirst() {
        val sheet = Sheet(180, 125).apply { pair(0, 125, seam = 106) }
        val parts = sheet.scan()!!.layout.regions
        assertEquals(2, parts.size)
        assertEquals(0, parts[1].left)
        assertEquals(SPLIT_UNITS, parts[0].right)
        assertEquals(parts[1].right, parts[0].left)
        assertTrue(parts.first().left in 5700..6100)
    }

    @Test fun artCrossingMiddleAndThinFalseSeamStayWhole() {
        val cross = Sheet(180, 125).apply { pair(0, 125); ink(78, 47, 105, 65) }
        val thin = Sheet(180, 125).apply { ink(3, 5, 90, 120); ink(91, 5, 177, 120) }
        assertNull(cross.scan())
        assertNull(thin.scan())
    }

    @Test fun mixedTallSpliceIsNotForcedApart() {
        val sheet = Sheet(180, 380).apply {
            pair(0, 125); pair(125, 250); pair(250, 380); ink(65, 172, 115, 213)
        }
        assertNull(sheet.scan())
    }

    @Test fun longSpliceReadsRowsTopDownAndEachRowRightThenLeft() {
        val sheet = Sheet(180, 370).apply { pair(0, 122, 103); pair(122, 249, 84); pair(249, 370, 99) }
        val plan = sheet.scan()!!.layout.regions
        assertEquals(6, plan.size)
        for (row in 0..2) {
            val rhs = plan[row * 2]
            val lhs = plan[row * 2 + 1]
            assertEquals(rhs.left, lhs.right)
            assertEquals(rhs.top, lhs.top)
            assertEquals(rhs.bottom, lhs.bottom)
            if (row < 2) assertEquals(rhs.bottom, plan[row * 2 + 2].top)
        }
        assertEquals(0, plan.first().top)
        assertEquals(SPLIT_UNITS, plan.last().bottom)
    }

    @Test fun settingsRoundTripAndOtherBooksAreIndependent() {
        val auto = Sheet(180, 125).apply { pair(0, 125) }.scan()!!
        val edit = SplitLayout(auto.layout.regions.reversed())
        val settings = ComicSplitSettings().editPage("chapter1:0", edit)
        val decoded = ComicSplitCodec.decode(ComicSplitCodec.encode(settings))
        assertEquals(edit, decoded.resolve("chapter1:0", auto))
        assertEquals(auto.layout, decoded.resolve("chapter1:1", auto))
        assertEquals(auto.layout, ComicSplitCodec.decode(null).resolve("chapter1:0", auto))
        assertEquals(auto.layout, decoded.resetPage("chapter1:0").resolve("chapter1:0", auto))
        val manualOnly = decoded.copy(automatic = false)
        assertEquals(edit, manualOnly.resolve("chapter1:0", auto))
        assertNull(manualOnly.resolve("chapter1:1", auto))
        val autoCurrent = manualOnly.resetPage("chapter1:0")
        assertEquals(auto.layout, autoCurrent.resolve("chapter1:0", auto))
        assertNull(autoCurrent.resolve("chapter1:1", auto))
    }

    @Test fun explicitTemplateDoesNotApplyToCrossPageOrOtherShape() {
        val auto = Sheet(180, 125).apply { pair(0, 125) }.scan()!!
        val similar = Sheet(180, 125).apply { pair(0, 125, 95) }.scan()!!
        val different = Sheet(180, 125).apply { pair(0, 125, 106) }.scan()!!
        val edit = SplitLayout(auto.layout.regions.reversed())
        val settings = ComicSplitSettings().editPage("a", edit).copy(template = SplitTemplate(auto, edit))
        assertEquals(edit, settings.resolve("b", similar))
        assertNull(settings.resolve("c", null))
        assertEquals(different.layout, settings.resolve("d", different))
        assertEquals(similar.layout, settings.resetPage("b").resolve("b", similar))
    }

    @Test fun chaptersAndResumeKeepOriginalIndexAndStableVisualKey() {
        val cut = Sheet(180, 125).apply { pair(0, 125) }.scan()!!.layout
        val raw = listOf("ch1/p0", "ch1/p1", "ch2/p0")
        val initial = ComicVisualIndex(raw, mapOf(raw[1] to cut))
        val page = initial.pages[2]
        assertEquals(1, page.rawIndex)
        val anchor = ComicSplitAnchor(page.rawKey, cut, page.region!!)
        val changed = ComicVisualIndex(raw + "ch3/p0", mapOf(raw[0] to cut, raw[1] to cut))
        assertEquals(3, changed.indexOf(page.key))
        assertEquals(page.key, changed.pages[changed.restore(1, anchor)].key)
        assertEquals(2, changed.pages[changed.restore(2, anchor)].rawIndex)
        val switched = ComicVisualIndex(listOf("otherSource/ch1/p1"), emptyMap())
        assertEquals(0, switched.restore(0, anchor))
        assertEquals(0, ComicVisualIndex(raw, emptyMap()).restore(0, anchor))
    }
}

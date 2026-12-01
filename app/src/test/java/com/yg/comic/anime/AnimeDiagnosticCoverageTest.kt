package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Test

class AnimeDiagnosticCoverageTest {
    @Test fun chapterFailuresAreSpecificAndUnlistedTextIsRejected() {
        for (code in listOf("kazumi_no_episodes", "kazumi_chapter_response", "kazumi_invalid_html", "missing_saved_show")) {
            assertEquals(code, AnimeDiagDetail.engine(code).text)
        }
        assertEquals("unknown", AnimeDiagDetail.engine("kazumi_no_episodes?token=fixture").text)
    }
}

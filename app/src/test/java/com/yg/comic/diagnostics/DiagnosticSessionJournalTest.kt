package com.yg.comic.diagnostics

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class DiagnosticSessionJournalTest {

    private fun evt(phase: DiagPhase, count: Int? = null, error: DiagError = DiagError.NONE) =
        DiagEvent(DiagModule.ANIME, phase, error, count = count)

    @Test fun eachSessionWritesOnlyToItsOwnFileAndReadIsScoped() {
        val dir = Files.createTempDirectory("diag-session").toFile()
        try {
            val older = DiagnosticJournal(dir, "0.1.281", "20261129_192500_001")
            val newer = DiagnosticJournal(dir, "0.1.281", "20261129_192600_002")
            older.append(evt(DiagPhase.CHAPTERS_READY, count = 23))
            newer.append(evt(DiagPhase.SNIFF_NETWORK, count = 4))

            val olderText = older.read("diag_20261129_192500_001_0.1.281.txt")
            val newerText = newer.read("diag_20261129_192600_002_0.1.281.txt")
            assertTrue(olderText.contains("ANIME CHAPTERS_READY"))
            assertFalse(olderText.contains("SNIFF_NETWORK"))
            assertTrue(newerText.contains("ANIME SNIFF_NETWORK"))
            assertFalse(newerText.contains("CHAPTERS_READY"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun readIsLiveAndNeverServesACachedSnapshot() {
        val dir = Files.createTempDirectory("diag-session").toFile()
        try {
            val journal = DiagnosticJournal(dir, "0.1.281", "20261129_192500_001")
            val file = "diag_20261129_192500_001_0.1.281.txt"
            val before = journal.read(file)
            assertFalse(before.contains("SELECT_EPISODE"))
            journal.append(evt(DiagPhase.SELECT_EPISODE))
            val after = journal.read(file)
            assertTrue(after.contains("ANIME SELECT_EPISODE"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun sessionsAreSortedNewestFirstWithLabelVersionAndFlags() {
        val dir = Files.createTempDirectory("diag-session").toFile()
        try {
            val a = DiagnosticJournal(dir, "0.1.280", "20261129_180000_001")
            val b = DiagnosticJournal(dir, "0.1.281", "20261129_190000_002")
            a.append(evt(DiagPhase.CHAPTERS_READY, count = 23))
            b.append(evt(DiagPhase.SNIFF_BRIDGE))

            val list = b.sessions()
            assertEquals(2, list.size)
            assertEquals("20261129_190000_002", list[0].sessionId)
            assertEquals("0.1.281", list[0].version)
            assertTrue(list[0].hasSniff)
            assertFalse(list[0].hasAnime.not()) // SNIFF_BRIDGE is an ANIME-module row
            assertEquals("0.1.280", list[1].version)
            assertTrue(list[1].hasAnime)
            assertFalse(list[1].hasSniff)
            assertTrue(list[0].label.contains("2026-11-29 19:00:00"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun pruneKeepsCurrentSessionAndDeletesOnlyOldest() {
        val dir = Files.createTempDirectory("diag-session").toFile()
        try {
            listOf("001", "002", "003", "004").forEach { seq ->
                DiagnosticJournal(dir, "0.1.281", "20261129_18000${seq.takeLast(1)}_$seq")
                    .append(evt(DiagPhase.START))
            }
            val kept = listOf("diag_20261129_180004_004_0.1.281.txt", "diag_20261129_180003_003_0.1.281.txt")
            val current = DiagnosticJournal(dir, "0.1.281", "20261129_190000_999", keep = 3)
            current.append(evt(DiagPhase.START))

            val names = dir.listFiles()?.map { it.name }?.sorted() ?: emptyList()
            assertEquals(3, names.size)
            assertTrue(names.contains("diag_20261129_190000_999_0.1.281.txt"))
            kept.forEach { assertTrue(names.contains(it)) }
            assertFalse(names.contains("diag_20261129_180001_001_0.1.281.txt"))
            assertFalse(names.contains("diag_20261129_180002_002_0.1.281.txt"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun crashGoesIntoCurrentSessionAndReadFiltersSensitiveRows() {
        val dir = Files.createTempDirectory("diag-session").toFile()
        try {
            val journal = DiagnosticJournal(dir, "0.1.281", "20261129_192500_001")
            journal.append(evt(DiagPhase.CHAPTERS_READY, count = 23))
            journal.crash(IllegalStateException("Cookie=SECRET_FIXTURE token=SECRET"))
            dir.resolve("diag_20261129_192500_001_0.1.281.txt")
                .appendText("raw Cookie=SECRET_FIXTURE https://fixture.invalid/a?token=x\n")

            val text = journal.read("diag_20261129_192500_001_0.1.281.txt")
            assertTrue(text.contains("ANIME CHAPTERS_READY"))
            assertTrue(text.contains("APP CRASH"))
            assertFalse(text.contains("SECRET_FIXTURE"))
            assertFalse(text.contains("fixture.invalid"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun readRejectsPathTraversalIds() {
        val dir = Files.createTempDirectory("diag-session").toFile()
        try {
            val journal = DiagnosticJournal(dir, "0.1.281", "20261129_192500_001")
            assertEquals("", journal.read("../../current.txt"))
            assertEquals("", journal.read("/etc/passwd"))
        } finally { dir.deleteRecursively() }
    }
}

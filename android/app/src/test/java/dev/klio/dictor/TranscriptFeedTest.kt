package dev.klio.dictor

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptFeedTest {
    @Test fun draftsDoNotReplaceHistoryAndCorrectionsStayInTheirPart() {
        val feed = TranscriptFeed()
        feed.update("part1", null, "Пер")
        feed.update("part1", "Первая фраза.\n", "")
        feed.update("part1", null, "Втор")
        assertEquals("Первая фраза.\nВтор", feed.snapshot.text())

        feed.update("part1", "Первая фраза.\nВторая фраза.\n", "")
        feed.update("part2", null, "Третья")
        feed.update("part2", "Третья фраза.\n", "")
        feed.update("part2", "Третья строка.\n", "")
        assertEquals("Первая фраза.\nВторая фраза.\nТретья строка.", feed.snapshot.text())
        assertEquals("", TranscriptFeed().snapshot.confirmed)
        assertEquals("old_p001.txt", transcriptName("old_p001.wav"))
        assertEquals("new.txt", transcriptName("new_s002_p003.wav"))
    }
}

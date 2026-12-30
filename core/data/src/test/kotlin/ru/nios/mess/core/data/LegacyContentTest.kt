package ru.nios.mess.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyContentTest {
    private val marker = "\n\u2063nios-interactive-v1:"
    private val location = """nios:location:1:{"id":"00000000-0000-0000-0000-000000000000","lat":0,"lng":0,""" +
        """"accuracy":0,"created":10,"updated":20,"expires":30,"active":true}"""
    private val poll = """{"v":1,"document":"test-poll","kind":"poll","title":"Когда?","items":["Сегодня","Завтра"]}"""

    @Test fun ordinaryTextAndLinksAreUnchanged() {
        for (text in listOf("", "  \n🌿 Раз\r\nДва  ", "nios://user/demo", "nios-interactive-v1", """{"kind":"poll"}""")) {
            assertEquals(text, legacyDisplayText(text))
        }
    }

    @Test fun locationIsRedactedEvenAtTheExactExpiryTime() {
        assertEquals("Геопозиция", legacyDisplayText(location, 29))
        assertEquals("Передача завершена", legacyDisplayText(location, 30))
        assertEquals("Передача завершена", legacyDisplayText(location, 31))
        assertEquals("Передача завершена", legacyDisplayText(location.replace("true", "false"), 29))
    }

    @Test fun malformedAndUnknownLocationVersionsNeverExposeCoordinates() {
        for (text in listOf(location.take(90), "  nios:location:2:private", "nios:location:1:" + "x".repeat(3000))) {
            assertEquals("Геопозиция", legacyDisplayText(text))
        }
    }

    @Test fun oldQuotedPacketsDoNotLeakOrEraseTheReply() {
        assertEquals("> Геопозиция\n\nСпасибо", legacyDisplayText("> $location\n\nСпасибо"))
        val reply = "> Вопрос\n> \u2063nios-interactive-v1:$poll\n\n$location"
        assertEquals("> Неподдерживаемое сообщение\n\nГеопозиция", legacyDisplayText(reply, 29))
        assertEquals("> Где?\n\nГеопозиция", legacyDisplayText("> Где?\n\n$location", 29))
    }

    @Test fun visibleFieldsAreRecoveredWithoutTrustingThePreviewOrRevealingAnswers() {
        val quiz = """{"v":1,"document":"test-quiz","kind":"quiz","title":"2 + 2?","items":["4","5"],
            "correct":0,"explanation":"secret"}"""
        val list = """{"v":1,"document":"test-list","kind":"list","title":"Купить","items":["Чай"],
            "repeat_seconds":[86400]}"""
        assertEquals("Опрос: Когда?\n— Сегодня\n— Завтра", legacyDisplayText("preview$marker$poll"))
        assertEquals("Викторина: 2 + 2?\n— 4\n— 5", legacyDisplayText("$marker$quiz"))
        assertEquals("Общий список: Купить\n— Чай", legacyDisplayText("nios-interactive-v1:$list"))
    }

    @Test fun privateUpdatesAreNotRenderedAsDocuments() {
        val update = """{"v":1,"kind":"update","document":"test-poll","root":1,
            "definition":"${"a".repeat(64)}","action":"vote","choices":[0]}"""
        assertEquals("Служебное сообщение", legacyDisplayText("Голос: Сегодня$marker$update"))
    }

    @Test fun malformedOrUnknownDocumentsFailClosed() {
        val cases = listOf(
            "Вопрос\n\u2063nios-interactive-v2:$poll",
            "nios:future:2:private",
            "Вопрос\n\u2063nios-unknown-v1:private",
            marker + poll.replace("poll", "unknown"),
            marker + poll.replace("Сегодня", "nios:location:1:private"),
            marker + poll.replace("Завтра", "Сегодня"),
            marker + poll.replace("\"Сегодня\"", "null"),
            marker + poll.dropLast(4),
            marker + "[".repeat(8000),
            marker + " ".repeat(12000) + poll,
        )
        for (text in cases) assertEquals("Неподдерживаемое сообщение", legacyDisplayText(text))
    }

    @Test fun quotedJsonCharactersDoNotAffectNestingLimit() {
        val text = legacyDisplayText(marker + poll.replace("Когда?", """[[[ \"Когда?\" ]]]"""))
        assertEquals("Опрос: [[[ \"Когда?\" ]]]\n— Сегодня\n— Завтра", text)
        assertEquals(text, legacyDisplayText(text))
    }

    @Test fun titleLimitCountsVisibleCharactersAndShortcodes() {
        val title = "а\u0301".repeat(179) + ":emoji:"
        assertEquals("Опрос: $title\n— Сегодня\n— Завтра", legacyDisplayText(marker + poll.replace("Когда?", title)))
        assertEquals("Неподдерживаемое сообщение", legacyDisplayText(marker + poll.replace("Когда?", "$title!")))
    }
}
